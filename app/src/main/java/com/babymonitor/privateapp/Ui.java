package com.babymonitor.privateapp;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public final class Ui {
    public static final int BG = Color.rgb(245,247,251);
    public static final int WHITE = Color.WHITE;
    public static final int INK = Color.rgb(24,33,51);
    public static final int MUTED = Color.rgb(103,115,138);
    public static final int BRAND = Color.rgb(108,99,255);
    public static final int BRAND_DARK = Color.rgb(80,72,220);
    public static final int SUCCESS = Color.rgb(21,168,117);
    public static final int DANGER = Color.rgb(229,72,77);
    private Ui() {}

    public static int dp(Context c, float v) { return (int) (v * c.getResources().getDisplayMetrics().density + .5f); }

    public static GradientDrawable bg(int color, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    public static GradientDrawable bordered(int color, int stroke, float radiusDp, Context c) {
        GradientDrawable d = bg(color, radiusDp, c);
        d.setStroke(dp(c, 1), stroke);
        return d;
    }

    public static TextView title(Context c, String s, float sp) {
        TextView t = new TextView(c);
        t.setText(s); t.setTextSize(sp); t.setTextColor(INK); t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    public static TextView text(Context c, String s, float sp, int color) {
        TextView t = new TextView(c); t.setText(s); t.setTextSize(sp); t.setTextColor(color); return t;
    }

    public static Button button(Context c, String text, boolean primary) {
        Button b = new Button(c);
        b.setText(text); b.setTextSize(15); b.setAllCaps(false); b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setTextColor(primary ? Color.WHITE : INK);
        b.setBackground(bg(primary ? BRAND : Color.rgb(237,239,246), 16, c));
        b.setPadding(dp(c,18), dp(c,12), dp(c,18), dp(c,12));
        return b;
    }

    public static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c); l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(c,18),dp(c,16),dp(c,18),dp(c,16)); l.setBackground(bg(WHITE,20,c));
        l.setElevation(dp(c,2)); return l;
    }

    public static LinearLayout vertical(Context c) {
        LinearLayout l = new LinearLayout(c); l.setOrientation(LinearLayout.VERTICAL); return l;
    }

    public static LinearLayout horizontal(Context c) {
        LinearLayout l = new LinearLayout(c); l.setOrientation(LinearLayout.HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL); return l;
    }

    public static void add(ViewGroup parent, View child, int w, int h, int mt) {
        ViewGroup.MarginLayoutParams p = new ViewGroup.MarginLayoutParams(w,h); p.topMargin = mt; parent.addView(child,p);
    }

    public static LinearLayout.LayoutParams lp(int w, int h, float weight) { return new LinearLayout.LayoutParams(w,h,weight); }
}
