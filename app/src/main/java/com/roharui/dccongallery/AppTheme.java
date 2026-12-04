package com.roharui.dccongallery;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Build;
import android.view.ContextThemeWrapper;
import android.view.Window;
import android.view.WindowInsetsController;

enum AppTheme {
    SYSTEM("system", R.string.theme_system, null),
    DCINSIDE("dcinside", R.string.theme_dcinside, new Palette(R.style.Theme_DcconGallery, false,
            0xff202541, 0xff555e77, 0xfff5f6fa, 0xffffffff, 0xffe7eaf6, 0xff3b4890, 0xff3b4890)),
    DARK("dark", R.string.theme_dark, new Palette(R.style.Theme_DcconGallery_Dark, true,
            0xffeff1fc, 0xffbec6df, 0xff171a27, 0xff20253a, 0xff2c3350, 0xff3b4890, 0xffbcc7ff)),
    FOREST("forest", R.string.theme_forest, new Palette(R.style.Theme_DcconGallery_Forest, false,
            0xff192d24, 0xff52665d, 0xfff4f6f0, 0xfffdfefb, 0xffe4ece1, 0xff315f51, 0xff315f51)),
    OCEAN("ocean", R.string.theme_ocean, new Palette(R.style.Theme_DcconGallery_Ocean, false,
            0xff152e42, 0xff4c6274, 0xffeff5fa, 0xfffcfdff, 0xffdfedf7, 0xff245f86, 0xff245f86)),
    LAVENDER("lavender", R.string.theme_lavender, new Palette(R.style.Theme_DcconGallery_Lavender, false,
            0xff2d2341, 0xff645773, 0xfff6f1fa, 0xfffffbff, 0xffede3f6, 0xff66458a, 0xff66458a));

    static final String KEY = "app_color_theme";
    static final int ON_ACCENT = 0xfffdfefb;
    final int label;
    private final String id;
    private final Palette palette;

    AppTheme(String id, int label, Palette palette) {
        this.id = id;
        this.label = label;
        this.palette = palette;
    }

    static AppTheme selected(Context context) {
        String id = preferences(context).getString(KEY, SYSTEM.id);
        for (AppTheme theme : values()) {
            if (theme.id.equals(id)) return theme;
        }
        return SYSTEM;
    }

    static Palette colors(Context context) {
        AppTheme chosen = selected(context);
        if (chosen != SYSTEM) return chosen.palette;
        boolean dark = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        return dark ? DARK.palette : DCINSIDE.palette;
    }

    void save(Context context) {
        preferences(context).edit().putString(KEY, id).apply();
    }

    private static SharedPreferences preferences(Context context) {
        return new KeyboardGallerySettings(context).preferences;
    }

    record Palette(int style, boolean dark, int ink, int muted, int surface, int card,
                   int pale, int accent, int accentText) {
        Context wrap(Context context) { return new ContextThemeWrapper(context, style); }

        int ripple() { return 0x24000000 | (accentText & 0xffffff); }

        void applySystemBars(Window window) {
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController controller = window.getInsetsController();
                if (controller != null) {
                    int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    controller.setSystemBarsAppearance(dark ? 0 : mask, mask);
                }
            } else {
                window.setStatusBarColor(surface);
                window.setNavigationBarColor(surface);
            }
        }
    }
}
