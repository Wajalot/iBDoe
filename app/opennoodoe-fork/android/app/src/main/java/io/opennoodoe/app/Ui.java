package io.opennoodoe.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/** The look of iBDoe: the colours of the logo on a night background, line icons, cards, buttons and switches. */
final class Ui {
    static final int NIGHT = 0xFF0B1220, SURFACE = 0xFF141D2E, LINE = 0xFF26324A, TEXT = 0xFFF2F6FC, MUTED = 0xFF9AA8BE, DIM = 0xFF6B7A93;
    static final int CYAN = 0xFF00A9FF, CYAN_DARK = 0xFF0E2A40, MAGENTA = 0xFFFF04E1, MAGENTA_SOFT = 0xFFFF7DEB, MAGENTA_DARK = 0xFF2A0D27;
    static final int GREEN = 0xFF36D399, GREEN_DARK = 0xFF0F2A22, AMBER = 0xFFFFB547, RED = 0xFFFF5C6C, NAV_BG = 0xFF0F1828;
    /** Filled red of the fault codes button (white text on it: 4.6:1). */
    static final int RED_FILL = 0xFFE5484D, RED_SOFT = 0xFFFF8A8E;

    static final Typeface CONDENSED = Typeface.create("sans-serif-condensed", Typeface.BOLD);

    private Ui() {}

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    // ---------------------------------------------------------------- icons

    /** Line icons on a 24 x 24 grid: SVG-like paths (M L H V C Q Z, upper and lower case), circles "O cx cy r", rounded boxes "R x y w h r". '*' fills. */
    static final String
            I_NAV = "M12 2.5L19 20.5L12 16.5L5 20.5Z",
            I_ROUTES = "O6 19 2.5|O18 5 2.5|M8.5 19H15C19.7 19 19.7 12 15 12H9C4.3 12 4.3 5 9 5H15.5",
            I_REC = "O12 12 9|*O12 12 4",
            I_PLUG = "M9 2V8M15 2V8M6 8H18V12C18 15.3 15.3 18 12 18C8.7 18 6 15.3 6 12ZM12 18V22",
            I_SETTINGS = "M4 6H20M4 12H20M4 18H20|*O9 6 2.4|*O15 12 2.4|*O8 18 2.4",
            I_SEARCH = "O11 11 7|M16.5 16.5L21 21",
            I_PASTE = "R8 2.5 8 4 1|M8 4.5H6.5C5.4 4.5 4.5 5.4 4.5 6.5V19.5C4.5 20.6 5.4 21.5 6.5 21.5H17.5C18.6 21.5 19.5 20.6 19.5 19.5V6.5C19.5 5.4 18.6 4.5 17.5 4.5H16",
            I_FILE = "M14 3H6.5C5.4 3 4.5 3.9 4.5 5V19C4.5 20.1 5.4 21 6.5 21H17.5C18.6 21 19.5 20.1 19.5 19V8.5ZM14 3V8.5H19.5",
            I_HOME = "M3 11L12 3.5L21 11M5.5 9.5V20.5H18.5V9.5M10 20.5V15H14V20.5",
            I_WORK = "R3 7 18 13 2|M8 7V5.5C8 4.4 8.9 3.5 10 3.5H14C15.1 3.5 16 4.4 16 5.5V7M3 13H21",
            I_STAR = "M12 3L14.8 8.8L21 9.6L16.5 14L17.6 20.2L12 17.3L6.4 20.2L7.5 14L3 9.6L9.2 8.8Z",
            I_PLUS = "M12 5V19M5 12H19",
            I_CHEVRON = "M9 6L15 12L9 18",
            I_BACK = "M15 6L9 12L15 18",
            I_CLOCK = "O12 12 9|M12 7V12L15.5 14",
            I_WARN = "M12 3.5L21.5 20.5H2.5ZM12 10V14.5M12 17.5V18",
            I_BATTERY = "R2 7 17 10 2|M22 11V13M6 10V14M10 10V14M14 10V14",
            I_SHARE = "M12 3V15M7 8L12 3L17 8M5 14V20H19V14",
            I_INFO = "O12 12 9|M12 11V16.5M12 7.8V8.2",
            I_MOTO = "O5.5 17 3.5|O18.5 17 3.5|M5.5 17L10.5 10H15.5L18.5 17M13 6H16",
            I_CENTER = "O12 12 6|M12 2V6M12 18V22M2 12H6M18 12H22|*O12 12 1.8",
            I_TRASH = "M4 7H20M9 7V4H15V7M6 7L7 21H17L18 7",
            I_MAP = "M9 4L3 6V20L9 18L15 20L21 18V4L15 6ZM9 4V18M15 6V20",
            I_CAMERA = "R3 7 13 10 2|M16 11L21 8V16L16 13",
            I_PIN = "M12 21.5C12 21.5 18.5 15 18.5 9.5C18.5 5.6 15.6 2.5 12 2.5C8.4 2.5 5.5 5.6 5.5 9.5C5.5 15 12 21.5 12 21.5Z|O12 9.5 2.5",
            I_SEND = "M4 12L20 4L14 20L11.5 13.5Z",
            I_HEART = "M12 20C12 20 3.5 14.6 3.5 8.9C3.5 6.2 5.6 4.3 8 4.3C9.7 4.3 11.2 5.3 12 6.7C12.8 5.3 14.3 4.3 16 4.3C18.4 4.3 20.5 6.2 20.5 8.9C20.5 14.6 12 20 12 20Z",
            I_STOP = "*R6 6 12 12 2",
            I_VOICE = "M4 9.5H8L13 5V19L8 14.5H4Z|M16.5 8.5C18 10.5 18 13.5 16.5 15.5M19 6C22 9.5 22 14.5 19 18",
            I_GAUGE = "M4.5 17.5C2.5 12 6.5 5 12 5C17.5 5 21.5 12 19.5 17.5|M12 13L16 8.5|*O12 13 1.6",
            I_CLEAR = "O12 12 9|M9 9L15 15M15 9L9 15",
            I_SAVE = "M12 3V15M7 10L12 15L17 10M5 20H19",
            I_FULL = "M4 9V4H9M15 4H20V9M20 15V20H15M9 20H4V15",
            I_CLOSE = "M6 6L18 18M18 6L6 18",
            I_ROTATE = "R3 9 14 9 2|M10 4.5C14 3 18.5 4.5 20.5 8.5M20.8 4.8V8.8H16.8",
            I_SWAP = "M7 4L3 8L7 12M3 8H17M17 12L21 16L17 20M21 16H7",
            I_NOENTRY = "O12 12 9|M7 12H17",
            I_SHIELD = "M12 3L19.5 6V11.5C19.5 16 16.3 19.7 12 21C7.7 19.7 4.5 16 4.5 11.5V6Z|M8.8 12L11.2 14.4L15.5 9.8",
            I_RELOAD = "M19.5 12C19.5 16.1 16.1 19.5 12 19.5C7.9 19.5 4.5 16.1 4.5 12C4.5 7.9 7.9 4.5 12 4.5C14.4 4.5 16.5 5.6 17.9 7.4|M18.4 3.4V7.6H14.2";

