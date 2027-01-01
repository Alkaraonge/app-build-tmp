package com.ahmed.tvlivevip;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * حارس التشغيل — © أحمد عبد الكريم.
 * بعض شاشات السيارات (مثل جيلي بنظام Flyme Auto) ممكن يطلع عليها التطبيق شاشة سوداء:
 * كرت الشاشة ما يرسم الواجهة، أو محرك العرض ينهار ويعيد نفسه بدون توقف.
 * هذا الحارس:
 *  1) إذا التشغيلة السابقة ما وصلت للواجهة مرتين ورا بعض، يشغّل «الرسم البرمجي» تلقائياً (بدون كرت الشاشة).
 *  2) إذا الواجهة ما اشتغلت خلال 12 ثانية، يعرض شاشة أندرويد عادية (مو WebView) فيها تقرير وأزرار.
 *  3) يوقف حلقة إعادة التشغيل اللانهائية لما محرك العرض ينهار بسرعة ورا بعض.
 *  4) يرسل تقرير تقني مختصر للمطوّر (نوع الجهاز، أندرويد، نسخة WebView، قياس الشاشة) بدون أي بيانات شخصية.
 */
public final class BootGuard {
    private BootGuard() {}

    private static final String DIAG_URL = "https://zvpsqtojebktrhrfsbgg.supabase.co/rest/v1/app_diag";
    private static final String DIAG_KEY = "sb_publishable_fuKYMjMaAeTyc16FVsF2hQ_RXALq8Ik";
    private static final long TIMEOUT_MS = 12_000L;

    private static volatile boolean ready = false;
    private static View overlay;
    private static String appName = "app", appVer = "";

    private static SharedPreferences sp(Context c) { return c.getSharedPreferences("bootguard", Context.MODE_PRIVATE); }

    /** هل الرسم البرمجي مفعّل (بدون كرت الشاشة)؟ */
    public static boolean software(Context c) { return sp(c).getBoolean("sw", false); }

