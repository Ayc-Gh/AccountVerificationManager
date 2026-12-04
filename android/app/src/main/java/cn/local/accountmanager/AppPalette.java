package cn.local.accountmanager;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import androidx.core.graphics.ColorUtils;

/** Tonal colors shared by the native application and dialogs. */
public final class AppPalette {
    public record Tone(int fill, int ink) {}

    public final boolean dark;
    public final int background, surface, ink, muted, line, subtle, accent, onAccent, tint, onTint, danger, track;
    public final int codeStart, codeEnd, codeInk, codeMuted, codeAction, codeTrack, codeFill, codeWarning;
    public final int green, yellow, red, greenText, yellowText, redText;
    public final Tone premium, business, plus, neutral;

    private AppPalette(Context context) {
        dark = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        background = context.getColor(R.color.app_chrome_background);
        accent = context.getColor(R.color.app_chrome_accent);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            surface = context.getColor(dark ? android.R.color.system_neutral1_800 : android.R.color.system_neutral1_10);
            ink = context.getColor(dark ? android.R.color.system_neutral1_50 : android.R.color.system_neutral1_900);
            muted = context.getColor(dark ? android.R.color.system_neutral2_200 : android.R.color.system_neutral2_700);
            line = context.getColor(dark ? android.R.color.system_neutral2_700 : android.R.color.system_neutral2_200);
            subtle = context.getColor(dark ? android.R.color.system_neutral2_800 : android.R.color.system_neutral2_100);
            onAccent = context.getColor(dark ? android.R.color.system_accent1_900 : android.R.color.system_accent1_0);
            tint = context.getColor(dark ? android.R.color.system_accent1_800 : android.R.color.system_accent1_100);
            onTint = context.getColor(dark ? android.R.color.system_accent1_100 : android.R.color.system_accent1_800);
            codeStart = context.getColor(android.R.color.system_accent1_800);
            codeEnd = context.getColor(android.R.color.system_accent1_900);
            codeInk = context.getColor(android.R.color.system_accent1_10);
            codeMuted = context.getColor(android.R.color.system_accent1_200);
            codeAction = context.getColor(android.R.color.system_accent1_700);
            codeTrack = context.getColor(android.R.color.system_accent1_700);
            codeFill = context.getColor(android.R.color.system_accent1_200);
            premium = new Tone(context.getColor(dark ? android.R.color.system_accent3_700 : android.R.color.system_accent3_100),
                    context.getColor(dark ? android.R.color.system_accent3_50 : android.R.color.system_accent3_900));
            business = new Tone(context.getColor(dark ? android.R.color.system_accent1_700 : android.R.color.system_accent1_200),
                    context.getColor(dark ? android.R.color.system_accent1_50 : android.R.color.system_accent1_900));
            plus = new Tone(context.getColor(dark ? android.R.color.system_accent2_700 : android.R.color.system_accent2_100),
                    context.getColor(dark ? android.R.color.system_accent2_50 : android.R.color.system_accent2_900));
        } else {
            surface = dark ? 0xff1d2823 : 0xfffdfdfa;
            ink = dark ? 0xffedf3ee : 0xff202d26;
            muted = dark ? 0xffb4c2b8 : 0xff4d5e53;
            line = dark ? 0xff3c4a42 : 0xffd6e0d7;
            subtle = dark ? 0xff332e3d : 0xffeeebf5;
            onAccent = dark ? 0xff1b3425 : Color.WHITE;
            tint = dark ? 0xff2b4034 : 0xffe1ece2;
            onTint = dark ? 0xffd2e8d6 : 0xff324c3c;
            codeStart = 0xff2d4a3b;
            codeEnd = 0xff1e352a;
            codeInk = 0xfff1f8f0;
            codeMuted = 0xffc7decc;
            codeAction = 0xff466052;
            codeTrack = 0xff466052;
            codeFill = 0xffb6d8bd;
            premium = dark ? new Tone(0xff4b3d62, 0xfff1e4ff) : new Tone(0xffeadff7, 0xff443455);
            business = dark ? new Tone(0xff2f4c38, 0xffdbf0dc) : new Tone(0xffd9eadb, 0xff304f36);
            plus = dark ? new Tone(0xff3b4663, 0xffe4ebff) : new Tone(0xffe1e8f7, 0xff3c4a66);
        }
        neutral = new Tone(subtle, ink);
        danger = dark ? 0xffffb6bb : 0xff953d48;
        track = dark ? 0xff45534b : 0xffdfE6df;
        codeWarning = 0xffffd392;
        green = dark ? 0xff9dc8ae : 0xff588067;
        yellow = dark ? 0xffe3be70 : 0xffaa7625;
        red = dark ? 0xffe7a0a8 : 0xffb35b62;
        greenText = dark ? green : 0xff355b45;
        yellowText = dark ? yellow : 0xff785118;
        redText = dark ? red : 0xff8c3742;
    }

    public static AppPalette from(Context context) { return new AppPalette(context); }

    public static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    public GradientDrawable shape(Context context, int color, int radiusDp, boolean outlined) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(context, radiusDp));
        if (outlined) drawable.setStroke(dp(context, 1), line);
        return drawable;
    }

    public RippleDrawable button(Context context, int color, int radiusDp) {
        return new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, dark ? 55 : 32)),
                shape(context, color, radiusDp, false), shape(context, Color.WHITE, radiusDp, false));
    }
}
