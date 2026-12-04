package com.roharui.dccongallery;

import android.content.Context;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.database.sqlite.SQLiteException;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.Button;
import android.widget.GridView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

@android.annotation.SuppressLint("ViewConstructor") // Constructed in the service with selection callbacks.
final class KeyboardGalleryPanel extends LinearLayout implements AutoCloseable {
    private record Listing(String folder, List<PhotoFiles.Entry> categories, List<PhotoFiles.Entry> images,
                           PhotoFiles.Neighbors neighbors) {}

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService catalogue = Executors.newSingleThreadExecutor();
    private final ContentObserver changes = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { reload(); }
    };
    private final FolderTabBar tabs;
    private final GridView grid;
    private final TabSwipeLayout content;
    private final TextView message;
    private final TextView status;
    private final LinearLayout selection;
    private final PhotoGridAdapter adapter;
    private final AppTheme.Palette palette;
    private Listing listing;
    private String folder;
    private int generation;
    private PhotoFiles.Entry firstImage;
    private boolean preparing;

    KeyboardGalleryPanel(Context context, AppTheme.Palette palette,
                         BiConsumer<PhotoFiles.Entry, PhotoFiles.Entry> pick,
                         Consumer<PhotoFiles.Entry> share) {
        super(context);
        this.palette = palette;
        setOrientation(VERTICAL);
        setBackgroundColor(palette.surface());
        setPadding(dp(6), dp(4), dp(6), dp(4));
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            setAccessibilityPaneTitle(context.getString(R.string.keyboard_gallery_title));
        }

        tabs = new FolderTabBar(context, this::createFolderTab);
        addView(tabs, new LayoutParams(-1, dp(44)));

        status = new TextView(context);
        status.setTextColor(palette.ink());
        status.setTextSize(12);
        status.setMaxLines(2);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setPadding(dp(4), 0, dp(4), dp(4));
        status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(GONE);
        addView(status, new LayoutParams(-1, -2));

        selection = new LinearLayout(context);
        selection.setGravity(Gravity.CENTER_VERTICAL);
        selection.setVisibility(GONE);
        TextView hint = new TextView(context);
        hint.setText(R.string.keyboard_gallery_pair_hint);
        hint.setTextColor(palette.ink());
        hint.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        selection.addView(hint, new LayoutParams(0, -2, 1));
        Button shareButton = new Button(context, null, android.R.attr.borderlessButtonStyle);
        shareButton.setText(R.string.keyboard_gallery_sharing);
        shareButton.setTextColor(palette.ink());
        shareButton.setOnClickListener(view -> {
            if (firstImage == null || preparing) return;
            PhotoFiles.Entry entry = firstImage;
            selectFirst(null);
            share.accept(entry);
        });
        selection.addView(shareButton, new LayoutParams(-2, -2));

        adapter = new PhotoGridAdapter(context, 66, palette, false);
        content = new TabSwipeLayout(context, this::selectFolder, this::createGrid, adapter, palette.ink());
        addView(content, new LayoutParams(-1, 0, 1));
        message = new TextView(context);
        message.setGravity(Gravity.CENTER);
        message.setTextColor(palette.ink());
        message.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        message.setText("사진 불러오는 중…");
        content.page.addView(message, new FrameLayout.LayoutParams(-1, -1));

        grid = createGrid();
        grid.setVisibility(GONE);
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> {
            if (preparing) return;
            PhotoFiles.Entry entry = adapter.getItem(position);
            PhotoFiles.Entry first = firstImage;
            selectFirst(null);
            if (first == null || !first.path().equals(entry.path())) pick.accept(first, entry);
        });
        grid.setOnItemLongClickListener((parent, view, position, id) -> {
            if (!preparing) {
                PhotoFiles.Entry entry = adapter.getItem(position);
                selectFirst(firstImage != null && firstImage.path().equals(entry.path()) ? null : entry);
            }
            return true;
        });
        content.page.addView(grid, new FrameLayout.LayoutParams(-1, -1));
        addView(selection, new LayoutParams(-1, -2));
    }

    private GridView createGrid() {
        GridView grid = new GridView(getContext());
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(dp(70));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(3));
        grid.setVerticalSpacing(dp(3));
        return grid;
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getContext().getContentResolver().registerContentObserver(
                PhotoFiles.catalogueUri(getContext()), false, changes);
        reload();
    }

    @Override protected void onDetachedFromWindow() {
        getContext().getContentResolver().unregisterContentObserver(changes);
        generation++;
        selectFirst(null);
        setPreparing(false);
        super.onDetachedFromWindow();
    }

    private void reload() {
        int request = ++generation;
        String requestedFolder = folder;
        catalogue.execute(() -> {
            try {
                PhotoFiles files = new PhotoFiles(getContext());
                List<PhotoFiles.Entry> packs = files.list("");
                String active = requestedFolder;
                if (active == null || (!PhotoFiles.FAVORITES.equals(active)
                        && packs.stream().noneMatch(pack -> pack.path().equals(requestedFolder)))) {
                    active = packs.isEmpty() ? PhotoFiles.FAVORITES : packs.get(0).path();
                }
                List<PhotoFiles.Entry> categories = new ArrayList<>();
                categories.add(PhotoFiles.favoritesFolder());
                categories.addAll(packs);
                Listing result = new Listing(active, categories, files.list(active),
                        files.neighbors(categories, active));
                main.post(() -> {
                    if (request == generation) render(result);
                });
            } catch (SQLiteException error) {
                main.post(() -> {
                    if (request != generation) return;
                    listing = null;
                    content.resetTransition();
                    content.setTabs(Collections.emptyList(), null, PhotoFiles.Neighbors.EMPTY);
                    adapter.setEntries(Collections.emptyList());
                    grid.setVisibility(GONE);
                    Toast.makeText(getContext(), "사진을 불러올 수 없습니다.", Toast.LENGTH_SHORT).show();
                    message.setText("다시 시도하려면 누르세요.");
                    message.setVisibility(VISIBLE);
                    message.setOnClickListener(view -> reload());
                });
            }
        });
    }

    private void render(Listing result) {
        if (firstImage != null && result.categories().stream()
                .noneMatch(pack -> firstImage.path().startsWith(pack.path() + "/"))) {
            selectFirst(null);
        }
        boolean folderChanged = listing == null || !listing.folder().equals(result.folder());
        tabs.bind(result.categories(), result.folder(), folderChanged);
        if (folderChanged || !listing.images().equals(result.images())) {
            // Keep the currently visible row when another download or favorite update arrives.
            int first = folderChanged ? 0 : grid.getFirstVisiblePosition();
            adapter.setEntries(result.images());
            grid.setSelection(Math.min(first, Math.max(0, adapter.getCount() - 1)));
        }
        content.setTabs(result.categories(), result.folder(), result.neighbors());
        folder = result.folder();
        listing = result;
        boolean empty = result.images().isEmpty();
        message.setOnClickListener(null);
        message.setClickable(false);
        message.setText(result.categories().size() == 1 ? "저장된 디시콘이 없습니다."
                : PhotoFiles.FAVORITES.equals(folder) ? "아직 즐겨찾기가 없습니다." : "이 폴더에 사진이 없습니다.");
        message.setVisibility(empty ? VISIBLE : GONE);
        grid.setVisibility(empty ? GONE : VISIBLE);
    }

    private Button createFolderTab(PhotoFiles.Entry entry) {
        Button tab = new Button(getContext());
        tab.setText(entry.name());
        tab.setAllCaps(false);
        tab.setSingleLine(true);
        tab.setEllipsize(TextUtils.TruncateAt.END);
        tab.setTextSize(13);
        tab.setMaxWidth(dp(180));
        tab.setMinWidth(0);
        tab.setMinimumWidth(0);
        tab.setTextColor(FolderTabBar.colors(AppTheme.ON_ACCENT, palette.ink()));
        GradientDrawable background = new GradientDrawable();
        background.setColor(FolderTabBar.colors(palette.accent(), palette.pale()));
        background.setCornerRadius(dp(12));
        tab.setBackground(new RippleDrawable(ColorStateList.valueOf(palette.ripple()), background, null));
        tab.setPadding(dp(10), 0, dp(10), 0);
        tab.setOnClickListener(view -> selectFolder(entry.path()));
        LayoutParams size = new LayoutParams(-2, dp(40));
        size.setMarginEnd(dp(4));
        tab.setLayoutParams(size);
        return tab;
    }

    private void selectFolder(String path) {
        if (!content.isSwitchingTo(path)) content.resetTransition();
        folder = path;
        reload();
    }

    void setStatus(String text) {
        status.setText(text);
        status.setVisibility(text == null ? GONE : VISIBLE);
    }

    private void selectFirst(PhotoFiles.Entry entry) {
        if (entry == null && firstImage == null) return;
        firstImage = entry;
        adapter.markSelected(entry == null ? null : entry.path());
        selection.setVisibility(entry == null ? GONE : VISIBLE);
        setStatus(null);
    }

    void setPreparing(boolean value) {
        preparing = value;
        setStatus(value ? getContext().getString(R.string.keyboard_gallery_preparing) : null);
    }

    private int dp(int value) { return KeyboardGallerySettings.dp(getContext(), value); }

    @Override public void close() {
        generation++;
        catalogue.shutdownNow();
        main.removeCallbacksAndMessages(null);
        grid.setAdapter(null);
        content.closePreviews();
        adapter.close();
    }
}
