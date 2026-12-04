package com.roharui.dccongallery;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Point;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntConsumer;
import java.util.stream.Collectors;

public final class GalleryActivity extends Activity {

    private record FolderView(String path, List<PhotoFiles.Entry> listing,
                              List<PhotoFiles.Entry> tabs, List<PhotoFiles.Entry> images,
                              PhotoFiles.Neighbors neighbors) {}

    private final ExecutorService commands = Executors.newSingleThreadExecutor();
    private final ExecutorService combinations = Executors.newSingleThreadExecutor();
    private final ExecutorService searches = Executors.newSingleThreadExecutor();
    private final Set<String> installedPacks = new HashSet<>();
    private DcconDownloads downloads;
    private DcconSearch shownSearch;
    private DcconManagement shownManagement;
    private boolean visible;
    private boolean folderLoading;
    private boolean refreshAfterBrowse;
    private final DcconDownloads.Listener downloadListener = new DcconDownloads.Listener() {
        @Override public void downloadChanged(String id) {
            if (shownSearch != null) shownSearch.updateVisibleDownloads(id);
        }

        @Override public void catalogueChanged(String id, boolean installed) {
            if (installed) installedPacks.add(id);
            else installedPacks.remove(id);
            if (shownSearch != null) shownSearch.updateVisibleDownloads(id);
            if (shownManagement != null) shownManagement.reloadPacks();
            if (!installed && firstImage != null && firstImage.path().startsWith(id + "/")) selectFirst(null);
            if (!installed && folder.equals(id)) browse("", true);
            else if (!installed && PhotoFiles.FAVORITES.equals(folder)) browse(folder);
            else refreshTabs();
        }

        @Override public void packOrderChanged() {
            if (shownManagement != null) shownManagement.reloadPacks();
            refreshTabs();
        }

        @Override public void failed(String message) {
            if (visible) showError(message);
        }
    };
    private int copyRequest;
    private Future<?> pendingCopy;
    private AppTheme.Palette palette;
    private LinearLayout screen;
    private FrameLayout floatingMenu;
    private TabSwipeLayout content;
    private FolderTabBar folderTabs;
    private PhotoGridAdapter photos;
    private GridView grid;
    private PhotoFiles.Entry firstImage;
    private String folder = "";
    private int generation;

