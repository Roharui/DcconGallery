package com.roharui.dccongallery;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.annotation.SuppressLint;
import android.app.KeyguardManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.PointF;
import android.graphics.Rect;
import android.graphics.Region;
import android.graphics.RegionIterator;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.Toast;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class KeyboardGalleryService extends AccessibilityService {
    private static final int WINDOW_EVENTS = AccessibilityEvent.TYPE_WINDOWS_CHANGED
            | AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED | AccessibilityEvent.TYPE_VIEW_FOCUSED
            | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;

    private record Target(int appWindow, int imeWindow, String packageName) {}

    private record Input(Target target, Rect keyboard, Rect editorBounds, Rect usable,
                         AccessibilityNodeInfo editor) implements AutoCloseable {
        @Override public void close() { editor.recycle(); }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable refresh = this::refreshOverlay;
    private final SharedPreferences.OnSharedPreferenceChangeListener settingsChanged =
            (preferences, key) -> {
                if (AppTheme.KEY.equals(key)) clearOverlay();
                refreshSettings();
            };
    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) suspendOverlay();
            else scheduleRefresh();
        }
    };
    private final ExecutorService catalogue = Executors.newSingleThreadExecutor();
    private final ExecutorService images = Executors.newSingleThreadExecutor();
    private WindowManager windows;
    private KeyboardGallerySettings settings;
    private Target target;
    private boolean connected;
    private boolean refreshPending;
    private int focusedWindow = -1;
    private int keyboardWindow = -1;
    private GalleryButton button;
    private Rect buttonBounds;
    private Rect buttonUsable;
    private Region buttonPositions;
    private KeyboardGalleryPanel panel;
    private Rect panelBounds;
    private AccessibilityNodeInfo selectedEditor;
    private Future<?> pendingImage;
    private int imageRequest;

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        if (!connected) {
            windows = getSystemService(WindowManager.class);
            settings = new KeyboardGallerySettings(this);
            settings.preferences.registerOnSharedPreferenceChangeListener(settingsChanged);
            IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(screen, filter, Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(screen, filter);
            connected = true;
        }
        refreshSettings();
    }

    private void refreshSettings() {
        AccessibilityServiceInfo info = getServiceInfo();
        if (info != null) {
            int events = settings.enabled() ? WINDOW_EVENTS : 0;
            if (info.eventTypes != events) {
                info.eventTypes = events;
                if (events == 0) info.flags &= ~AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
                else info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
                setServiceInfo(info);
            }
        }
        if (settings.enabled()) scheduleRefresh();
        else suspendOverlay();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (!connected || !settings.enabled()) return;
        int type = event.getEventType();
        int id = event.getWindowId();
        if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                && id != focusedWindow && id != keyboardWindow) return;
        if (type == AccessibilityEvent.TYPE_VIEW_FOCUSED && id == focusedWindow) hidePanel();
        scheduleRefresh();
    }

    private void scheduleRefresh() {
        if (!connected || refreshPending) return;
        refreshPending = true;
        // Fold the burst of window and IME events into one update per frame.
        main.postDelayed(refresh, 16);
    }

    private void refreshOverlay() {
        refreshPending = false;
        try (Input input = inspect()) {
            if (input == null) {
                clearOverlay();
                return;
            }
            if (!input.target().equals(target)) {
                clearOverlay();
                target = input.target();
            }
            buttonUsable = input.usable();
            int size = dp(settings.buttonSize());
            buttonPositions = safeButtonPositions(input, size);
            Rect placement = buttonPlacement(input, size);
            if (placement == null) {
                clearOverlay();
                return;
            }
            if (panelBounds != null && !panelBounds.equals(input.keyboard())) {
                if (place(panel, input.keyboard(), true)) panelBounds = new Rect(input.keyboard());
                else hidePanel();
            }
            if (button == null) button = createButton();
            if (!placement.equals(buttonBounds)) {
                if (!place(button, placement, buttonBounds != null)) {
                    clearOverlay();
                    return;
                }
                buttonBounds = placement;
            }
            updateButton();
        }
    }

    private Input inspect() {
        focusedWindow = -1;
        keyboardWindow = -1;
        if (!connected || !settings.enabled()
                || getSystemService(KeyguardManager.class).isKeyguardLocked()
                || !getSystemService(PowerManager.class).isInteractive()) return null;

        Rect usable = usableDisplay();
        Rect keyboard = new Rect();
        AccessibilityWindowInfo app = null;
        List<AccessibilityWindowInfo> snapshot = getWindows();
        try {
            // getWindows() returns the default display in decreasing Z order.
            for (AccessibilityWindowInfo window : snapshot) {
                if (window.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD && keyboardWindow == -1) {
                    keyboardWindow = window.getId();
                    if (Build.VERSION.SDK_INT >= 30) {
                        Region region = new Region();
                        window.getRegionInScreen(region);
                        region.getBounds(keyboard);
                    } else {
                        window.getBoundsInScreen(keyboard);
                    }
                }
                if (window.isFocused() && window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
                    app = window;
                    focusedWindow = window.getId();
                }
            }
            if (app == null || app.isInPictureInPictureMode() || !keyboard.intersect(usable)
                    || keyboard.height() < dp(92) || keyboard.width() < dp(92)) return null;

            AccessibilityNodeInfo root = app.getRoot();
            if (root == null) return null;
            try {
                CharSequence packageName = root.getPackageName();
                if (packageName == null || sensitive(root)) return null;
                String name = packageName.toString();
                if (getPackageName().equals(name) || !settings.showsIn(name)) return null;
                AccessibilityNodeInfo editor = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                if (editor == null) return null;

                Rect bounds = new Rect();
                editor.getBoundsInScreen(bounds);
                if (!usableEditor(editor, name) || bounds.isEmpty()) {
                    editor.recycle();
                    return null;
                }
                return new Input(new Target(focusedWindow, keyboardWindow, name),
                        keyboard, bounds, usable, editor);
            } finally {
                root.recycle();
            }
        } finally {
            for (AccessibilityWindowInfo window : snapshot) window.recycle();
        }
    }

    private static boolean usableEditor(AccessibilityNodeInfo editor, String packageName) {
        return editor.isFocused() && editor.isEditable() && editor.isEnabled() && editor.isVisibleToUser()
                && TextUtils.equals(packageName, editor.getPackageName()) && !sensitive(editor);
    }

    private static boolean sensitive(AccessibilityNodeInfo node) {
        if (node.isPassword() || (Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive())) {
            return true;
        }
        int type = node.getInputType();
        int variation = type & InputType.TYPE_MASK_VARIATION;
        return switch (type & InputType.TYPE_MASK_CLASS) {
            case InputType.TYPE_CLASS_TEXT ->
                    variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                            || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                            || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
            case InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
            default -> false;
        };
    }

    private Rect usableDisplay() {
        if (Build.VERSION.SDK_INT >= 30) {
            android.view.WindowMetrics metrics = windows.getMaximumWindowMetrics();
            Rect bounds = metrics.getBounds();
            Insets insets = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            return new Rect(bounds.left + insets.left, bounds.top + insets.top,
                    bounds.right - insets.right, bounds.bottom - insets.bottom);
        }
        Point size = new Point();
        windows.getDefaultDisplay().getRealSize(size);
        WindowInsets insets = button == null ? null : button.getRootWindowInsets();
        if (insets == null) return new Rect(0, 0, size.x, size.y);
        return new Rect(insets.getStableInsetLeft(), insets.getStableInsetTop(),
                size.x - insets.getStableInsetRight(), size.y - insets.getStableInsetBottom());
    }

    private static Region safeButtonPositions(Input input, int size) {
        Rect usable = input.usable();
        Region positions = new Region(usable.left, usable.top, usable.right - size + 1, usable.bottom - size + 1);
        // Each point represents the top-left corner of the whole button.
        for (Rect blocked : new Rect[]{input.keyboard(), input.editorBounds()}) {
            positions.op(blocked.left - size + 1, blocked.top - size + 1,
                    blocked.right, blocked.bottom, Region.Op.DIFFERENCE);
        }
        return positions;
    }

    private Rect nearestButtonPosition(Point requested, int size) {
        RegionIterator iterator = new RegionIterator(buttonPositions);
        Rect area = new Rect();
        Rect nearest = null;
        long bestDistance = Long.MAX_VALUE;
        while (iterator.next(area)) {
            int x = Math.max(area.left, Math.min(requested.x, area.right - 1));
            int y = Math.max(area.top, Math.min(requested.y, area.bottom - 1));
            long dx = (long) x - requested.x;
            long dy = (long) y - requested.y;
            long distance = dx * dx + dy * dy;
            if (distance < bestDistance) {
                nearest = new Rect(x, y, x + size, y + size);
                bestDistance = distance;
            }
        }
        return nearest;
    }

    private Rect buttonPlacement(Input input, int size) {
        if (button != null && button.requestedPosition != null) {
            return nearestButtonPosition(button.requestedPosition, size);
        }
        PointF saved = settings.customButtonPosition();
        if (saved != null) {
            Rect bounds = input.usable();
            Point requested = new Point(bounds.left + Math.round(saved.x * (bounds.width() - size)),
                    bounds.top + Math.round(saved.y * (bounds.height() - size)));
            return nearestButtonPosition(requested, size);
        }
        return defaultButtonPlacement(input, size);
    }

    private Rect defaultButtonPlacement(Input input, int size) {
        Rect keyboard = input.keyboard();
        Rect usable = input.usable();
        Rect editor = input.editorBounds();
        int gap = dp(4);
        int left = Math.max(usable.left, keyboard.left + gap);
        int right = Math.min(usable.right - size, keyboard.right - gap - size);
        int preferred = settings.left() ? left : right;
        int other = settings.left() ? right : left;
        int top = keyboard.top - gap - size;
        Rect candidate = new Rect(preferred, top, preferred + size, top + size);
        if (usable.contains(candidate) && !Rect.intersects(candidate, editor)) return candidate;
        candidate.offsetTo(other, top);
        if (usable.contains(candidate) && !Rect.intersects(candidate, editor)) return candidate;
        // A full-width composing field can sit directly above a docked keyboard.
        candidate.offsetTo(preferred, Math.min(top, editor.top - gap - size));
        if (usable.contains(candidate) && !Rect.intersects(candidate, editor)) return candidate;
        // Leave the keys usable when a floating keyboard is dragged near the top.
        int sideTop = Math.max(usable.top, keyboard.top);
        int outside = settings.left() ? keyboard.left - gap - size : keyboard.right + gap;
        candidate.offsetTo(outside, sideTop);
        if (usable.contains(candidate) && !Rect.intersects(candidate, editor)) return candidate;
        candidate.offsetTo(settings.left() ? keyboard.right + gap : keyboard.left - gap - size, sideTop);
        return usable.contains(candidate) && !Rect.intersects(candidate, editor) ? candidate : null;
    }

    private GalleryButton createButton() {
        AppTheme.Palette palette = AppTheme.colors(this);
        GalleryButton result = new GalleryButton(palette.wrap(this));
        result.setPadding(dp(9), dp(9), dp(9), dp(9));
        result.setScaleType(ImageView.ScaleType.FIT_CENTER);
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.OVAL);
        background.setColor(palette.accent());
        result.setBackground(new RippleDrawable(ColorStateList.valueOf(0x48ffffff), background, null));
        result.setColorFilter(AppTheme.ON_ACCENT);
        result.setOnClickListener(view -> {
            if (panelBounds == null) showPanel();
            else hidePanel();
        });
        return result;
    }

    private final class GalleryButton extends ImageButton {
        private final int touchSlop;
        private Point startPosition;
        private Point requestedPosition;
        private float downX;
        private float downY;

        GalleryButton(Context context) {
            super(context);
            touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    if (buttonBounds == null) return false;
                    startPosition = new Point(buttonBounds.left, buttonBounds.top);
                    downX = event.getRawX();
                    downY = event.getRawY();
                    setPressed(true);
                }
                case MotionEvent.ACTION_MOVE -> {
                    if (startPosition != null) {
                        float dx = event.getRawX() - downX;
                        float dy = event.getRawY() - downY;
                        if (requestedPosition != null || Math.hypot(dx, dy) > touchSlop) {
                            setPressed(false);
                            dragTo(dx, dy);
                        }
                    }
                }
                case MotionEvent.ACTION_UP -> {
                    if (startPosition != null && requestedPosition == null) performClick();
                    else if (requestedPosition != null) {
                        dragTo(event.getRawX() - downX, event.getRawY() - downY);
                        savePosition();
                    }
                    finishGesture();
                }
                case MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> finishGesture();
            }
            return true;
        }

        @Override public boolean performClick() { return super.performClick(); }

        private void dragTo(float dx, float dy) {
            requestedPosition = new Point(startPosition.x + Math.round(dx), startPosition.y + Math.round(dy));
            if (button != this || buttonBounds == null || buttonPositions == null) return;
            Rect placement = nearestButtonPosition(requestedPosition, buttonBounds.width());
            if (placement != null && !placement.equals(buttonBounds)) {
                if (place(this, placement, true)) buttonBounds = placement;
                else clearOverlay();
            }
        }

        private void savePosition() {
            if (button != this || buttonBounds == null || buttonUsable == null) return;
            // Fractions keep the preferred position meaningful after a rotation or size change.
            settings.saveButtonPosition(new PointF(
                    (buttonBounds.left - buttonUsable.left)
                            / (float) Math.max(1, buttonUsable.width() - buttonBounds.width()),
                    (buttonBounds.top - buttonUsable.top)
                            / (float) Math.max(1, buttonUsable.height() - buttonBounds.height())));
        }

        private void finishGesture() {
            setPressed(false);
            startPosition = null;
            if (requestedPosition != null) {
                requestedPosition = null;
                scheduleRefresh();
            }
        }
    }

    private void updateButton() {
        if (button == null) return;
        int label = panelBounds == null ? R.string.keyboard_gallery_title : R.string.keyboard_gallery_return;
        String description = getString(label);
        if (TextUtils.equals(description, button.getContentDescription())) return;
        button.setContentDescription(description);
        button.setTooltipText(description);
        button.setImageResource(panelBounds == null ? R.drawable.ic_image : R.drawable.ic_keyboard);
    }

    private void showPanel() {
        try (Input input = inspect()) {
            if (input == null || !input.target().equals(target)) {
                refreshOverlay();
                return;
            }
            if (panel == null) {
                AppTheme.Palette palette = AppTheme.colors(this);
                panel = new KeyboardGalleryPanel(palette.wrap(this), palette,
                        (first, second) -> select(first, second, false),
                        entry -> select(null, entry, true));
            }
            if (place(panel, input.keyboard(), false)) {
                panelBounds = new Rect(input.keyboard());
                updateButton();
            }
        }
    }

    @SuppressLint("RtlHardcoded") // Accessibility bounds use physical screen coordinates.
    private boolean place(View view, Rect bounds, boolean attached) {
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(bounds.width(), bounds.height(),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.x = bounds.left;
        params.y = bounds.top;
        params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING;
        if (Build.VERSION.SDK_INT >= 30) {
            params.setFitInsetsTypes(0);
            params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        }
        try {
            if (attached) windows.updateViewLayout(view, params);
            else windows.addView(view, params);
            return true;
        } catch (WindowManager.BadTokenException | WindowManager.InvalidDisplayException
                 | IllegalArgumentException | SecurityException error) {
            return false;
        }
    }

    private void select(PhotoFiles.Entry first, PhotoFiles.Entry entry, boolean share) {
        if (panelBounds == null) return;
        try (Input input = inspect()) {
            if (input == null || !input.target().equals(target) || !input.editor().refresh()
                    || !usableEditor(input.editor(), input.target().packageName())) {
                clearOverlay();
                showError("입력란이 바뀌어 이미지 선택을 취소했습니다.");
                return;
            }
            selectedEditor = AccessibilityNodeInfo.obtain(input.editor());
        }
        int request = ++imageRequest;
        int size = share ? 0 : settings.pasteImageSize();
        panel.setPreparing(true);
        pendingImage = images.submit(() -> {
            ClipboardPhotos.Image prepared;
            try {
                prepared = ClipboardPhotos.prepare(this, first, entry, size);
            } catch (IOException | RuntimeException error) {
                if (!Thread.currentThread().isInterrupted()) {
                    android.util.Log.w("Dccon", "Could not prepare clipboard image", error);
                    main.post(() -> {
                        if (request != imageRequest) return;
                        finishPreparation();
                        showError(getString(R.string.clipboard_image_failed));
                    });
                }
                return;
            }
            main.post(() -> {
                if (request == imageRequest) publishImage(first, entry, share, prepared);
            });
        });
    }

    private void publishImage(PhotoFiles.Entry first, PhotoFiles.Entry entry, boolean share,
                              ClipboardPhotos.Image image) {
        try (Input input = inspect()) {
            boolean valid = input != null && input.target().equals(target)
                    && input.editor().equals(selectedEditor) && input.editor().refresh()
                    && usableEditor(input.editor(), input.target().packageName());
            finishPreparation();
            if (!valid) {
                clearOverlay();
                showError("입력란이 바뀌어 이미지 선택을 취소했습니다.");
                return;
            }
            ClipData clip = image.clip(first == null ? entry.name() : getString(R.string.clipboard_image_pair));
            if (share) {
                if (share(clip, image.mime(), image.uri())) {
                    hidePanel();
                    recordUse(null, entry);
                }
                return;
            }

            boolean copied = copy(clip);
            boolean autoPaste = settings.autoPaste(input.target().packageName());
            boolean requested = copied && autoPaste && requestPaste(input);
            if (copied) recordUse(first, entry);
            if (!requested && settings.shareOnFailure()) {
                if (share(clip, image.mime(), image.uri())) {
                    hidePanel();
                    if (!copied) recordUse(first, entry);
                }
                return;
            }
            if (!copied) {
                showError("클립보드에 복사할 수 없습니다. 이미지를 길게 누른 뒤 공유를 선택해 주세요.");
                return;
            }

            if (requested) {
                panel.setStatus("붙여넣기를 요청했습니다. 입력란에서 결과를 확인해 주세요.");
            } else if (autoPaste) {
                showError("자동 붙여넣기에 실패했습니다. 직접 붙여넣거나 이미지를 공유하세요.");
            } else if (!settings.autoReturn()) {
                panel.setStatus("입력란에서 직접 붙여넣을 수 있습니다.");
            }
            if (settings.autoReturn()) hidePanel();
        }
    }

    private void finishPreparation() {
        pendingImage = null;
        if (selectedEditor != null) {
            selectedEditor.recycle();
            selectedEditor = null;
        }
        panel.setPreparing(false);
    }

    private boolean copy(ClipData clip) {
        try {
            // The OS grants the receiving UID read access when it obtains this clip.
            // Reading the clipboard here would require foreground focus on Android 10+.
            getSystemService(ClipboardManager.class).setPrimaryClip(clip);
            return true;
        } catch (SecurityException | IllegalArgumentException | IllegalStateException error) {
            return false;
        }
    }

    private boolean requestPaste(Input selected) {
        // Discover ACTION_PASTE after publishing the clip: some editors only advertise it then.
        try (Input current = inspect()) {
            if (current == null || !selected.target().equals(current.target())
                    || !selected.editor().equals(current.editor())) return false;
            AccessibilityNodeInfo editor = current.editor();
            return editor.refresh() && usableEditor(editor, current.target().packageName())
                    && editor.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_PASTE)
                    && editor.performAction(AccessibilityNodeInfo.ACTION_PASTE);
        } catch (SecurityException | IllegalStateException error) {
            return false;
        }
    }

    private boolean share(ClipData clip, String mime, Uri uri) {
        Intent send = new Intent(Intent.ACTION_SEND).setType(mime)
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(clip);
        Intent chooser = Intent.createChooser(send, getString(R.string.keyboard_gallery_sharing))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(chooser);
            return true;
        } catch (ActivityNotFoundException | SecurityException error) {
            showError("시스템 공유 메뉴를 열 수 없습니다.");
            return false;
        }
    }

    private void showError(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void recordUse(PhotoFiles.Entry first, PhotoFiles.Entry entry) {
        catalogue.execute(() -> {
            try {
                new PhotoFiles(this).recordTap(entry.path(), first == null ? null : first.path());
            } catch (android.database.sqlite.SQLiteException error) {
                android.util.Log.w("Dccon", "Could not update favorites", error);
            }
        });
    }

    private void hidePanel() {
        if (panelBounds == null) return;
        if (pendingImage != null) {
            imageRequest++;
            pendingImage.cancel(true);
            finishPreparation();
        }
        removeOverlay(panel);
        panelBounds = null;
        updateButton();
    }

    private void clearOverlay() {
        hidePanel();
        if (panel != null) {
            panel.close();
            panel = null;
        }
        if (buttonBounds != null) removeOverlay(button);
        button = null;
        buttonBounds = null;
        buttonUsable = null;
        buttonPositions = null;
        target = null;
    }

    private void removeOverlay(View view) {
        try {
            windows.removeViewImmediate(view);
        } catch (IllegalArgumentException ignored) {
            // The system may already have removed service windows during disconnect.
        }
    }

    private void suspendOverlay() {
        main.removeCallbacks(refresh);
        refreshPending = false;
        clearOverlay();
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        suspendOverlay();
        scheduleRefresh();
    }

    @Override public void onInterrupt() { suspendOverlay(); }

    @Override public boolean onUnbind(Intent intent) {
        disconnect();
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() {
        disconnect();
        catalogue.shutdown();
        images.shutdownNow();
        super.onDestroy();
    }

    private void disconnect() {
        if (!connected) return;
        connected = false;
        unregisterReceiver(screen);
        settings.preferences.unregisterOnSharedPreferenceChangeListener(settingsChanged);
        suspendOverlay();
    }

    private int dp(int value) { return KeyboardGallerySettings.dp(this, value); }
}
