package com.roharui.dccongallery;

import android.content.Context;
import android.content.res.ColorStateList;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

@android.annotation.SuppressLint("ViewConstructor") // Each gallery supplies its tab button style.
final class FolderTabBar extends HorizontalScrollView {
    private final LinearLayout tabs;
    private final Function<PhotoFiles.Entry, Button> createTab;
    private List<PhotoFiles.Entry> entries = Collections.emptyList();
    private String activePath;
    private Button selected;
    private boolean revealOnLayout;

    FolderTabBar(Context context, Function<PhotoFiles.Entry, Button> createTab) {
        super(context);
        this.createTab = createTab;
        setHorizontalScrollBarEnabled(false);
        tabs = new LinearLayout(context);
        addView(tabs);
    }

    void setBottomSpacing(int pixels) {
        tabs.setPadding(0, 0, 0, pixels);
    }

    void bind(List<PhotoFiles.Entry> entries, String path, boolean revealSelection) {
        boolean entriesChanged = !this.entries.equals(entries);
        if (!entriesChanged && Objects.equals(activePath, path)) return;

        if (entriesChanged) {
            tabs.removeAllViews();
            selected = null;
            for (PhotoFiles.Entry entry : entries) tabs.addView(createTab.apply(entry));
            this.entries = entries;
        }
        if (selected != null) selected.setSelected(false);
        activePath = path;
        selected = null;
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).path().equals(path)) {
                selected = (Button) tabs.getChildAt(i);
                selected.setSelected(true);
                break;
            }
        }

        revealOnLayout = revealSelection && selected != null;
        if (revealOnLayout && !isLayoutRequested()) revealSelected();
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (revealOnLayout) revealSelected();
    }

    private void revealSelected() {
        revealOnLayout = false;
        int start = getScrollX();
        int end = start + getWidth();
        if (selected.getLeft() < start) scrollTo(selected.getLeft(), 0);
        else if (selected.getRight() > end) scrollTo(selected.getRight() - getWidth(), 0);
    }

    static ColorStateList colors(int selected, int normal) {
        return new ColorStateList(new int[][]{{android.R.attr.state_selected}, {}},
                new int[]{selected, normal});
    }
}
