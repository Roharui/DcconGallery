package com.roharui.dccongallery;

import android.app.AlertDialog;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.PointF;
import android.graphics.drawable.Drawable;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.text.Collator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class KeyboardGallerySettings {
    private static final String ENABLED = "enabled";
    private static final String LEFT = "left";
    private static final String BUTTON_X = "button_x";
    private static final String BUTTON_Y = "button_y";
    private static final String SIZE = "size";
    private static final String PASTE_IMAGE_SIZE = "paste_image_size";
    private static final int DEFAULT_PASTE_IMAGE_SIZE = 128;
    private static final int[] PASTE_IMAGE_SIZES = {0, 96, 128, 160, 192, 256, 384};
    private static final String AUTO_RETURN = "auto_return";
    private static final String DISPLAY_APPS = "display_apps";
    private static final String AUTO_PASTE = "auto_paste";
    private static final String SHARE_ON_FAILURE = "share_on_failure";
    private static final String[] SIZES = {"작게 (40dp)", "보통 (48dp)", "크게 (56dp)"};
    private static final int[] SIZE_DP = {40, 48, 56};

    final SharedPreferences preferences;

    KeyboardGallerySettings(Context context) {
        preferences = context.getSharedPreferences("keyboard_gallery", Context.MODE_PRIVATE);
    }

    boolean enabled() { return preferences.getBoolean(ENABLED, false); }
    boolean left() { return preferences.getBoolean(LEFT, false); }
    PointF customButtonPosition() {
        if (!preferences.contains(BUTTON_X) || !preferences.contains(BUTTON_Y)) return null;
        return new PointF(preferences.getFloat(BUTTON_X, 0), preferences.getFloat(BUTTON_Y, 0));
    }

    void saveButtonPosition(PointF position) {
        preferences.edit().putFloat(BUTTON_X, position.x).putFloat(BUTTON_Y, position.y).apply();
    }

    int buttonSize() { return SIZE_DP[preferences.getInt(SIZE, 1)]; }
    int pasteImageSize() { return preferences.getInt(PASTE_IMAGE_SIZE, DEFAULT_PASTE_IMAGE_SIZE); }
    boolean autoReturn() { return preferences.getBoolean(AUTO_RETURN, true); }
    boolean showsIn(String name) { return packages(DISPLAY_APPS).contains(name); }
    boolean autoPaste(String name) { return packages(AUTO_PASTE).contains(name); }
    boolean shareOnFailure() { return preferences.getBoolean(SHARE_ON_FAILURE, false); }

    private Set<String> packages(String key) {
        return preferences.getStringSet(key, java.util.Collections.emptySet());
    }

    static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    void addImageOptions(LinearLayout content) {
        Context context = content.getContext();
        Button size = addButton(content, null, null);
        Runnable updateValue = () -> size.setText(context.getString(R.string.settings_image_size_value,
                context.getString(R.string.paste_image_size), pasteSizeLabel(context, pasteImageSize())));
        updateValue.run();
        size.setOnClickListener(view -> choosePasteImageSize(context, updateValue));
    }

    void addKeyboardOptions(Activity activity, LinearLayout content) {
        Context context = content.getContext();

        addSwitch(content, "키보드 이미지 보관함 사용", ENABLED, enabled());
        TextView description = new TextView(context);
        description.setText(R.string.keyboard_gallery_access_description);
        description.setPadding(0, 0, 0, dp(context, 8));
        content.addView(description);
        TextView serviceStatus = new TextView(context);
        serviceStatus.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        addButton(content, "Android 접근성 설정 열기", () -> {
            try {
                activity.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            } catch (ActivityNotFoundException error) {
                Toast.makeText(activity, "시스템 설정에서 접근성 메뉴를 열어 주세요.", Toast.LENGTH_SHORT).show();
            }
        });
        content.addView(serviceStatus);
        Runnable updateStatus = () -> serviceStatus.setText(serviceEnabled(context)
                ? "접근성 서비스 사용 중" : "접근성 서비스 권한이 필요합니다.");
        updateStatus.run();
        content.getViewTreeObserver().addOnWindowFocusChangeListener(focused -> {
            if (focused) updateStatus.run();
        });
        addButton(content, "플로팅 버튼 위치", () -> choose(context, "플로팅 버튼 위치",
                new String[]{"키보드 위 오른쪽", "키보드 위 왼쪽"},
                customButtonPosition() == null ? (left() ? 1 : 0) : -1, LEFT));
        addButton(content, "플로팅 버튼 크기", () -> choose(context, "플로팅 버튼 크기",
                SIZES, preferences.getInt(SIZE, 1), SIZE));
        addSwitch(content, "이미지 선택 후 키보드로 자동 복귀", AUTO_RETURN, autoReturn());
        addButton(content, "보관함을 표시할 앱", () -> selectApps(context, DISPLAY_APPS,
                "보관함을 표시할 앱", "선택한 앱에서만 보관함 버튼이 표시됩니다."));
        addButton(content, "이미지 자동 붙여넣기를 시도할 앱", () -> selectApps(context, AUTO_PASTE,
                "이미지 자동 붙여넣기를 시도할 앱",
                "이미지 붙여넣기가 되는 앱을 선택하세요. 텍스트 전용 입력란에서는 붙여넣기를 피하세요."));
        addButton(content, "자동 붙여넣기가 꺼져 있거나 실패할 때", () -> choose(context, "대체 동작",
                new String[]{"클립보드 복사 및 수동 붙여넣기 안내", "시스템 공유 메뉴 열기"},
                shareOnFailure() ? 1 : 0, SHARE_ON_FAILURE));
        TextView tip = new TextView(context);
        tip.setText(R.string.keyboard_gallery_controls_hint);
        tip.setPadding(0, dp(context, 8), 0, dp(context, 8));
        content.addView(tip);
    }

    private static boolean serviceEnabled(Context context) {
        ComponentName component = new ComponentName(context, KeyboardGalleryService.class);
        return context.getSystemService(AccessibilityManager.class).getEnabledAccessibilityServiceList(-1)
                .stream().anyMatch(info -> {
                    android.content.pm.ServiceInfo service = info.getResolveInfo().serviceInfo;
                    return component.equals(new ComponentName(service.packageName, service.name));
                });
    }

    private void addSwitch(LinearLayout parent, String label, String key, boolean checked) {
        Switch toggle = new Switch(parent.getContext());
        toggle.setText(label);
        toggle.setMinHeight(dp(parent.getContext(), 48));
        toggle.setChecked(checked);
        toggle.setOnCheckedChangeListener((view, enabled) -> preferences.edit().putBoolean(key, enabled).apply());
        parent.addView(toggle);
    }

    static Button addButton(LinearLayout parent, String label, Runnable action) {
        Context context = parent.getContext();
        Button button = new Button(context, null, android.R.attr.borderlessButtonStyle);
        button.setText(label);
        button.setAllCaps(false);
        button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        button.setMinHeight(dp(context, 48));
        button.setPadding(0, dp(context, 8), 0, dp(context, 8));
        if (action != null) button.setOnClickListener(view -> action.run());
        parent.addView(button, new LinearLayout.LayoutParams(-1, -2));
        return button;
    }

    private void choose(Context context, String title, String[] labels, int checked, String key) {
        new AlertDialog.Builder(context).setTitle(title)
                .setSingleChoiceItems(labels, checked, (dialog, index) -> {
                    SharedPreferences.Editor edit = preferences.edit();
                    if (SIZE.equals(key)) edit.putInt(key, index);
                    else edit.putBoolean(key, index == 1);
                    if (LEFT.equals(key)) edit.remove(BUTTON_X).remove(BUTTON_Y);
                    edit.apply();
                    dialog.dismiss();
                })
                .setNegativeButton("취소", null).show();
    }

    private static String pasteSizeLabel(Context context, int size) {
        return size == 0 ? context.getString(R.string.paste_image_size_original)
                : context.getString(R.string.paste_image_size_pixels, size);
    }

    private void choosePasteImageSize(Context context, Runnable onChange) {
        String[] labels = new String[PASTE_IMAGE_SIZES.length];
        int current = pasteImageSize();
        int checked = -1;
        for (int i = 0; i < PASTE_IMAGE_SIZES.length; i++) {
            int size = PASTE_IMAGE_SIZES[i];
            labels[i] = pasteSizeLabel(context, size);
            if (size == current) checked = i;
        }
        new AlertDialog.Builder(context).setTitle(R.string.paste_image_size)
                .setSingleChoiceItems(labels, checked, (dialog, index) -> {
                    preferences.edit().putInt(PASTE_IMAGE_SIZE, PASTE_IMAGE_SIZES[index]).apply();
                    onChange.run();
                    dialog.dismiss();
                })
                .setNegativeButton("취소", null).show();
    }

    private void selectApps(Context context, String key, String title, String description) {
        selectApps(context, key, title, description, new HashSet<>(packages(key)));
    }

    private void selectApps(Context context, String key, String title, String description, Set<String> selected) {
        PackageManager manager = context.getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        Map<String, AppChoice> apps = new HashMap<>();
        for (ResolveInfo app : manager.queryIntentActivities(launcher, 0)) {
            String name = app.activityInfo.packageName;
            if (!context.getPackageName().equals(name) && !apps.containsKey(name)) {
                apps.put(name, new AppChoice(name, app.loadLabel(manager).toString(), app));
            }
        }
        for (String name : selected) apps.putIfAbsent(name, new AppChoice(name, name, null));
        List<AppChoice> sorted = new ArrayList<>(apps.values());
        Collator collator = Collator.getInstance();
        sorted.sort((left, right) -> {
            int order = collator.compare(left.label(), right.label());
            return order == 0 ? left.name().compareTo(right.name()) : order;
        });

        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setFocusableInTouchMode(true);
        int padding = dp(context, 20);
        body.setPadding(padding, 0, padding, 0);
        TextView hint = new TextView(context);
        hint.setText(description);
        body.addView(hint);

        EditText search = new EditText(context);
        search.setHint("앱 이름 또는 패키지명 검색");
        search.setSingleLine();
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        body.addView(search);
        TextView empty = new TextView(context);
        empty.setText("일치하는 앱이 없습니다.");
        empty.setGravity(Gravity.CENTER);
        body.addView(empty, new LinearLayout.LayoutParams(-1, dp(context, 56)));
        ListView list = new ListView(context);
        int height = Math.min(dp(context, 360), context.getResources().getDisplayMetrics().heightPixels / 2);
        body.addView(list, new LinearLayout.LayoutParams(-1, height, 1));
        list.setEmptyView(empty);
        AppChoices adapter = new AppChoices(context, sorted, selected);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            String name = adapter.getItem(position).name();
            if (!selected.remove(name)) selected.add(name);
            adapter.notifyDataSetChanged();
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                adapter.filter(text.toString());
                list.setSelection(0);
            }
            @Override public void afterTextChanged(Editable text) {}
        });

        AlertDialog dialog = new AlertDialog.Builder(context).setTitle(title).setView(body)
                .setPositiveButton("저장", (value, which) -> saveApps(key, selected))
                .setNeutralButton("패키지 추가", (value, which) ->
                        addPackage(context, key, title, description, selected))
                .setNegativeButton("취소", null).create();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
    }

    private record AppChoice(String name, String label, ResolveInfo launcher) {}

    private static final class AppChoices extends BaseAdapter {
        private final Context context;
        private final List<AppChoice> all;
        private final Set<String> selected;
        private final android.util.LruCache<String, Drawable> icons = new android.util.LruCache<>(48);
        private List<AppChoice> visible;

        AppChoices(Context context, List<AppChoice> all, Set<String> selected) {
            this.context = context;
            this.all = all;
            this.selected = selected;
            visible = all;
        }

        void filter(String query) {
            String term = query.trim().toLowerCase(Locale.ROOT);
            visible = new ArrayList<>();
            for (AppChoice app : all) {
                if (app.label().toLowerCase(Locale.ROOT).contains(term)
                        || app.name().toLowerCase(Locale.ROOT).contains(term)) visible.add(app);
            }
            notifyDataSetChanged();
        }

        @Override public int getCount() { return visible.size(); }
        @Override public AppChoice getItem(int position) { return visible.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            AppRow row = recycled instanceof AppRow existing ? existing : new AppRow(context);
            AppChoice app = getItem(position);
            Drawable icon = icons.get(app.name());
            if (icon == null) {
                PackageManager manager = context.getPackageManager();
                try {
                    icon = manager.getApplicationIcon(app.name());
                } catch (PackageManager.NameNotFoundException error) {
                    icon = app.launcher() == null ? manager.getDefaultActivityIcon()
                            : app.launcher().loadIcon(manager);
                }
                icons.put(app.name(), icon);
            }
            Drawable.ConstantState state = icon.getConstantState();
            row.icon.setImageDrawable(state == null ? icon : state.newDrawable(context.getResources()));
            row.label.setText(app.label().equals(app.name()) ? app.name()
                    : context.getString(R.string.keyboard_gallery_app_picker_heading, app.label(), app.name()));
            row.checked.setChecked(selected.contains(app.name()));
            return row;
        }
    }

    @android.annotation.SuppressLint("ViewConstructor")
    private static final class AppRow extends LinearLayout {
        final ImageView icon;
        final TextView label;
        final CheckBox checked;

        AppRow(Context context) {
            super(context);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(context, 60));
            icon = new ImageView(context);
            icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(icon, new LayoutParams(dp(context, 36), dp(context, 36)));
            label = new TextView(context);
            LayoutParams labelSize = new LayoutParams(0, -2, 1);
            labelSize.setMarginStart(dp(context, 12));
            addView(label, labelSize);
            checked = new CheckBox(context);
            checked.setClickable(false);
            checked.setFocusable(false);
            addView(checked);
        }
    }

    private void addPackage(Context context, String key, String title, String description, Set<String> selected) {
        EditText input = new EditText(context);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setHint("com.example.app");
        AlertDialog dialog = new AlertDialog.Builder(context).setTitle("패키지 이름")
                .setView(input).setNegativeButton("취소", null).setPositiveButton("추가", null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String name = input.getText().toString().trim();
            if (!name.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*")) {
                Toast.makeText(context, "앱의 패키지 이름을 입력해 주세요.", Toast.LENGTH_SHORT).show();
                return;
            }
            selected.add(name);
            dialog.dismiss();
            selectApps(context, key, title, description, selected);
        });
    }

    private void saveApps(String key, Set<String> selected) {
        preferences.edit().putStringSet(key, new HashSet<>(selected)).apply();
    }
}