    @Override public void onCreate(Bundle state) {
        palette = AppTheme.colors(this);
        setTheme(palette.style());
        super.onCreate(state);
        if (state != null) folder = state.getString("folder", "");
        createScreen();
        downloads = DcconDownloads.get(this);
        downloads.addListener(downloadListener);
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, () -> {
                        if (!navigateUp()) finish();
                    });
        }
        browse(folder, state == null);
    }

    private void createScreen() {
        screen = column();
        screen.setBackgroundColor(palette.surface());
        FrameLayout root = new FrameLayout(this);
        root.addView(screen, new FrameLayout.LayoutParams(-1, -1));
        floatingMenu = new FrameLayout(this);
        floatingMenu.setVisibility(View.GONE);
        floatingMenu.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        floatingMenu.setOnClickListener(view -> showFloatingMenu(false));
        root.addView(floatingMenu, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout shortcuts = createFloatingActions();
        FrameLayout.LayoutParams shortcutsPosition = new FrameLayout.LayoutParams(-2, -2,
                Gravity.BOTTOM | Gravity.END);
        shortcutsPosition.setMarginEnd(dp(26));
        shortcutsPosition.bottomMargin = dp(84);
        floatingMenu.addView(shortcuts, shortcutsPosition);
        ImageButton install = createInstallButton();
        FrameLayout.LayoutParams installPosition = new FrameLayout.LayoutParams(dp(56), dp(56),
                Gravity.BOTTOM | Gravity.END);
        installPosition.setMarginEnd(dp(20));
        installPosition.bottomMargin = dp(16);
        root.addView(install, installPosition);
        setContentView(root);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            screen.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left + dp(20), bars.top + dp(16), bars.right + dp(20),
                        bars.bottom + dp(12));
                boolean rtl = view.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
                int endMargin = (rtl ? bars.left : bars.right) + dp(20);
                int bottomMargin = bars.bottom + dp(16);
                if (endMargin != installPosition.getMarginEnd() || bottomMargin != installPosition.bottomMargin) {
                    installPosition.setMarginEnd(endMargin);
                    installPosition.bottomMargin = bottomMargin;
                    install.setLayoutParams(installPosition);
                    shortcutsPosition.setMarginEnd(endMargin + dp(6));
                    shortcutsPosition.bottomMargin = bottomMargin + dp(68);
                    shortcuts.setLayoutParams(shortcutsPosition);
                }
                return insets;
            });
            screen.requestApplyInsets();
        } else {
            screen.setPadding(dp(20), dp(16), dp(20), dp(12));
        }
        palette.applySystemBars(getWindow());
        folderTabs = new FolderTabBar(this, this::createFolderTab);
        folderTabs.setBottomSpacing(dp(8));
        screen.addView(folderTabs);
        photos = new PhotoGridAdapter(this, 126, palette, true);
        content = new TabSwipeLayout(this, this::browse, this::createGrid, photos, palette.ink());
        screen.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        grid = createGrid();
        grid.setAdapter(photos);
        grid.setOnItemClickListener((list, view, position, id) -> open(photos.getItem(position)));
        grid.setOnItemLongClickListener((list, view, position, id) -> {
            PhotoFiles.Entry entry = photos.getItem(position);
            selectFirst(firstImage != null && firstImage.path().equals(entry.path()) ? null : entry);
            return true;
        });

    }

    private GridView createGrid() {
        GridView grid = new GridView(this);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(dp(102));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(8));
        grid.setVerticalSpacing(dp(8));
        grid.setClipToPadding(false);
        grid.setPadding(0, 0, 0, dp(80));
        return grid;
    }

    private ImageButton createInstallButton() {
        ImageButton install = new ImageButton(this);
        install.setImageResource(R.drawable.ic_download);
        install.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x40ffffff), background(palette.accent(), 28), null));
        install.setElevation(dp(5));
        String title = getString(R.string.dccon_install);
        install.setContentDescription(title);
        install.setTooltipText(title);
        install.setOnClickListener(view -> {
            showFloatingMenu(false);
            showDcconSearch();
        });
        install.setOnLongClickListener(view -> {
            showFloatingMenu(floatingMenu.getVisibility() != View.VISIBLE);
            return true;
        });
        return install;
    }

    private LinearLayout createFloatingActions() {
        LinearLayout actions = column();
        actions.setGravity(Gravity.END);
        actions.setClipChildren(false);
        addFloatingAction(actions, R.drawable.ic_manage, R.string.dccon_manage, this::showDcconManagement);
        addFloatingAction(actions, R.drawable.ic_reset, R.string.favorites_reset, this::confirmResetFavorites);
        addFloatingAction(actions, R.drawable.ic_settings, R.string.settings_title,
                () -> startActivity(new Intent(this, SettingsActivity.class)));
        return actions;
    }

    private void addFloatingAction(LinearLayout actions, int icon, int title, Runnable action) {
        String name = getString(title);
        View.OnClickListener open = view -> {
            showFloatingMenu(false);
            action.run();
        };
        LinearLayout shortcut = row();
        shortcut.setClipChildren(false);
        LinearLayout.LayoutParams placement = new LinearLayout.LayoutParams(-2, dp(44));
        placement.topMargin = dp(10);
        actions.addView(shortcut, placement);

        TextView caption = label(name, 13, palette.ink(), true);
        caption.setGravity(Gravity.CENTER);
        caption.setPadding(dp(12), dp(6), dp(12), dp(6));
        caption.setBackground(background(palette.card(), 12));
        caption.setElevation(dp(2));
        caption.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        caption.setOnClickListener(open);
        caption.setFocusable(false);
        LinearLayout.LayoutParams captionPlacement = new LinearLayout.LayoutParams(-2, -2);
        captionPlacement.setMarginEnd(dp(10));
        shortcut.addView(caption, captionPlacement);

        ImageButton button = new ImageButton(this);
        button.setImageResource(icon);
        button.setColorFilter(palette.accentText());
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setContentDescription(name);
        button.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(palette.ripple()), background(palette.pale(), 22), null));
        button.setElevation(dp(3));
        button.setOnClickListener(open);
        shortcut.addView(button, new LinearLayout.LayoutParams(dp(44), dp(44)));
    }

    private void showFloatingMenu(boolean open) {
        floatingMenu.setVisibility(open ? View.VISIBLE : View.GONE);
        screen.setImportantForAccessibility(open ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
    }

    private void browse(String path) {
        browse(path, false);
    }

    private void browse(String path, boolean selectFirst) {
        folder = path;
        folderLoading = true;
        int request = ++generation;
        if (!content.isSwitchingTo(path)) {
            content.resetTransition();
            content.setTabs(Collections.emptyList(), null, PhotoFiles.Neighbors.EMPTY);
            photos.setEntries(Collections.emptyList());
            showMessage("사진과 폴더 불러오는 중…", null, null, null, true);
        }
        commands.execute(() -> {
            try {
                FolderView view = loadFolder(path, selectFirst);
                runOnUiThread(() -> {
                    if (isDestroyed() || request != generation) return;
                    showFolder(view);
                    finishFolderLoad();
                });
            } catch (android.database.sqlite.SQLiteException error) {
                runOnUiThread(() -> {
                    if (isDestroyed() || request != generation) return;
                    content.resetTransition();
                    content.setTabs(Collections.emptyList(), null, PhotoFiles.Neighbors.EMPTY);
                    showError("폴더를 열 수 없습니다.");
                    showMessage("폴더 불러오기", null, "다시 시도", () -> browse(path, selectFirst), false);
                    finishFolderLoad();
                });
            }
        });
    }

    private void finishFolderLoad() {
        folderLoading = false;
        if (refreshAfterBrowse) {
            refreshAfterBrowse = false;
            refreshTabs();
        }
    }

    private void refreshTabs() {
        if (folderLoading) {
            refreshAfterBrowse = true;
            return;
        }
        int request = generation;
        String path = folder;
        commands.execute(() -> {
            try {
                FolderView view = loadFolder(path, false);
                runOnUiThread(() -> {
                    if (isDestroyed() || request != generation) return;
                    updateFolderTabs(view, true);
                    if (path.isEmpty() && view.images().isEmpty()) showEmptyFolder(view.listing());
                });
            } catch (android.database.sqlite.SQLiteException error) {
                android.util.Log.w("Dccon", "Could not refresh pack tabs", error);
            }
        });
    }

    private FolderView loadFolder(String path, boolean selectFirst) {
        PhotoFiles files = new PhotoFiles(this);
        List<PhotoFiles.Entry> listing = files.list(path);
        List<PhotoFiles.Entry> siblings;
        if (path.isEmpty()) {
            siblings = folders(listing);
            if (selectFirst && !siblings.isEmpty()) {
                path = siblings.get(0).path();
                listing = files.list(path);
            }
        } else {
            siblings = folders(files.list(parentPath(path)));
        }

        List<PhotoFiles.Entry> tabs = new ArrayList<>();
        tabs.add(PhotoFiles.favoritesFolder());
        tabs.addAll(siblings);
        List<PhotoFiles.Entry> images = listing.stream()
                .filter(item -> !item.directory())
                .collect(Collectors.toList());
        return new FolderView(path, listing, tabs, images, files.neighbors(tabs, path));
    }

    private void showFolder(FolderView view) {
        folder = view.path();
        updateFolderTabs(view, false);
        if (view.images().isEmpty()) {
            showEmptyFolder(view.listing());
            return;
        }
        photos.setEntries(view.images());
        content.page.removeAllViews();
        content.page.addView(grid, new FrameLayout.LayoutParams(-1, -1));
        grid.setSelection(0);
    }

    private void updateFolderTabs(FolderView view, boolean keepScroll) {
        folderTabs.bind(view.tabs(), view.path(), !keepScroll);
        content.setTabs(view.tabs(), view.path(), view.neighbors());
        installedPacks.clear();
        for (PhotoFiles.Entry entry : view.tabs()) {
            if (!PhotoFiles.FAVORITES.equals(entry.path())) installedPacks.add(entry.path());
        }
        if (shownSearch != null) shownSearch.updateVisibleDownloads(null);
    }

    private static List<PhotoFiles.Entry> folders(List<PhotoFiles.Entry> listing) {
        return listing.stream().filter(PhotoFiles.Entry::directory)
                .collect(Collectors.toList());
    }

    private Button createFolderTab(PhotoFiles.Entry entry) {
        boolean favorite = PhotoFiles.FAVORITES.equals(entry.path());
        Button tab = button(favorite ? "⭐" : entry.name(), false);
        GradientDrawable background = background(palette.pale(), 14);
        background.setColor(FolderTabBar.colors(palette.accent(), palette.pale()));
        tab.setBackground(new android.graphics.drawable.RippleDrawable(
                FolderTabBar.colors(0x40ffffff, palette.ripple()), background, null));
        tab.setTextColor(FolderTabBar.colors(AppTheme.ON_ACCENT, palette.accentText()));
        tab.setPadding(favorite ? 0 : dp(12), 0, favorite ? 0 : dp(12), 0);
        if (favorite) tab.setContentDescription(entry.name());
        tab.setSingleLine(true);
        tab.setEllipsize(TextUtils.TruncateAt.END);
        tab.setMaxWidth(dp(200));
        tab.setOnClickListener(view -> browse(entry.path()));
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(favorite ? dp(44) : -2, -2);
        size.setMarginEnd(dp(8));
        tab.setLayoutParams(size);
        return tab;
    }

    private void showEmptyFolder(List<PhotoFiles.Entry> listing) {
        if (PhotoFiles.FAVORITES.equals(folder)) {
            showMessage("아직 즐겨찾기가 없습니다", "사진을 탭하면 즐겨찾기에 표시됩니다.", null, null, false);
        } else if (folder.isEmpty()) {
            showMessage(listing.isEmpty() ? "저장된 디시콘이 없습니다" : "상단에서 디시콘 묶음을 선택하세요",
                    null, null, null, false);
        } else {
            showMessage("이 폴더에 사진이 없습니다", null, null, null, false);
        }
    }

    private void showMessage(String title, String explanation, String action, Runnable listener,
                             boolean loading) {
        content.page.removeAllViews();
        LinearLayout box = column();
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(16), dp(16), dp(16), dp(16));
        if (loading) {
            ProgressBar progress = new ProgressBar(this);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(30), dp(30));
            size.bottomMargin = dp(16);
            box.addView(progress, size);
        }
        TextView headline = label(title, 19, palette.ink(), true);
        headline.setGravity(Gravity.CENTER);
        box.addView(headline);
        if (explanation != null) {
            TextView description = label(explanation, 14, palette.muted(), false);
            description.setGravity(Gravity.CENTER);
            description.setPadding(0, dp(10), 0, 0);
            box.addView(description);
        }
        if (action != null) {
            Button button = button(action, true);
            button.setOnClickListener(view -> listener.run());
            LinearLayout.LayoutParams buttonSize = new LinearLayout.LayoutParams(-2, dp(48));
            buttonSize.topMargin = dp(20);
            box.addView(button, buttonSize);
        }
        content.page.addView(box, new FrameLayout.LayoutParams(-1, -1));
    }

    private void open(PhotoFiles.Entry entry) {
        PhotoFiles.Entry first = firstImage;
        if (first != null) selectFirst(null);
        if (first == null || !first.path().equals(entry.path())) copyImage(first, entry);
    }

    private void selectFirst(PhotoFiles.Entry entry) {
        firstImage = entry;
        photos.markSelected(entry == null ? null : entry.path());
    }

    private void showError(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void copyImage(PhotoFiles.Entry first, PhotoFiles.Entry entry) {
        int request = ++copyRequest;
        int size = new KeyboardGallerySettings(this).pasteImageSize();
        if (pendingCopy != null) pendingCopy.cancel(true);
        pendingCopy = combinations.submit(() -> {
            try {
                ClipboardPhotos.Image image = ClipboardPhotos.prepare(this, first, entry, size);
                runOnUiThread(() -> {
                    if (!isDestroyed() && request == copyRequest) publishCopy(first, entry, image);
                });
            } catch (IOException | RuntimeException error) {
                if (Thread.currentThread().isInterrupted()) return;
                android.util.Log.w("Dccon", "Could not prepare clipboard image", error);
                runOnUiThread(() -> {
                    if (!isDestroyed() && request == copyRequest) showError(getString(R.string.clipboard_image_failed));
                });
            }
        });
    }

    private void publishCopy(PhotoFiles.Entry first, PhotoFiles.Entry entry, ClipboardPhotos.Image image) {
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        try {
            clipboard.setPrimaryClip(image.clip(first == null ? entry.name() : getString(R.string.clipboard_image_pair)));
        } catch (SecurityException | IllegalArgumentException | IllegalStateException error) {
            showError("사진을 복사할 수 없습니다.");
            return;
        }
        int request = generation;
        boolean favorites = PhotoFiles.FAVORITES.equals(folder);
        boolean favoritePreview = content.hasFavoritePreview();
        commands.execute(() -> {
            try {
                PhotoFiles files = new PhotoFiles(this);
                files.recordTap(entry.path(), first == null ? null : first.path());
                if (favorites || favoritePreview) {
                    List<PhotoFiles.Entry> ranked = files.list(PhotoFiles.FAVORITES);
                    runOnUiThread(() -> {
                        if (isDestroyed() || request != generation) return;
                        if (favorites) photos.setEntries(ranked);
                        else content.updateFavoritePreview(ranked);
                    });
                }
            } catch (android.database.sqlite.SQLiteException error) {
                android.util.Log.w("Dccon", "Could not update favorites", error);
            }
        });
    }

    private void confirmResetFavorites() {
        new AlertDialog.Builder(this).setTitle(R.string.favorites_reset)
                .setMessage("디시콘을 탭한 횟수와 최근 사용 기록을 지울까요?")
                .setNegativeButton("취소", null)
                .setPositiveButton("초기화", (dialog, which) -> commands.execute(() -> {
                    try {
                        new PhotoFiles(this).clearFavorites();
                        runOnUiThread(() -> {
                            if (isDestroyed()) return;
                            if (PhotoFiles.FAVORITES.equals(folder)) browse(folder);
                            else content.updateFavoritePreview(Collections.emptyList());
                        });
                    } catch (android.database.sqlite.SQLiteException error) {
                        runOnUiThread(() -> {
                            if (!isDestroyed()) showError("즐겨찾기 기록을 초기화할 수 없습니다.");
                        });
                    }
                })).show();
    }

    private void showDcconManagement() {
        shownManagement = new DcconManagement();
        shownManagement.show();
    }

    private final class DcconManagement {
        private final View dropLine = new View(GalleryActivity.this);
        private final PackDragList list = new PackDragList(GalleryActivity.this, dropLine,
                this::applyDrop, this::finishDrag);
        private final TextView empty = label("설치된 디시콘 불러오는 중…", 14, palette.muted(), false);
        private final Set<String> deleting = new HashSet<>();
        private final ExecutorService covers = Executors.newFixedThreadPool(2);
        private final LruCache<String, Bitmap> coverCache = new LruCache<>(32);
        private final ArrayAdapter<PhotoFiles.Pack> packs = new ArrayAdapter<>(
                GalleryActivity.this, android.R.layout.simple_list_item_1) {
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                PackRow row = recycled instanceof PackRow existing ? existing : new PackRow();
                row.bind(getItem(position));
                return row;
            }
        };
        private AlertDialog dialog;
        private int refreshRequest;
        private boolean savingOrder;
        private boolean reloadAfterDrag;

        void show() {
            FrameLayout pane = new FrameLayout(GalleryActivity.this);
            empty.setGravity(Gravity.CENTER);
            pane.addView(empty, new FrameLayout.LayoutParams(-1, -1));
            pane.addView(list, new FrameLayout.LayoutParams(-1, -1));
            dropLine.setBackgroundColor(palette.accent());
            dropLine.setVisibility(View.INVISIBLE);
            dropLine.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            pane.addView(dropLine, new FrameLayout.LayoutParams(-1, dp(2), Gravity.TOP));
            list.setAdapter(packs);
            list.setEmptyView(empty);
            int height = Math.min(dp(360), getResources().getDisplayMetrics().heightPixels / 2);
            LinearLayout form = column();
            form.setPadding(dp(22), 0, dp(22), 0);
            TextView hint = label(getString(R.string.dccon_order_hint), 13, palette.muted(), false);
            hint.setPadding(0, 0, 0, dp(8));
            form.addView(hint);
            form.addView(pane, new LinearLayout.LayoutParams(-1, height, 1));
            dialog = new AlertDialog.Builder(GalleryActivity.this).setTitle(R.string.dccon_manage)
                    .setView(form).setPositiveButton("닫기", null).create();
            dialog.setOnDismissListener(window -> {
                if (shownManagement == this) shownManagement = null;
                covers.shutdownNow();
            });
            dialog.show();
            reloadPacks();
        }

        void reloadPacks() {
            if (list.isDragging() || savingOrder) {
                reloadAfterDrag = true;
                return;
            }
            reloadAfterDrag = false;
            int request = ++refreshRequest;
            commands.execute(() -> {
                try {
                    List<PhotoFiles.Pack> installed = new PhotoFiles(GalleryActivity.this).listPacks();
                    runOnUiThread(() -> {
                        if (isDestroyed() || !dialog.isShowing() || request != refreshRequest) return;
                        if (list.isDragging() || savingOrder) {
                            reloadAfterDrag = true;
                            return;
                        }
                        empty.setText(R.string.dccon_manage_empty);
                        replacePacks(installed);
                    });
                } catch (android.database.sqlite.SQLiteException error) {
                    runOnUiThread(() -> {
                        if (isDestroyed() || !dialog.isShowing() || request != refreshRequest) return;
                        empty.setText(R.string.dccon_manage_load_failed);
                        showError(getString(R.string.dccon_manage_load_failed));
                    });
                }
            });
        }

        private void replacePacks(List<PhotoFiles.Pack> entries) {
            packs.setNotifyOnChange(false);
            packs.clear();
            packs.addAll(entries);
            packs.notifyDataSetChanged();
        }

        private void applyDrop(String id, int slot) {
            if (savingOrder) return;
            List<PhotoFiles.Pack> ordered = new ArrayList<>();
            int source = -1;
            for (int i = 0; i < packs.getCount(); i++) {
                PhotoFiles.Pack pack = packs.getItem(i);
                ordered.add(pack);
                if (pack.path().equals(id)) source = i;
            }
            if (source < 0) return;
            int target = Math.max(0, Math.min(ordered.size() - 1, slot > source ? slot - 1 : slot));
            if (target == source) return;

            PhotoFiles.Pack moved = ordered.remove(source);
            ordered.add(target, moved);
            savingOrder = true;
            replacePacks(ordered);
            List<String> paths = ordered.stream().map(PhotoFiles.Pack::path).collect(Collectors.toList());
            downloads.savePackOrder(paths, saved -> {
                savingOrder = false;
                if (!saved && !isDestroyed() && dialog.isShowing()) reloadPacks();
            });
        }

        private void finishDrag() {
            if (reloadAfterDrag && !savingOrder && dialog.isShowing()) reloadPacks();
        }

        private void confirmDelete(PhotoFiles.Pack pack) {
            new AlertDialog.Builder(GalleryActivity.this).setTitle(R.string.dccon_delete)
                    .setMessage(getString(R.string.dccon_delete_confirm, pack.name()))
                    .setNegativeButton("취소", null)
                    .setPositiveButton(R.string.dccon_delete, (window, which) -> delete(pack))
                    .show();
        }

        private void delete(PhotoFiles.Pack pack) {
            if (!deleting.add(pack.path())) return;
            packs.notifyDataSetChanged();
            downloads.removePack(pack.path(), () -> {
                if (isDestroyed()) return;
                deleting.remove(pack.path());
                if (pack.coverPath() != null) coverCache.remove(pack.coverPath());
                packs.notifyDataSetChanged();
            });
        }

        private ImageButton iconButton(int icon, int backgroundColor) {
            ImageButton control = new ImageButton(GalleryActivity.this);
            control.setImageResource(icon);
            control.setScaleType(ImageView.ScaleType.CENTER);
            control.setColorFilter(palette.accentText());
            control.setBackground(new android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(palette.ripple()), background(backgroundColor, 12), null));
            return control;
        }

        private final class PackRow extends LinearLayout {
            private final ImageView cover;
            private final TextView name;
            private final ImageButton delete;
            private Point touchAnchor;
            private String boundCover;
            private Future<?> coverRequest;

            PackRow() {
                super(GalleryActivity.this);
                setGravity(Gravity.CENTER_VERTICAL);
                setMinimumHeight(dp(58));
                setBackground(new android.graphics.drawable.RippleDrawable(
                        android.content.res.ColorStateList.valueOf(palette.ripple()), null, background(palette.card(), 10)));

                cover = new ImageView(GalleryActivity.this);
                cover.setScaleType(ImageView.ScaleType.FIT_CENTER);
                cover.setBackground(background(palette.pale(), 8));
                cover.setImageResource(R.drawable.ic_image);
                cover.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                addView(cover, new LayoutParams(dp(44), dp(44)));

                name = label("", 16, palette.ink(), true);
                name.setMinHeight(dp(54));
                name.setGravity(Gravity.CENTER_VERTICAL);
                name.setMaxLines(2);
                name.setEllipsize(TextUtils.TruncateAt.END);
                LayoutParams nameSize = new LayoutParams(0, -2, 1);
                nameSize.setMarginStart(dp(10));
                addView(name, nameSize);

                delete = iconButton(R.drawable.ic_delete, palette.pale());
                LayoutParams size = new LayoutParams(dp(44), dp(44));
                size.setMarginStart(dp(8));
                addView(delete, size);
            }

            void bind(PhotoFiles.Pack pack) {
                boolean busy = deleting.contains(pack.path());
                name.setText(pack.name());
                setEnabled(!busy);
                setOnClickListener(view -> {
                    dialog.dismiss();
                    browse(pack.path());
                });
                boolean canReorder = !busy && !savingOrder && packs.getCount() > 1;
                View.OnLongClickListener reorder = canReorder
                        ? view -> list.startReordering(this, pack.path(), touchAnchor) : null;
                setOnLongClickListener(reorder);
                setLongClickable(canReorder);
                delete.setOnLongClickListener(reorder);
                delete.setLongClickable(canReorder);
                delete.setContentDescription(getString(R.string.dccon_delete_named, pack.name()));
                delete.setEnabled(!busy);
                delete.setOnClickListener(view -> confirmDelete(pack));
                bindCover(pack.coverPath());
            }

            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    touchAnchor = new Point(Math.round(event.getX()), Math.round(event.getY()));
                }
                boolean handled = super.dispatchTouchEvent(event);
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) touchAnchor = null;
                return handled;
            }

            private void bindCover(String path) {
                if (Objects.equals(boundCover, path)) return;
                boundCover = path;
                if (coverRequest != null) coverRequest.cancel(true);
                Bitmap cached = path == null ? null : coverCache.get(path);
                if (cached != null) {
                    cover.setImageBitmap(cached);
                    return;
                }
                cover.setImageResource(R.drawable.ic_image);
                if (path == null || covers.isShutdown()) return;
                coverRequest = covers.submit(() -> {
                    try {
                        Bitmap image = PhotoGridAdapter.loadImage(getApplicationContext(), path, dp(96),
                                new CancellationSignal());
                        if (Thread.currentThread().isInterrupted()) return;
                        coverCache.put(path, image);
                        runOnUiThread(() -> {
                            if (dialog.isShowing() && path.equals(boundCover)) cover.setImageBitmap(image);
                        });
                    } catch (IOException ignored) {
                        // Keep the placeholder if the installed image is no longer available.
                    }
                });
            }
        }
    }

    private void showDcconSearch() {
        shownSearch = new DcconSearch();
        shownSearch.show();
    }

    private final class DcconSearch {
        private final LinearLayout form = column();
        private final EditText query = new EditText(GalleryActivity.this);
        private final TextView status = label("", 13, palette.muted(), false);
        private final ListView list = new ListView(GalleryActivity.this);
        private final Set<String> shown = new HashSet<>();
        private final Handler ui = new Handler(Looper.getMainLooper());
        private final Runnable firstPage = this::startSearch;
        private boolean searchQueued;
        private final ExecutorService thumbnails = Executors.newFixedThreadPool(2);
        private final LruCache<String, Bitmap> thumbnailCache = new LruCache<>(40);
        private final ArrayAdapter<DcconDownload.Result> results = new ArrayAdapter<>(
                GalleryActivity.this, android.R.layout.simple_list_item_2) {
            @Override public int getCount() { return super.getCount() + (nextPage > 0 ? 1 : 0); }
            @Override public int getViewTypeCount() { return 2; }
            @Override public int getItemViewType(int position) { return position < super.getCount() ? 0 : 1; }
            @Override public DcconDownload.Result getItem(int position) {
                return position < super.getCount() ? super.getItem(position) : null;
            }

            @Override public View getView(int position, View recycled, ViewGroup parent) {
                if (getItemViewType(position) == 1) return moreRow(recycled);
                SearchResultRow row = recycled instanceof SearchResultRow existing ? existing : new SearchResultRow();
                row.bind(getItem(position));
                return row;
            }
        };
        private AlertDialog dialog;
        private Future<?> pending;
        private String submitted = "";
        private DcconDownload.SearchOrder order = DcconDownload.SearchOrder.NEWEST;
        private DcconDownload.SearchField field = DcconDownload.SearchField.TITLE;
        private int nextPage;
        private int searchGeneration;

        void show() {
            form.setPadding(dp(22), dp(6), dp(22), dp(10));
            LinearLayout filters = row();
            filters.addView(searchFilter(R.string.dccon_search_by_title, R.string.dccon_search_by_creator, index -> {
                DcconDownload.SearchField selected = DcconDownload.SearchField.values()[index];
                if (field == selected) return;
                field = selected;
                query.setHint(field == DcconDownload.SearchField.TITLE
                        ? R.string.dccon_search_hint : R.string.dccon_search_creator_hint);
                queueSearch(query.getText().toString().trim(), true);
            }), new LinearLayout.LayoutParams(0, -2, 1));
            filters.addView(searchFilter(R.string.dccon_search_newest, R.string.dccon_search_popular, index -> {
                DcconDownload.SearchOrder selected = DcconDownload.SearchOrder.values()[index];
                if (order == selected) return;
                order = selected;
                queueSearch(query.getText().toString().trim(), true);
            }), new LinearLayout.LayoutParams(0, -2, 1));
            form.addView(filters, new LinearLayout.LayoutParams(-1, -2));
            query.setSingleLine(true);
            query.setInputType(InputType.TYPE_CLASS_TEXT);
            query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
            query.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(80)});
            query.setHint(R.string.dccon_search_hint);
            query.setOnEditorActionListener((view, action, event) -> {
                if (action != EditorInfo.IME_ACTION_SEARCH) return false;
                getSystemService(InputMethodManager.class).hideSoftInputFromWindow(query.getWindowToken(), 0);
                if (searchQueued) {
                    ui.removeCallbacks(firstPage);
                    firstPage.run();
                } else if (pending == null && results.isEmpty() && !submitted.isEmpty()) {
                    load(1);
                }
                return true;
            });
            query.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                    queueSearch(text.toString().trim(), false);
                }
                @Override public void afterTextChanged(Editable text) {}
            });
            form.addView(query, new LinearLayout.LayoutParams(-1, -2));
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            status.setGravity(Gravity.CENTER);

            results.setNotifyOnChange(false);
            list.setAdapter(results);
            list.setEmptyView(status);
            int height = Math.min(dp(360), getResources().getDisplayMetrics().heightPixels / 2);
            FrameLayout resultPane = new FrameLayout(GalleryActivity.this);
            resultPane.addView(status, new FrameLayout.LayoutParams(-1, -1));
            resultPane.addView(list, new FrameLayout.LayoutParams(-1, -1));
            form.addView(resultPane, new LinearLayout.LayoutParams(-1, height, 1));

            status.setText(R.string.dccon_search_initial);
            dialog = new AlertDialog.Builder(GalleryActivity.this)
                    .setTitle(R.string.dccon_install)
                    .setView(form).setNegativeButton("닫기", null)
                    .setNeutralButton(R.string.dccon_install_link, (window, which) -> showDcconDownload())
                    .create();
            dialog.setOnDismissListener(window -> {
                if (shownSearch == this) shownSearch = null;
                searchGeneration++;
                ui.removeCallbacks(firstPage);
                if (pending != null) pending.cancel(true);
                thumbnails.shutdownNow();
            });
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            dialog.show();
        }

        private Spinner searchFilter(int first, int second, IntConsumer choose) {
            Spinner filter = new Spinner(GalleryActivity.this, Spinner.MODE_DROPDOWN);
            ArrayAdapter<String> options = new ArrayAdapter<>(GalleryActivity.this,
                    android.R.layout.simple_spinner_item, new String[]{getString(first), getString(second)});
            options.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            filter.setAdapter(options);
            filter.setMinimumHeight(dp(44));
            filter.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                    choose.accept(position);
                }
                @Override public void onNothingSelected(AdapterView<?> parent) {}
            });
            return filter;
        }

        private Button moreRow(View recycled) {
            Button more = recycled instanceof Button existing ? existing : button("", false);
            more.setLayoutParams(new AbsListView.LayoutParams(-1, -2));
            more.setText(pending == null ? R.string.dccon_search_more : R.string.dccon_search_loading);
            more.setEnabled(pending == null);
            more.setOnClickListener(view -> {
                if (nextPage > 0 && pending == null) load(nextPage);
            });
            return more;
        }

        private void queueSearch(String term, boolean filtersChanged) {
            if (!filtersChanged && submitted.equals(term)) return;
            submitted = term;
            searchGeneration++;
            if (pending != null) pending.cancel(true);
            pending = null;
            ui.removeCallbacks(firstPage);
            nextPage = 0;
            shown.clear();
            results.setNotifyOnChange(false);
            results.clear();
            results.notifyDataSetChanged();
            searchQueued = !term.isEmpty();
            status.setText(searchQueued ? R.string.dccon_search_loading : R.string.dccon_search_initial);
            if (searchQueued) ui.postDelayed(firstPage, 350);
        }

        private void startSearch() {
            searchQueued = false;
            load(1);
        }

        private void load(int page) {
            int request = ++searchGeneration;
            String term = submitted;
            DcconDownload.SearchOrder requestedOrder = order;
            DcconDownload.SearchField requestedField = field;
            if (pending != null) pending.cancel(true);
            status.setText(R.string.dccon_search_loading);
            pending = searches.submit(() -> {
                try {
                    DcconDownload.SearchPage found = DcconDownload.search(term, page, requestedOrder, requestedField);
                    runOnUiThread(() -> {
                        if (isDestroyed() || !dialog.isShowing() || request != searchGeneration) return;
                        pending = null;
                        results.setNotifyOnChange(false);
                        for (DcconDownload.Result result : found.results()) {
                            if (shown.add(result.id())) results.add(result);
                        }
                        nextPage = found.hasMore() ? page + 1 : 0;
                        results.notifyDataSetChanged();
                        status.setText(R.string.dccon_search_empty);
                    });
                } catch (IOException error) {
                    runOnUiThread(() -> {
                        if (isDestroyed() || !dialog.isShowing() || request != searchGeneration) return;
                        pending = null;
                        status.setText(R.string.dccon_search_retry);
                        results.notifyDataSetChanged();
                        showError(error.getMessage() == null ? getString(R.string.dccon_search_failed) : error.getMessage());
                    });
                }
            });
            if (page > 1) results.notifyDataSetChanged();
        }
        void updateVisibleDownloads(String id) {
            for (int i = 0; i < list.getChildCount(); i++) {
                if (list.getChildAt(i) instanceof SearchResultRow row
                        && (id == null || id.equals(row.boundId))) {
                    row.updateDownload();
                }
            }
        }

        private final class SearchResultRow extends FrameLayout {
            private final ImageView preview;
            private final TextView title;
            private final TextView seller;
            private final TextView downloadStatus;
            private final ImageButton download;
            private String boundId;
            private Future<?> request;

            SearchResultRow() {
                super(GalleryActivity.this);
                int previewSize = dp(48);
                int buttonSize = dp(44);
                setLayoutParams(new AbsListView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
                setMinimumHeight(dp(62));
                setPadding(0, dp(4), 0, dp(4));
                preview = new ImageView(GalleryActivity.this);
                preview.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
                preview.setBackground(background(palette.pale(), 8));
                addView(preview, new LayoutParams(previewSize, previewSize, Gravity.START | Gravity.CENTER_VERTICAL));
                LinearLayout labels = column();
                LayoutParams labelsSize = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER_VERTICAL);
                labelsSize.setMarginStart(previewSize + dp(12));
                labelsSize.setMarginEnd(buttonSize + dp(8));
                addView(labels, labelsSize);
                title = label("", 15, palette.ink(), true);
                title.setMaxLines(2);
                title.setEllipsize(TextUtils.TruncateAt.END);
                labels.addView(title);
                seller = label("", 12, palette.muted(), false);
                seller.setSingleLine(true);
                seller.setEllipsize(TextUtils.TruncateAt.END);
                labels.addView(seller);
                downloadStatus = label("", 12, palette.muted(), false);
                downloadStatus.setVisibility(GONE);
                labels.addView(downloadStatus);

                download = new ImageButton(GalleryActivity.this);
                download.setColorFilter(palette.accentText());
                download.setScaleType(ImageView.ScaleType.CENTER);
                download.setBackground(new android.graphics.drawable.RippleDrawable(
                        android.content.res.ColorStateList.valueOf(palette.ripple()), background(palette.pale(), 12), null));
                download.setOnClickListener(view -> downloads.enqueue(boundId));
                addView(download, new LayoutParams(buttonSize, buttonSize, Gravity.END | Gravity.CENTER_VERTICAL));
            }

            void updateDownload() {
                Integer count = downloads.progress(boundId);
                boolean installed = installedPacks.contains(boundId);
                download.setImageResource(installed ? R.drawable.ic_download_done : R.drawable.ic_download);
                download.setEnabled(count == null && !installed);
                download.setAlpha(count == null ? 1f : 0.5f);
                download.setContentDescription(getString(installed ? R.string.dccon_download_installed
                        : R.string.dccon_download_named, title.getText()));
                if (count == null) {
                    downloadStatus.setVisibility(GONE);
                } else {
                    String progressLabel = switch (count.intValue()) {
                        case DcconDownloads.QUEUED -> getString(R.string.dccon_download_queued);
                        case 0 -> getString(R.string.dccon_download_starting);
                        default -> getString(R.string.dccon_download_count, count);
                    };
                    downloadStatus.setText(progressLabel);
                    downloadStatus.setVisibility(VISIBLE);
                }
            }

            void bind(DcconDownload.Result result) {
                title.setText(result.title());
                seller.setText(result.seller());
                seller.setVisibility(result.seller().isEmpty() ? GONE : VISIBLE);
                boolean reused = result.id().equals(boundId);
                boundId = result.id();
                updateDownload();
                if (reused) return;
                if (request != null) request.cancel(true);
                Bitmap cached = thumbnailCache.get(boundId);
                if (cached != null) {
                    preview.setImageBitmap(cached);
                    return;
                }
                preview.setImageResource(R.drawable.ic_image);
                if (result.thumbnail().isEmpty() || thumbnails.isShutdown()) return;
                request = thumbnails.submit(() -> {
                    try {
                        Bitmap image = DcconDownload.thumbnail(result.thumbnail());
                        if (image == null || Thread.currentThread().isInterrupted()) return;
                        thumbnailCache.put(result.id(), image);
                        runOnUiThread(() -> {
                            if (dialog.isShowing() && result.id().equals(boundId)) preview.setImageBitmap(image);
                        });
                    } catch (IOException ignored) {
                        // Leave a placeholder if the individual preview cannot be loaded.
                    }
                });
            }
        }
    }

    private void showDcconDownload() {
        LinearLayout form = column();
        form.setPadding(dp(22), dp(6), dp(22), dp(14));
        EditText link = field(form, "상세 링크 또는 패키지 번호", "",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.dccon_install_link)
                .setView(form).setNegativeButton("닫기", null).setPositiveButton("다운로드", null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                downloads.enqueue(DcconDownload.packageId(link.getText().toString().trim()));
                dialog.dismiss();
            } catch (IOException error) {
                showError(error.getMessage());
            }
        });
    }

    private EditText field(LinearLayout form, String title, String value, int type) {
        TextView label = label(title, 13, palette.muted(), true);
        label.setPadding(0, dp(9), 0, 0);
        form.addView(label);
        EditText input = new EditText(this);
        input.setId(View.generateViewId());
        label.setLabelFor(input.getId());
        input.setTextSize(16);
        input.setInputType(type);
        input.setSingleLine(true);
        input.setText(value);
        input.setSaveEnabled(false);
        form.addView(input, new LinearLayout.LayoutParams(-1, -2));
        return input;
    }

    int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private TextView label(String text, int size, int color, boolean bold) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(color);
        if (bold) label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return label;
    }

    GradientDrawable background(int color, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(radius));
        return background;
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private Button button(String text, boolean primary) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setTextColor(primary ? AppTheme.ON_ACCENT : palette.accentText());
        button.setTextSize(13);
        button.setText(text);
        button.setMinHeight(dp(44));
        button.setMinimumWidth(0);
        button.setPadding(dp(12), 0, dp(12), 0);
        android.content.res.ColorStateList ripple = android.content.res.ColorStateList
                .valueOf(primary ? 0x40ffffff : palette.ripple());
        button.setBackground(new android.graphics.drawable.RippleDrawable(ripple,
                background(primary ? palette.accent() : palette.pale(), 14), null));
        return button;
    }

    private static String parentPath(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    @android.annotation.SuppressLint("GestureBackNavigation") // Android 13+ uses the registered callback.
    @Override public void onBackPressed() {
        if (!navigateUp()) super.onBackPressed();
    }

    private boolean navigateUp() {
        if (floatingMenu.getVisibility() == View.VISIBLE) {
            showFloatingMenu(false);
            return true;
        }
        if (firstImage != null) {
            selectFirst(null);
            return true;
        }
        if (folder.isEmpty()) return false;
        browse(parentPath(folder));
        return true;
    }

    @Override public void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("folder", folder);
    }

    @Override protected void onStart() {
        super.onStart();
        visible = true;
    }

    @Override protected void onResume() {
        super.onResume();
        if (palette != AppTheme.colors(this)) recreate();
    }

    @Override protected void onStop() {
        visible = false;
        super.onStop();
    }

    @Override public void onDestroy() {
        downloads.removeListener(downloadListener);
        combinations.shutdownNow();
        commands.shutdownNow();
        searches.shutdownNow();
        content.closePreviews();
        photos.close();
        super.onDestroy();
    }
}