    /** يُستدعى قبل تحميل الصفحة مباشرة. */
    public static void beforeLoad(Activity a, WebView w, String app, String ver) {
        appName = app; appVer = ver == null ? "" : ver; ready = false;
        SharedPreferences p = sp(a);
        // رسم برمجي فعّلناه تلقائياً قبل 3 أيام: نجرب كرت الشاشة مرة ثانية (إذا فشل يرجع وحده)
        if (p.getBoolean("sw_auto", false) && System.currentTimeMillis() - p.getLong("sw_at", 0) > 3 * 86400_000L) {
            p.edit().putBoolean("sw", false).putBoolean("sw_auto", false).apply();
        }
        int fails = p.getInt("fails", 0);
        if (p.getBoolean("pending", false)) fails++;          // التشغيلة السابقة ما وصلت للواجهة
        SharedPreferences.Editor e = p.edit().putBoolean("pending", true).putInt("fails", fails);
        if (fails >= 2 && !p.getBoolean("sw", false) && !p.getBoolean("sw_user", false)) {
            e.putBoolean("sw", true).putBoolean("sw_auto", true).putLong("sw_at", System.currentTimeMillis());   // فشلين ورا بعض: نجرب بدون كرت الشاشة
        }
        e.apply();
        if (software(a)) {
            try { w.setLayerType(View.LAYER_TYPE_SOFTWARE, null); } catch (Throwable ignore) {}
        }
        final Activity act = a;
        final WebView web = w;
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() {
                if (ready || act.isFinishing()) return;
                if (Build.VERSION.SDK_INT >= 17 && act.isDestroyed()) return;
                String why = "الواجهة ما اشتغلت خلال 12 ثانية";
                send(act, "boot-timeout", report(act, web, why));
                show(act, web, why);
            }
        }, TIMEOUT_MS);
    }

    /** الواجهة اشتغلت فعلاً (تُستدعى من JavaScript أو من التطبيق). */
    public static void ok(final Activity a) {
        ready = true;
        SharedPreferences p = sp(a);
        p.edit().putBoolean("pending", false).putInt("fails", 0).putInt("gone_n", 0).apply();
        a.runOnUiThread(new Runnable() { @Override public void run() { hide(); } });
    }

    /**
     * محرك العرض انهار. يرجّع true إذا مسموح نعيد التشغيل، و false إذا صارت حلقة انهيارات
     * (3 خلال دقيقتين) — وقتها يعرض الحارس شاشته بدل إعادة التشغيل اللانهائية.
     */
    public static boolean rendererGone(Activity a, boolean crashed) {
        SharedPreferences p = sp(a);
        long now = System.currentTimeMillis();
        int n = (now - p.getLong("gone_at", 0) < 120_000L) ? p.getInt("gone_n", 0) + 1 : 1;
        SharedPreferences.Editor e = p.edit().putLong("gone_at", now).putInt("gone_n", n);
        if (n >= 2 && !p.getBoolean("sw", false) && !p.getBoolean("sw_user", false)) e.putBoolean("sw", true).putBoolean("sw_auto", true).putLong("sw_at", now);
        e.apply();
        if (n < 3) return true;
        String why = "محرك العرض انهار " + n + " مرات ورا بعض (" + (crashed ? "crash" : "ذاكرة") + ")";
        send(a, "renderer-loop", report(a, null, why));
        show(a, null, why);
        return false;
    }

    // ---------------- التقرير ----------------
    public static String report(Activity a, WebView w, String why) {
        StringBuilder b = new StringBuilder();
        b.append(appName).append(' ').append(appVer).append('\n');
        b.append(Build.MANUFACTURER).append(' ').append(Build.BRAND).append(' ').append(Build.MODEL)
         .append(" (").append(Build.DEVICE).append(")\n");
        b.append("Android ").append(Build.VERSION.RELEASE).append(" API ").append(Build.VERSION.SDK_INT).append('\n');
        b.append(Build.DISPLAY).append('\n');
        b.append("WebView: ").append(webViewInfo(a)).append('\n');
        try {
            boolean car = a.getPackageManager().hasSystemFeature("android.hardware.type.automotive");
            b.append("Automotive: ").append(car).append('\n');
        } catch (Throwable ignore) {}
        try {
            DisplayMetrics dm = a.getResources().getDisplayMetrics();
            b.append("Screen: ").append(dm.widthPixels).append('x').append(dm.heightPixels)
             .append(" @").append(dm.density).append(" dpi").append(dm.densityDpi).append('\n');
        } catch (Throwable ignore) {}
        if (w != null) {
            try { b.append("View: ").append(w.getWidth()).append('x').append(w.getHeight())
                   .append(" progress ").append(w.getProgress()).append('%').append('\n'); } catch (Throwable ignore) {}
        }
        SharedPreferences p = sp(a);
        b.append("Render: ").append(p.getBoolean("sw", false) ? "software" : "gpu")
         .append(p.getBoolean("sw_auto", false) ? " (auto)" : "")
         .append(" • fails ").append(p.getInt("fails", 0)).append(" • gone ").append(p.getInt("gone_n", 0)).append('\n');
        b.append(why);
        return b.toString();
    }

    public static String webViewInfo(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                android.content.pm.PackageInfo pi = WebView.getCurrentWebViewPackage();
                if (pi == null) return "none";
                return pi.packageName + " " + pi.versionName;
            }
        } catch (Throwable t) { return "error " + t.getClass().getSimpleName(); }
        return "?";
    }

    /** إرسال التقرير للمطوّر: مرة كل 6 ساعات لكل نوع، بدون بيانات شخصية. */
    public static void send(Context c, final String kind, final String err) {
        final SharedPreferences p = sp(c);
        long now = System.currentTimeMillis();
        if (now - p.getLong("sent_" + kind, 0) < 6 * 3600_000L) return;
        p.edit().putLong("sent_" + kind, now).apply();
        String scr = "";
        try { DisplayMetrics dm = c.getResources().getDisplayMetrics(); scr = dm.widthPixels + "x" + dm.heightPixels + "@" + dm.density; } catch (Throwable ignore) {}
        final String screen = scr;
        final String ua = webViewInfo(c);
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    org.json.JSONObject o = new org.json.JSONObject();
                    o.put("app", appName.toLowerCase(java.util.Locale.US).replace(' ', '-'));
                    o.put("kind", kind);
                    o.put("ver", cut(appVer, 30));
                    o.put("err", cut(err, 800));
                    o.put("ua", cut(ua, 300));
                    o.put("screen", cut(screen, 30));
                    java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL(DIAG_URL).openConnection();
                    h.setConnectTimeout(10000); h.setReadTimeout(10000);
                    h.setRequestMethod("POST"); h.setDoOutput(true);
                    h.setRequestProperty("apikey", DIAG_KEY);
                    h.setRequestProperty("Content-Type", "application/json");
                    h.setRequestProperty("Prefer", "return=minimal");
                    java.io.OutputStream os = h.getOutputStream();
                    os.write(o.toString().getBytes("UTF-8")); os.close();
                    h.getResponseCode(); h.disconnect();
                } catch (Throwable ignore) {}
            }
        }).start();
    }

    private static String cut(String s, int n) { if (s == null) return ""; return s.length() > n ? s.substring(0, n) : s; }

    // ---------------- الشاشة الأصلية (بدون WebView) ----------------
    private static void hide() {
        try { if (overlay != null && overlay.getParent() != null) ((ViewGroup) overlay.getParent()).removeView(overlay); } catch (Throwable ignore) {}
        overlay = null;
    }

    private static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    private static Button btn(final Activity a, String t, int color, View.OnClickListener l) {
        Button b = new Button(a);
        b.setText(t); b.setAllCaps(false); b.setTextColor(Color.WHITE); b.setTextSize(17);
        GradientDrawable g = new GradientDrawable(); g.setColor(color); g.setCornerRadius(dp(a, 24));
        b.setBackground(g);
        b.setPadding(dp(a, 22), dp(a, 10), dp(a, 22), dp(a, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(a, 6), dp(a, 6), dp(a, 6), dp(a, 6));
        b.setLayoutParams(lp);
        b.setOnClickListener(l);
        return b;
    }

    public static void show(final Activity a, final WebView w, final String why) {
        a.runOnUiThread(new Runnable() { @Override public void run() {
            if (ready) return;
            hide();
            final String rep = report(a, w, why);
            final SharedPreferences p = sp(a);
            FrameLayout shade = new FrameLayout(a);
            shade.setBackgroundColor(Color.parseColor("#F20B1220"));
            shade.setClickable(true);
            ScrollView sv = new ScrollView(a);
            LinearLayout col = new LinearLayout(a);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);
            col.setPadding(dp(a, 24), dp(a, 24), dp(a, 24), dp(a, 24));

            TextView t = new TextView(a);
            t.setText(appName + " — الواجهة ما ظهرت");
            t.setTextColor(Color.WHITE); t.setTextSize(24); t.setTypeface(Typeface.DEFAULT_BOLD); t.setGravity(Gravity.CENTER);
            col.addView(t);

            TextView m = new TextView(a);
            boolean sw = p.getBoolean("sw", false);
            m.setText(sw
                    ? "التطبيق شغّال بالرسم البرمجي (بدون كرت الشاشة) ومع ذلك الواجهة ما ظهرت. جرّب إعادة المحاولة، أو رجّع الرسم العادي."
                    : "شاشة هذي السيارة ما رسمت واجهة التطبيق. جرّب «الرسم البرمجي» — يشغّل الواجهة بدون كرت الشاشة ويحل الشاشة السوداء بأغلب الشاشات.");
            m.setTextColor(Color.parseColor("#D0D7E2")); m.setTextSize(16); m.setGravity(Gravity.CENTER);
            m.setPadding(0, dp(a, 10), 0, dp(a, 10));
            col.addView(m);

            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER);
            row.addView(btn(a, sw ? "الرسم العادي" : "الرسم البرمجي", Color.parseColor("#16A34A"), new View.OnClickListener() {
                @Override public void onClick(View v) {
                    boolean now = !p.getBoolean("sw", false);
                    p.edit().putBoolean("sw", now).putBoolean("sw_user", !now).putBoolean("sw_auto", false)
                            .putBoolean("pending", false).putInt("fails", 0).putInt("gone_n", 0).apply();
                    hide(); a.recreate();
                }
            }));
            row.addView(btn(a, "إعادة المحاولة", Color.parseColor("#0284C7"), new View.OnClickListener() {
                @Override public void onClick(View v) {
                    p.edit().putBoolean("pending", false).putInt("gone_n", 0).apply();
                    hide(); a.recreate();
                }
            }));
            row.addView(btn(a, "أرسل التقرير", Color.parseColor("#7C3AED"), new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try {
                        Intent s = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, rep);
                        a.startActivity(Intent.createChooser(s, appName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (Throwable ignore) {}
                }
            }));
            col.addView(row);

            TextView r = new TextView(a);
            r.setText(rep);
            r.setTextColor(Color.parseColor("#9FB0C8")); r.setTextSize(12); r.setTypeface(Typeface.MONOSPACE);
            r.setTextDirection(View.TEXT_DIRECTION_LTR); r.setGravity(Gravity.LEFT);
            GradientDrawable g = new GradientDrawable(); g.setColor(Color.parseColor("#111A2E")); g.setCornerRadius(dp(a, 10));
            r.setBackground(g); r.setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 10));
            r.setTextIsSelectable(true);
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rl.topMargin = dp(a, 14);
            col.addView(r, rl);

            TextView c = new TextView(a);
            c.setText("© أحمد عبد الكريم"); c.setTextColor(Color.parseColor("#66738A")); c.setTextSize(12);
            c.setPadding(0, dp(a, 12), 0, 0);
            col.addView(c);

            sv.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            FrameLayout.LayoutParams sl = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
            shade.addView(sv, sl);
            overlay = shade;
            a.addContentView(shade, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            try { shade.bringToFront(); } catch (Throwable ignore) {}
        }});
    }
}
