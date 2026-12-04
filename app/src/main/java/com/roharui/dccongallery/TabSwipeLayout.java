package com.roharui.dccongallery;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.TextView;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

@SuppressLint("ViewConstructor")
final class TabSwipeLayout extends FrameLayout {
    private final Consumer<String> selectTab;
    final FrameLayout page;
    private final Preview previous;
    private final Preview next;
    private final int slop;
    private final int switchDistance;
    private List<PhotoFiles.Entry> tabs = Collections.emptyList();
    private int active = -1;
    private float downX;
    private float downY;
    private boolean tracking;
    private boolean horizontal;
    private boolean blockedGesture;
    private float offset;
    private String transitionTarget;
    private ValueAnimator animation;

    TabSwipeLayout(Context context, Consumer<String> selectTab, Supplier<GridView> createGrid,
                   PhotoGridAdapter adapter, int textColor) {
        super(context);
        this.selectTab = selectTab;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        switchDistance = KeyboardGallerySettings.dp(context, 48);
        // Receive gestures even when the active tab has an empty message instead of a grid.
        setClickable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        page = new FrameLayout(context);
        addView(page, new LayoutParams(-1, -1));
        previous = new Preview(createGrid.get(), adapter.preview(), textColor);
        next = new Preview(createGrid.get(), adapter.preview(), textColor);
        addView(previous, new LayoutParams(-1, -1));
        addView(next, new LayoutParams(-1, -1));
    }

    void setTabs(List<PhotoFiles.Entry> tabs, String activePath, PhotoFiles.Neighbors neighbors) {
        String oldPath = active < 0 ? null : this.tabs.get(active).path();
        this.tabs = tabs;
        active = -1;
        for (int i = 0; i < tabs.size(); i++) {
            if (tabs.get(i).path().equals(activePath)) {
                active = i;
                break;
            }
        }
        if (transitionTarget != null && (!Objects.equals(oldPath, activePath)
                || tabs.stream().noneMatch(tab -> isSwitchingTo(tab.path())))) resetTransition();
        previous.bind(neighbors.previous());
        next.bind(neighbors.next());
    }

    boolean isSwitchingTo(String path) {
        return transitionTarget != null && transitionTarget.equals(path);
    }

    void resetTransition() {
        tracking = false;
        transitionTarget = null;
        ValueAnimator previous = animation;
        animation = null;
        if (previous != null) previous.cancel();
        setOffset(0);
    }

    boolean hasFavoritePreview() {
        return favoriteTab(active - 1) || (active >= 0 && favoriteTab(active + 1));
    }

    void updateFavoritePreview(List<PhotoFiles.Entry> images) {
        if (favoriteTab(active - 1)) previous.bind(images);
        if (active >= 0 && favoriteTab(active + 1)) next.bind(images);
    }

    private boolean favoriteTab(int position) {
        return position >= 0 && position < tabs.size()
                && PhotoFiles.FAVORITES.equals(tabs.get(position).path());
    }

    private boolean canSwipeTabs() { return active >= 0 && tabs.size() > 1; }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            blockedGesture = transitionTarget != null || animation != null;
        }
        if (blockedGesture) return true;

        switch (action) {
            case MotionEvent.ACTION_DOWN -> {
                downX = event.getX();
                downY = event.getY();
                horizontal = false;
                tracking = canSwipeTabs();
            }
            case MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                if (tracking && horizontal) animateOffset(0, 150, null);
                tracking = false;
            }
            case MotionEvent.ACTION_MOVE -> {
                if (!tracking) break;
                float dx = event.getX() - downX;
                float dy = Math.abs(event.getY() - downY);
                if (!horizontal) {
                    if (Math.abs(dx) > slop && Math.abs(dx) > dy * 1.5f) {
                        horizontal = true;
                        MotionEvent cancel = MotionEvent.obtain(event);
                        cancel.setAction(MotionEvent.ACTION_CANCEL);
                        super.dispatchTouchEvent(cancel);
                        cancel.recycle();
                    } else if (dy > slop) {
                        tracking = false;
                    }
                }
                if (horizontal) {
                    float distance = adjacent(dx) == null ? 0 : Math.min(Math.abs(dx), getWidth());
                    setOffset(Math.copySign(distance, dx));
                }
            }
            case MotionEvent.ACTION_UP -> {
                if (tracking && horizontal) finishSwipe(event.getX() - downX);
                tracking = false;
            }
        }
        return horizontal || super.dispatchTouchEvent(event);
    }

    private String adjacent(float dx) {
        if (!canSwipeTabs() || dx == 0) return null;
        int next = active + (dx < 0 ? 1 : -1);
        return next < 0 || next >= tabs.size() ? null : tabs.get(next).path();
    }

    private void finishSwipe(float dx) {
        String next = Math.abs(dx) >= switchDistance ? adjacent(dx) : null;
        if (next == null) {
            animateOffset(0, 150, null);
            return;
        }
        transitionTarget = next;
        animateOffset(Math.copySign(getWidth(), dx), 200, () -> selectTab.accept(next));
    }

    private void animateOffset(float target, long duration, Runnable end) {
        ValueAnimator next = ValueAnimator.ofFloat(offset, target);
        animation = next;
        next.setInterpolator(new DecelerateInterpolator());
        next.setDuration(duration);
        next.addUpdateListener(frame -> setOffset((float) frame.getAnimatedValue()));
        next.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator completed) {
                if (animation != completed) return;
                animation = null;
                if (end != null) end.run();
            }
        });
        next.start();
    }

    private void setOffset(float offset) {
        this.offset = offset;
        invalidate();
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        int state = canvas.save();
        canvas.clipRect(0, 0, getWidth(), getHeight());
        canvas.translate(offset, 0);
        long time = getDrawingTime();
        drawChild(canvas, page, time);
        if (offset > 0) drawChild(canvas, previous, time);
        if (offset < 0) drawChild(canvas, next, time);
        canvas.restoreToCount(state);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        // The preview views never participate in hit testing on the centered page.
        previous.offsetLeftAndRight(-getWidth() - previous.getLeft());
        next.offsetLeftAndRight(getWidth() - next.getLeft());
    }

    void closePreviews() {
        resetTransition();
        previous.adapter.close();
        next.adapter.close();
    }

    private static final class Preview extends FrameLayout {
        private final GridView grid;
        final PhotoGridAdapter adapter;
        private final TextView empty;
        private List<PhotoFiles.Entry> images = Collections.emptyList();

        Preview(GridView grid, PhotoGridAdapter adapter, int textColor) {
            super(grid.getContext());
            this.grid = grid;
            this.adapter = adapter;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            grid.setAdapter(adapter);
            grid.setVisibility(GONE);
            addView(grid, new LayoutParams(-1, -1));
            empty = new TextView(getContext());
            empty.setText("이 탭에 사진이 없습니다.");
            empty.setTextColor(textColor);
            empty.setGravity(Gravity.CENTER);
            addView(empty, new LayoutParams(-1, -1));
        }

        void bind(List<PhotoFiles.Entry> images) {
            if (this.images.equals(images)) return;
            this.images = images;
            adapter.setEntries(images);
            grid.setSelection(0);
            grid.setVisibility(images.isEmpty() ? GONE : VISIBLE);
            empty.setVisibility(images.isEmpty() ? VISIBLE : GONE);
        }
    }

    @Override protected void onDetachedFromWindow() {
        resetTransition();
        super.onDetachedFromWindow();
    }
}
