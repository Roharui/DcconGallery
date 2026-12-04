package com.roharui.dccongallery;

import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.Context;
import android.graphics.Point;
import android.view.DragEvent;
import android.view.View;
import android.widget.ListView;
import java.util.function.BiConsumer;

@SuppressLint("ViewConstructor")
final class PackDragList extends ListView {
    private record Drag(String id) {}

    private final View dropLine;
    private final BiConsumer<String, Integer> onDrop;
    private final Runnable onEnd;
    private final Runnable scroll = this::scrollDuringDrag;
    private final int edge;
    private final int step;
    private Drag drag;
    private float pointerY;
    private int slot;

    PackDragList(Context context, View dropLine, BiConsumer<String, Integer> onDrop, Runnable onEnd) {
        super(context);
        this.dropLine = dropLine;
        this.onDrop = onDrop;
        this.onEnd = onEnd;
        edge = KeyboardGallerySettings.dp(context, 44);
        step = KeyboardGallerySettings.dp(context, 7);
        setOnDragListener((view, event) -> handleDrag(event));
    }

    boolean isDragging() { return drag != null; }

    boolean startReordering(View row, String id, Point anchor) {
        if (isDragging()) return false;
        drag = new Drag(id);
        DragShadowBuilder shadow = new DragShadowBuilder(row) {
            @Override public void onProvideShadowMetrics(Point size, Point touch) {
                size.set(row.getWidth(), row.getHeight());
                if (anchor == null) touch.set(size.x / 2, size.y / 2);
                else touch.set(Math.max(0, Math.min(anchor.x, size.x)),
                        Math.max(0, Math.min(anchor.y, size.y)));
            }
        };
        if (row.startDragAndDrop(ClipData.newPlainText("", ""), shadow, drag, 0)) return true;
        drag = null;
        return false;
    }

    private boolean handleDrag(DragEvent event) {
        if (drag == null || drag != event.getLocalState()) return false;
        switch (event.getAction()) {
            case DragEvent.ACTION_DRAG_LOCATION -> {
                pointerY = event.getY();
                updateDropLine();
                removeCallbacks(scroll);
                if (scrollDelta() != 0) postOnAnimation(scroll);
            }
            case DragEvent.ACTION_DROP -> {
                pointerY = event.getY();
                updateDropLine();
                onDrop.accept(drag.id(), slot);
                hideDropLine();
            }
            case DragEvent.ACTION_DRAG_EXITED -> hideDropLine();
            case DragEvent.ACTION_DRAG_ENDED -> {
                drag = null;
                hideDropLine();
                onEnd.run();
            }
            default -> { }
        }
        return true;
    }

    private void updateDropLine() {
        int first = getFirstVisiblePosition();
        int lineY = 0;
        int visibleRows = getChildCount();
        slot = first + visibleRows;
        for (int i = 0; i < visibleRows; i++) {
            View row = getChildAt(i);
            if (pointerY < row.getTop() + row.getHeight() / 2f) {
                slot = first + i;
                lineY = row.getTop();
                break;
            }
            lineY = row.getBottom();
        }
        dropLine.setTranslationY(Math.max(0, Math.min(lineY, getHeight() - dropLine.getHeight())));
        dropLine.setVisibility(VISIBLE);
    }

    private int scrollDelta() {
        if (pointerY < edge && canScrollVertically(-1)) return -step;
        if (pointerY > getHeight() - edge && canScrollVertically(1)) return step;
        return 0;
    }

    private void scrollDuringDrag() {
        int delta = scrollDelta();
        if (!isDragging() || delta == 0) return;
        scrollListBy(delta);
        updateDropLine();
        postOnAnimation(scroll);
    }

    private void hideDropLine() {
        removeCallbacks(scroll);
        dropLine.setVisibility(INVISIBLE);
    }

    @Override protected void onDetachedFromWindow() {
        drag = null;
        hideDropLine();
        super.onDetachedFromWindow();
    }
}