    static final class Icon extends Drawable {
        private final String spec;
        private final int color;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);

        Icon(String spec, int color) {
            this.spec = spec;
            this.color = color;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            stroke.setColor(color);
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(color);
        }

        @Override public void draw(Canvas c) {
            android.graphics.Rect b = getBounds();
            float k = Math.min(b.width(), b.height()) / 24f;
            c.save();
            c.translate(b.left + (b.width() - 24 * k) / 2, b.top + (b.height() - 24 * k) / 2);
            c.scale(k, k);
            stroke.setStrokeWidth(2f);
            for (String part : spec.split("\\|")) {
                boolean filled = part.startsWith("*");
                String p = filled ? part.substring(1) : part;
                Paint paint = filled ? fill : stroke;
                if (p.startsWith("O")) {
                    float[] n = nums(p.substring(1));
                    c.drawCircle(n[0], n[1], n[2], paint);
                } else if (p.startsWith("R")) {
                    float[] n = nums(p.substring(1));
                    c.drawRoundRect(new RectF(n[0], n[1], n[0] + n[2], n[1] + n[3]), n[4], n[4], paint);
                } else {
                    c.drawPath(path(p), paint);
                }
            }
            c.restore();
        }

        @Override public void setAlpha(int alpha) { stroke.setAlpha(alpha); fill.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { stroke.setColorFilter(cf); fill.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        @Override public int getIntrinsicWidth() { return -1; }
        @Override public int getIntrinsicHeight() { return -1; }
    }

    private static float[] nums(String s) {
        String[] t = s.trim().split("[ ,]+");
        float[] n = new float[t.length];
        for (int i = 0; i < t.length; i++) n[i] = Float.parseFloat(t[i]);
        return n;
    }

    /** A small SVG path reader: M L H V C Q Z (absolute upper case, relative lower case). */
    static Path path(String d) {
        Path p = new Path();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("([MLHVCQZmlhvcqz])|(-?\\d*\\.?\\d+(?:e-?\\d+)?)").matcher(d);
        java.util.List<Object> tok = new java.util.ArrayList<>();
        while (m.find()) tok.add(m.group(1) != null ? (Object) m.group(1).charAt(0) : (Object) Float.parseFloat(m.group(2)));
        float x = 0, y = 0, sx = 0, sy = 0;
        char cmd = 'M';
        int i = 0;
        while (i < tok.size()) {
            if (tok.get(i) instanceof Character) { cmd = (Character) tok.get(i++); if (cmd == 'Z' || cmd == 'z') { p.close(); x = sx; y = sy; continue; } }
            boolean rel = Character.isLowerCase(cmd);
            float ox = rel ? x : 0, oy = rel ? y : 0;
            switch (Character.toUpperCase(cmd)) {
                case 'M': x = ox + (Float) tok.get(i++); y = oy + (Float) tok.get(i++); p.moveTo(x, y); sx = x; sy = y; cmd = rel ? 'l' : 'L'; break;
                case 'L': x = ox + (Float) tok.get(i++); y = oy + (Float) tok.get(i++); p.lineTo(x, y); break;
                case 'H': x = ox + (Float) tok.get(i++); p.lineTo(x, y); break;
                case 'V': y = oy + (Float) tok.get(i++); p.lineTo(x, y); break;
                case 'C': {
                    float x1 = ox + (Float) tok.get(i++), y1 = oy + (Float) tok.get(i++), x2 = ox + (Float) tok.get(i++), y2 = oy + (Float) tok.get(i++);
                    x = ox + (Float) tok.get(i++); y = oy + (Float) tok.get(i++);
                    p.cubicTo(x1, y1, x2, y2, x, y);
                    break;
                }
                case 'Q': {
                    float x1 = ox + (Float) tok.get(i++), y1 = oy + (Float) tok.get(i++);
                    x = ox + (Float) tok.get(i++); y = oy + (Float) tok.get(i++);
                    p.quadTo(x1, y1, x, y);
                    break;
                }
                default: i++; break;
            }
        }
        return p;
    }

    static ImageView icon(Context c, String spec, int color, int sizeDp) {
        ImageView v = new ImageView(c);
        v.setImageDrawable(new Icon(spec, color));
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp)));
        return v;
    }

    /** An icon inside a small rounded square (lists and settings). */
    static View iconBox(Context c, String spec, int color, int bg) {
        ImageView v = new ImageView(c);
        v.setImageDrawable(new Icon(spec, color));
        int pad = dp(c, 7);
        v.setPadding(pad, pad, pad, pad);
        v.setBackground(round(bg, 0, 0, dp(c, 10)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(c, 36), dp(c, 36));
        v.setLayoutParams(lp);
        return v;
    }

    // ---------------------------------------------------------------- shapes and text

    static GradientDrawable round(int fill, int strokeColor, int strokeWidth, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(radius);
        if (strokeWidth > 0) g.setStroke(strokeWidth, strokeColor);
        return g;
    }

    /** The same shape with a light ripple when pressed. */
    static Drawable pressable(Drawable shape, int rippleColor) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), shape, null);
    }

    static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView v = new TextView(c);
        v.setText(s);
        v.setTextSize(sp);
        v.setTextColor(color);
        if (bold) v.setTypeface(Typeface.DEFAULT_BOLD);
        return v;
    }

    /** Big condensed text: titles, metres, times (read at a glance). */
    static TextView big(Context c, String s, float sp, int color) {
        TextView v = text(c, s, sp, color, false);
        v.setTypeface(CONDENSED);
        v.setIncludeFontPadding(false);
        return v;
    }

    static TextView section(Context c, String s) {
        TextView v = text(c, s.toUpperCase(java.util.Locale.ROOT), 12, MUTED, true);
        v.setLetterSpacing(0.06f);
        v.setPadding(dp(c, 4), dp(c, 18), 0, dp(c, 8));
        return v;
    }

    static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(round(SURFACE, LINE, dp(c, 1), dp(c, 14)));
        return l;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    static LinearLayout.LayoutParams weight(float w) {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, w);
    }

    static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    static LinearLayout.LayoutParams margins(LinearLayout.LayoutParams lp, int l, int t, int r, int b) {
        lp.setMargins(l, t, r, b);
        return lp;
    }

    static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(LINE);
        v.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 1))));
        return v;
    }

    // ---------------------------------------------------------------- buttons

    static final int PRIMARY = 0, SECONDARY = 1, DANGER = 2, RECORD = 3, ALERT = 4, LIGHT = 5;

    /** A button: PRIMARY cyan (the main action), SECONDARY dark with a line, DANGER magenta, RECORD magenta filled, ALERT red, LIGHT white. */
    static Button button(Context c, String label, String icon, int kind, View.OnClickListener click) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextSize(15);
        b.setStateListAnimator(null);
        b.setMinHeight(dp(c, 48));
        b.setMinimumHeight(dp(c, 48));
        b.setPadding(dp(c, 14), 0, dp(c, 14), 0);
        int fg, bg, line;
        switch (kind) {
            case PRIMARY: fg = NIGHT; bg = CYAN; line = 0; break;
            case DANGER: fg = MAGENTA_SOFT; bg = MAGENTA_DARK; line = MAGENTA; break;
            case RECORD: fg = Color.WHITE; bg = MAGENTA; line = 0; break;
            case ALERT: fg = Color.WHITE; bg = RED_FILL; line = 0; break;
            case LIGHT: fg = NIGHT; bg = TEXT; line = 0; break;
            default: fg = TEXT; bg = SURFACE; line = LINE; break;
        }
        b.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}}, new int[]{DIM, fg}));
        b.setBackground(pressable(new StateBg(c, bg, line), 0x33FFFFFF));
        if (icon != null) {
            Icon d = new Icon(icon, fg);
            int s = dp(c, 20);
            d.setBounds(0, 0, s, s);
            b.setCompoundDrawables(d, null, null, null);
            b.setCompoundDrawablePadding(dp(c, 8));
        }
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setOnClickListener(click);
        return b;
    }

    /** Button background that greys out when disabled. */
    private static final class StateBg extends android.graphics.drawable.StateListDrawable {
        StateBg(Context c, int bg, int line) {
            addState(new int[]{-android.R.attr.state_enabled}, round(SURFACE, LINE, dp(c, 1), dp(c, 14)));
            addState(new int[]{}, round(bg, line, line == 0 ? 0 : dp(c, 1), dp(c, 14)));
        }
    }

    /** A row of a list or a settings card: icon, title, detail, something on the right (text or chevron). */
    static LinearLayout listRow(Context c, String icon, int iconColor, String title, String detail, String right, int rightColor, View.OnClickListener click) {
        LinearLayout r = row(c);
        r.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10));
        r.setMinimumHeight(dp(c, 56));
        if (icon != null) {
            View ib = iconBox(c, icon, iconColor, iconColor == MAGENTA ? MAGENTA_DARK : iconColor == GREEN ? GREEN_DARK : CYAN_DARK);
            r.addView(ib);
        }
        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(icon != null ? dp(c, 12) : 0, 0, dp(c, 8), 0);
        TextView t = text(c, title, 15, TEXT, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(t);
        if (detail != null && !detail.isEmpty()) {
            TextView d = text(c, detail, 12.5f, MUTED, false);
            d.setMaxLines(2);
            d.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(d);
        }
        r.addView(texts, weight(1));
        if (right != null && !right.isEmpty()) {
            TextView rt = text(c, right, 13, rightColor, true);
            rt.setPadding(0, 0, dp(c, 4), 0);
            r.addView(rt);
        }
        if (click != null) {
            r.addView(icon(c, I_CHEVRON, MUTED, 18));
            r.setBackground(pressable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT), 0x22FFFFFF));
            r.setOnClickListener(click);
        }
        return r;
    }

    /** A switch with its title (and an optional detail) for the settings cards. */
    static Switch switchRow(Context c, String title, boolean on, CompoundButton.OnCheckedChangeListener change) {
        Switch s = new Switch(c);
        s.setText(title);
        s.setTextSize(15);
        s.setTextColor(TEXT);
        s.setSaveEnabled(false); // the value comes from the preferences or the service, never from a restored screen
        s.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
        s.setThumbTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{Color.WHITE, MUTED}));
        s.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{CYAN, LINE}));
        s.setChecked(on);
        s.setOnCheckedChangeListener(change);
        return s;
    }

    /** A small rounded label (GPS, Moto, "con OBD2"...). */
    static TextView chip(Context c, String label, String icon, int color, int bg) {
        TextView t = text(c, label, 12, color, true);
        t.setBackground(round(bg, color, dp(c, 1), dp(c, 99)));
        t.setPadding(dp(c, 9), dp(c, 4), dp(c, 10), dp(c, 4));
        t.setGravity(Gravity.CENTER_VERTICAL);
        if (icon != null) {
            Icon d = new Icon(icon, color);
            int s = dp(c, 14);
            d.setBounds(0, 0, s, s);
            t.setCompoundDrawables(d, null, null, null);
            t.setCompoundDrawablePadding(dp(c, 5));
        }
        return t;
    }

    static void setChip(Context c, TextView t, String label, String icon, int color, int bg) {
        t.setText(label);
        t.setTextColor(color);
        t.setBackground(round(bg, color, dp(c, 1), dp(c, 99)));
        if (icon != null) {
            Icon d = new Icon(icon, color);
            int s = dp(c, 14);
            d.setBounds(0, 0, s, s);
            t.setCompoundDrawables(d, null, null, null);
        }
    }
}
