package com.roharui.dccongallery;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.app.AlertDialog;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toolbar;

public final class SettingsActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        AppTheme.Palette palette = AppTheme.colors(this);
        setTheme(palette.style());
        super.onCreate(state);

        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        screen.setBackgroundColor(palette.surface());

        Toolbar toolbar = new Toolbar(this);
        toolbar.setTitle(R.string.settings_title);
        toolbar.setTitleTextColor(palette.ink());
        Drawable back = getDrawable(R.drawable.ic_back).mutate();
        back.setTint(palette.ink());
        toolbar.setNavigationIcon(back);
        toolbar.setNavigationContentDescription(R.string.settings_back);
        toolbar.setNavigationOnClickListener(view -> finish());
        screen.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(56)));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setId(R.id.settings_scroll);
        screen.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(8), dp(16), dp(16));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));

        KeyboardGallerySettings settings = new KeyboardGallerySettings(this);
        addThemeOption(addSection(content, R.string.settings_appearance, palette));
        settings.addImageOptions(addSection(content, R.string.settings_images, palette));
        settings.addKeyboardOptions(this, addSection(content, R.string.keyboard_gallery_title, palette));
        setContentView(screen);
        applyInsets(screen);
        palette.applySystemBars(getWindow());
    }

    private void addThemeOption(LinearLayout section) {
        AppTheme current = AppTheme.selected(this);
        Button option = KeyboardGallerySettings.addButton(section, getString(R.string.settings_color_theme_value,
                getString(R.string.settings_color_theme), getString(current.label)), this::chooseTheme);
        option.setTextColor(AppTheme.colors(this).accentText());
    }

    private void chooseTheme() {
        AppTheme current = AppTheme.selected(this);
        AppTheme[] themes = AppTheme.values();
        String[] labels = new String[themes.length];
        for (int i = 0; i < themes.length; i++) labels[i] = getString(themes[i].label);
        new AlertDialog.Builder(this).setTitle(R.string.settings_color_theme)
                .setSingleChoiceItems(labels, current.ordinal(), (dialog, index) -> {
                    dialog.dismiss();
                    if (themes[index] != current) {
                        themes[index].save(this);
                        recreate();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private LinearLayout addSection(LinearLayout content, int title, AppTheme.Palette palette) {
        Context context = content.getContext();
        TextView heading = new TextView(context);
        heading.setText(title);
        heading.setTextAppearance(android.R.style.TextAppearance_Material_Subhead);
        heading.setTextColor(palette.ink());
        heading.setPadding(dp(4), dp(8), 0, dp(8));
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        content.addView(heading);

        LinearLayout options = new LinearLayout(context);
        options.setOrientation(LinearLayout.VERTICAL);
        options.setPadding(dp(16), dp(4), dp(16), dp(4));
        GradientDrawable background = new GradientDrawable();
        background.setColor(palette.card());
        background.setCornerRadius(dp(16));
        options.setBackground(background);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
        size.bottomMargin = dp(12);
        content.addView(options, size);
        return options;
    }

    private void applyInsets(View screen) {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            screen.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return WindowInsets.CONSUMED;
            });
            screen.requestApplyInsets();
        }
    }

    private int dp(int value) { return KeyboardGallerySettings.dp(this, value); }
}
