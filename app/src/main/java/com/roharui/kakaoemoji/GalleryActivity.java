package com.roharui.kakaoemoji;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

public final class GalleryActivity extends Activity {
    static final int INK = 0xff192d24;
    static final int MUTED = 0xff52665d;
    static final int GREEN = 0xff315f51;
    static final int SURFACE = 0xfff4f6f0;
    static final int PALE = 0xffe4ece1;
    static final int WHITE = 0xfffdfefb;

    private record FolderView(String path, List<PhotoFiles.Entry> listing,
                              List<PhotoFiles.Entry> tabs, List<PhotoFiles.Entry> images) {}

    private final ExecutorService commands = Executors.newSingleThreadExecutor();
    private final ExecutorService combinations = Executors.newSingleThreadExecutor();
    private int copyRequest;
    private LinearLayout screen;
    private FrameLayout drawer;
    private float touchX;
    private float touchY;
    private boolean drawerGesture;
    private boolean consumeGesture;
    private FrameLayout content;
    private LinearLayout folderRows;
    private PhotoGridAdapter photos;
    private GridView grid;
    private PhotoFiles.Entry firstImage;
    private String folder = "";
    private int generation;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) folder = state.getString("folder", "");
        createScreen();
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
        screen.setBackgroundColor(SURFACE);
        FrameLayout root = new FrameLayout(this);
        root.addView(screen, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            screen.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left + dp(20), bars.top + dp(16), bars.right + dp(20),
                        bars.bottom + dp(12));
                return insets;
            });
            screen.requestApplyInsets();
        } else {
            getWindow().setStatusBarColor(SURFACE);
            getWindow().setNavigationBarColor(SURFACE);
            screen.setPadding(dp(20), dp(16), dp(20), dp(12));
        }
        folderRows = column();
        screen.addView(folderRows);
        content = new FrameLayout(this);
        screen.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        grid = new GridView(this);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(dp(102));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(8));
        grid.setVerticalSpacing(dp(8));
        grid.setClipToPadding(false);
        grid.setPadding(0, 0, 0, dp(8));
        photos = new PhotoGridAdapter(this);
        grid.setAdapter(photos);
        grid.setOnItemClickListener((list, view, position, id) -> open(photos.getItem(position)));
        grid.setOnItemLongClickListener((list, view, position, id) -> {
            PhotoFiles.Entry entry = photos.getItem(position);
            selectFirst(firstImage != null && firstImage.path().equals(entry.path()) ? null : entry);
            if (firstImage != null) Toast.makeText(this, "오른쪽에 붙일 디시콘을 탭하세요.", Toast.LENGTH_SHORT).show();
            return true;
        });

        createDrawer(root);
    }

    private void createDrawer(FrameLayout root) {
        drawer = new FrameLayout(this);
        drawer.setBackgroundColor(0x66000000);
        drawer.setOnClickListener(view -> closeDrawer());
        drawer.setVisibility(View.GONE);
        root.addView(drawer, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout menu = column();
        menu.setBackgroundColor(SURFACE);
        menu.setPadding(dp(16), dp(52), dp(16), dp(16));
        menu.setClickable(true);
        int width = Math.min(dp(280), getResources().getDisplayMetrics().widthPixels - dp(48));
        drawer.addView(menu, new FrameLayout.LayoutParams(width, -1, Gravity.LEFT));
        drawerButton(menu, "디시콘 다운로드", this::showDcconDownload);
        drawerButton(menu, "즐겨찾기 기록 초기화", this::confirmResetFavorites);
    }

    private Button drawerButton(LinearLayout menu, String label, Runnable action) {
        Button item = button(label, false);
        item.setOnClickListener(view -> {
            closeDrawer();
            action.run();
        });
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, dp(52));
        size.bottomMargin = dp(8);
        menu.addView(item, size);
        return item;
    }

    private void closeDrawer() {
        drawer.setVisibility(View.GONE);
        screen.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                touchX = event.getX();
                touchY = event.getY();
                drawerGesture = drawer != null && drawer.getVisibility() != View.VISIBLE
                        && (touchX < dp(40) || touchY >= folderRows.getBottom() + screen.getTop());
                consumeGesture = false;
            }
            case MotionEvent.ACTION_MOVE -> {
                float dx = event.getX() - touchX;
                float dy = Math.abs(event.getY() - touchY);
                if (drawerGesture && !consumeGesture && dx > dp(64) && dx > dy * 1.6f) {
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                    drawer.setVisibility(View.VISIBLE);
                    screen.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                    consumeGesture = true;
                }
            }
        }
        return consumeGesture || super.dispatchTouchEvent(event);
    }

    private void browse(String path) {
        browse(path, false);
    }

    private void browse(String path, boolean selectFirst) {
        folder = path;
        int request = ++generation;
        photos.setEntries(Collections.emptyList());
        showMessage("사진과 폴더 불러오는 중…", null, null, null, true);
        commands.execute(() -> {
            try {
                FolderView view = loadFolder(path, selectFirst);
                runOnUiThread(() -> {
                    if (isDestroyed() || request != generation) return;
                    showFolder(view);
                });
            } catch (android.database.sqlite.SQLiteException error) {
                runOnUiThread(() -> {
                    if (isDestroyed() || request != generation) return;
                    showMessage("폴더를 열 수 없습니다", error.getMessage(), "다시 시도",
                            () -> browse(path, selectFirst), false);
                });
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
        return new FolderView(path, listing, tabs, images);
    }

    private void showFolder(FolderView view) {
        folder = view.path();
        folderRows.removeAllViews();
        addFolderRow(view.tabs(), folder);
        if (view.images().isEmpty()) {
            showEmptyFolder(view.listing());
            return;
        }
        photos.setEntries(view.images());
        content.removeAllViews();
        content.addView(grid, new FrameLayout.LayoutParams(-1, -1));
        grid.setSelection(0);
    }

    private static List<PhotoFiles.Entry> folders(List<PhotoFiles.Entry> listing) {
        return listing.stream().filter(PhotoFiles.Entry::directory)
                .collect(Collectors.toList());
    }

    private void addFolderRow(List<PhotoFiles.Entry> folders, String active) {
        if (folders.isEmpty()) return;
        HorizontalScrollView scroller = new HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        LinearLayout tabs = row();
        tabs.setPadding(0, 0, 0, dp(8));
        View selectedTab = null;
        for (PhotoFiles.Entry entry : folders) {
            boolean isActive = entry.path().equals(active);
            boolean favorite = PhotoFiles.FAVORITES.equals(entry.path());
            Button tab = button(favorite ? "⭐" : entry.name(), isActive);
            if (favorite) {
                tab.setContentDescription(entry.name());
                tab.setPadding(0, 0, 0, 0);
            }
            tab.setSingleLine(true);
            tab.setEllipsize(TextUtils.TruncateAt.END);
            tab.setMaxWidth(dp(200));
            tab.setSelected(isActive);
            tab.setOnClickListener(view -> browse(entry.path()));
            LinearLayout.LayoutParams width = new LinearLayout.LayoutParams(favorite ? dp(44) : -2, -2);
            width.rightMargin = dp(8);
            tabs.addView(tab, width);
            if (isActive) selectedTab = tab;
        }
        scroller.addView(tabs);
        folderRows.addView(scroller);
        if (selectedTab != null) {
            View tab = selectedTab;
            scroller.post(() -> scroller.scrollTo(tab.getLeft(), 0));
        }
    }

    private void showEmptyFolder(List<PhotoFiles.Entry> listing) {
        if (PhotoFiles.FAVORITES.equals(folder)) {
            showMessage("아직 즐겨찾기가 없습니다", "사진을 탭하면 즐겨찾기에 표시됩니다.", null, null, false);
        } else if (listing.isEmpty() && folder.isEmpty()) {
            showMessage("저장된 디시콘이 없습니다", null, "디시콘 다운로드", this::showDcconDownload, false);
        } else {
            showMessage("이 폴더에 사진이 없습니다", null, null, null, false);
        }
    }

    private void showMessage(String title, String explanation, String action, Runnable listener,
                             boolean loading) {
        content.removeAllViews();
        LinearLayout box = column();
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(16), dp(16), dp(16), dp(16));
        if (loading) {
            ProgressBar progress = new ProgressBar(this);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(30), dp(30));
            size.bottomMargin = dp(16);
            box.addView(progress, size);
        }
        TextView headline = label(title, 19, INK, true);
        headline.setGravity(Gravity.CENTER);
        box.addView(headline);
        if (explanation != null) {
            TextView description = label(explanation, 14, MUTED, false);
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
        content.addView(box, new FrameLayout.LayoutParams(-1, -1));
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

    private void copyImage(PhotoFiles.Entry first, PhotoFiles.Entry entry) {
        int request = ++copyRequest;
        if (first == null) {
            publishCopy(null, entry, ClipboardPhotos.original(this, entry));
            return;
        }
        combinations.execute(() -> {
            try {
                Uri uri = ClipboardPhotos.copyPair(this, first, entry);
                runOnUiThread(() -> {
                    if (!isDestroyed() && request == copyRequest) publishCopy(first, entry, uri);
                });
            } catch (IOException error) {
                runOnUiThread(() -> {
                    if (!isDestroyed() && request == copyRequest) {
                        Toast.makeText(this, "사진을 복사할 수 없습니다.", Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void publishCopy(PhotoFiles.Entry first, PhotoFiles.Entry entry, Uri uri) {
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        clipboard.setPrimaryClip(new ClipData(first == null ? entry.name() : "합친 디시콘",
                new String[] {first == null ? entry.mime() : uri.getLastPathSegment().endsWith(".webp") ? "image/webp" : "image/png"}, new ClipData.Item(uri)));
        if (Build.VERSION.SDK_INT < 33) {
            Toast.makeText(this, "사진을 복사했습니다.", Toast.LENGTH_SHORT).show();
        }
        int request = generation;
        boolean favorites = PhotoFiles.FAVORITES.equals(folder);
        commands.execute(() -> {
            try {
                PhotoFiles files = new PhotoFiles(this);
                files.recordTap(entry.path());
                if (first != null) files.recordTap(first.path());
                if (favorites) {
                    List<PhotoFiles.Entry> ranked = files.list(PhotoFiles.FAVORITES);
                    runOnUiThread(() -> {
                        if (!isDestroyed() && request == generation) photos.setEntries(ranked);
                    });
                }
            } catch (android.database.sqlite.SQLiteException error) {
                android.util.Log.w("Dccon", "Could not update favorites", error);
            }
        });
    }

    private void confirmResetFavorites() {
        new AlertDialog.Builder(this).setTitle("즐겨찾기 기록 초기화")
                .setMessage("디시콘을 탭한 횟수와 최근 사용 기록을 지울까요?")
                .setNegativeButton("취소", null)
                .setPositiveButton("초기화", (dialog, which) -> commands.execute(() -> {
                    try {
                        new PhotoFiles(this).clearFavorites();
                        runOnUiThread(() -> {
                            if (isDestroyed()) return;
                            if (PhotoFiles.FAVORITES.equals(folder)) browse(folder);
                            Toast.makeText(this, "즐겨찾기 기록을 초기화했습니다.", Toast.LENGTH_SHORT).show();
                        });
                    } catch (android.database.sqlite.SQLiteException error) {
                        runOnUiThread(() -> {
                            if (!isDestroyed()) Toast.makeText(this,
                                    "즐겨찾기 기록을 초기화할 수 없습니다.", Toast.LENGTH_SHORT).show();
                        });
                    }
                })).show();
    }

    private void showDcconDownload() {
        LinearLayout form = column();
        form.setPadding(dp(22), dp(6), dp(22), dp(14));
        EditText link = field(form, "상세 링크 또는 패키지 번호", "",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        TextView status = label("", 13, MUTED, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        form.addView(status);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("디시콘 다운로드")
                .setView(form).setNegativeButton("닫기", null).setPositiveButton("다운로드", null).create();
        dialog.show();
        Button start = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Button cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        start.setOnClickListener(view -> {
            String id;
            try {
                id = DcconDownload.packageId(link.getText().toString().trim());
            } catch (IOException error) {
                link.setError(error.getMessage());
                return;
            }
            start.setEnabled(false);
            cancel.setEnabled(false);
            link.setEnabled(false);
            dialog.setCancelable(false);
            status.setText("묶음 정보 불러오는 중…");
            commands.execute(() -> {
                try {
                    DcconDownload.save(new PhotoFiles(this), id, count -> runOnUiThread(() -> {
                        if (dialog.isShowing()) status.setText(count + "장 다운로드");
                    }));
                    runOnUiThread(() -> {
                        if (isDestroyed()) return;
                        dialog.dismiss();
                        browse(id);
                        Toast.makeText(this, "디시콘을 저장했습니다.", Toast.LENGTH_SHORT).show();
                    });
                } catch (IOException | android.database.sqlite.SQLiteException error) {
                    runOnUiThread(() -> {
                        if (isDestroyed()) return;
                        status.setText(error instanceof IOException ? error.getMessage() : "디시콘을 저장할 수 없습니다.");
                        start.setEnabled(true);
                        cancel.setEnabled(true);
                        link.setEnabled(true);
                        dialog.setCancelable(true);
                    });
                }
            });
        });
    }

    private EditText field(LinearLayout form, String title, String value, int type) {
        TextView label = label(title, 13, MUTED, true);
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
        button.setTextColor(primary ? WHITE : GREEN);
        button.setTextSize(13);
        button.setText(text);
        button.setMinHeight(dp(44));
        button.setMinimumWidth(0);
        button.setPadding(dp(12), 0, dp(12), 0);
        android.content.res.ColorStateList ripple = android.content.res.ColorStateList
                .valueOf(primary ? 0x40ffffff : 0x24315f51);
        button.setBackground(new android.graphics.drawable.RippleDrawable(ripple,
                background(primary ? GREEN : PALE, 14), null));
        return button;
    }

    private static String parentPath(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    @Override public void onBackPressed() {
        if (!navigateUp()) super.onBackPressed();
    }

    private boolean navigateUp() {
        if (drawer.getVisibility() == View.VISIBLE) {
            closeDrawer();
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

    @Override public void onDestroy() {
        combinations.shutdownNow();
        commands.shutdownNow();
        photos.close();
        super.onDestroy();
    }
}
