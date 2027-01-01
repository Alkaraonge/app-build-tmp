package com.ahmed.tvlivevip;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.provider.Settings;
import androidx.core.content.FileProvider;
import java.io.File;
import java.io.FileOutputStream;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import androidx.webkit.WebViewAssetLoader;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A-Live TV (by A-IM) — واجهة الموقع داخل WebView.
 * - الملفات من assets عبر https://appassets.androidplatform.net (حتى يشتغل localStorage).
 * - طلبات البث (m3u8 / ts / mp3 ...) تمر بوكيل داخلي يضيف ترويسات CORS،
 *   فتشتغل القنوات اللي المتصفح العادي يمنعها، ومعها روابط http.
 * - زر التدوير بالموقع يدوّر الشاشة فعلياً عبر Android.rotate().
 */
public class MainActivity extends Activity {
    private static final String HOST = "appassets.androidplatform.net";
    private WebView web;
    private FrameLayout root;
    private View fullView;
    private WebChromeClient.CustomViewCallback fullCb;
    private WebViewAssetLoader assets;
    private int prevOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // تسجيل أي عطل غير متوقع حتى يُرسل كتقرير (رموز فقط) عند التشغيل التالي
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, ex) -> {
            try { saveCrash(ex); } catch (Throwable ignore) {}
            if (prev != null) prev.uncaughtException(t, ex);
        });
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#E9B4D8"));
        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#E9B4D8"));
        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        // منع قائمة النسخ/الترجمة عند الضغط المطوّل
        web.setOnLongClickListener(v -> true);
        web.setLongClickable(false);
        web.setHapticFeedbackEnabled(false);

        assets = new WebViewAssetLoader.Builder()
                .setDomain(HOST)
                .addPathHandler("/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setGeolocationEnabled(false);
        if (Build.VERSION.SDK_INT >= 26) s.setSafeBrowsingEnabled(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setUserAgentString(s.getUserAgentString() + " TVLiveVIP/1.0");

        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new Chrome());
        // حارس التشغيل: يمنع الشاشة السوداء على شاشات السيارات (جيلي Flyme Auto وغيرها)
        String ver = "";
        try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignore) {}
        BootGuard.beforeLoad(this, web, "A-Live TV", ver);
        if (b != null) web.restoreState(b);
        else web.loadUrl("https://" + HOST + "/index.html");
        askPermsOnce();
    }

    /** كل الصلاحيات اللي يحتاجها التطبيق تُطلب مرة وحدة بأول تشغيل.
     *  ميزة جديدة تحتاج صلاحية؟ أضفها هنا + في AndroidManifest، وتنطلب تلقائياً بأول تشغيل بعد التحديث. */
    static final String[] PERMS = {
            "android.permission.POST_NOTIFICATIONS"   // إشعارات التحديث والاشتراكات (أندرويد 13+)
    };

    private void askPermsOnce() {
        if (Build.VERSION.SDK_INT < 23) return;
        android.content.SharedPreferences p = getSharedPreferences("alive", MODE_PRIVATE);
        java.util.ArrayList<String> need = new java.util.ArrayList<>();
        for (String x : PERMS) {
            if (x.endsWith("POST_NOTIFICATIONS") && Build.VERSION.SDK_INT < 33) continue;
            if (p.getBoolean("asked:" + x, false)) continue;
            if (checkSelfPermission(x) != android.content.pm.PackageManager.PERMISSION_GRANTED) need.add(x);
            p.edit().putBoolean("asked:" + x, true).apply();
        }
        if (!need.isEmpty()) {
            try { requestPermissions(need.toArray(new String[0]), 7); } catch (Exception ignore) {}
        }
    }

    static final int VOICE = 41;

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == VOICE) {
            String t = "";
            if (res == RESULT_OK && data != null) {
                java.util.ArrayList<String> r = data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS);
                if (r != null && !r.isEmpty()) t = r.get(0);
            }
            if (t.length() > 120) t = t.substring(0, 120);
            web.evaluateJavascript("window.onVoice&&onVoice(" + org.json.JSONObject.quote(t) + ")", null);
        }
    }

    /** وكيل: يجيب الطلب بنفسه ويضيف CORS. الصور والخطوط تمر مباشرة. */
    static final java.util.concurrent.ConcurrentHashMap<String, String[]> HDR = new java.util.concurrent.ConcurrentHashMap<>();

    private class Client extends WebViewClient {
        /** إذا انهار محرك العرض (نفاد ذاكرة مثلاً) لا نطفّي التطبيق: نسجّل ونعيد فتح الشاشة */
        @Override
        public boolean onRenderProcessGone(WebView v, android.webkit.RenderProcessGoneDetail d) {
            try {
                try (FileOutputStream o = new FileOutputStream(new File(getFilesDir(), "crash.txt"))) {
                    o.write(("RenderProcessGone: " + (Build.VERSION.SDK_INT >= 26 && d.didCrash() ? "crash" : "oom") + "\nWebView").getBytes("UTF-8"));
                }
            } catch (Exception ignore) {}
            try { ((ViewGroup) v.getParent()).removeView(v); v.destroy(); } catch (Exception ignore) {}
            // حلقة انهيارات (3 خلال دقيقتين) = شاشة سوداء بلا نهاية: نوقف ونعرض شاشة الحارس
            if (BootGuard.rendererGone(MainActivity.this, Build.VERSION.SDK_INT >= 26 && d.didCrash())) recreate();
            return true;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
            Uri u = req.getUrl();
            if (HOST.equals(u.getHost())) {
                if ("/index.html".equals(u.getPath()) || "/".equals(u.getPath())) {
                    WebResourceResponse w = webOverride();
                    if (w != null) return w;
                }
                return assets.shouldInterceptRequest(u);
            }
            String scheme = u.getScheme();
            if (!"GET".equalsIgnoreCase(req.getMethod())) return null;
            if (!"http".equals(scheme) && !"https".equals(scheme)) return null;
            String accept = req.getRequestHeaders().get("Accept");
            if (accept != null && (accept.startsWith("image/") || accept.contains("text/css"))) return null;
            String host = u.getHost() == null ? "" : u.getHost();
            if (host.endsWith("googleapis.com") || host.endsWith("gstatic.com")) return null;
            try {
                return proxy(u.toString(), req.getRequestHeaders(), 0);
            } catch (Exception e) {
                return null; // نخلي WebView يحاول بنفسه
            }
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
            if (HOST.equals(req.getUrl().getHost())) return false;
            openExternal(req.getUrl().toString());
            return true;
        }
    }

    private WebResourceResponse proxy(String url, Map<String, String> in, int hops) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(12000);
        c.setReadTimeout(20000);
        for (Map.Entry<String, String> h : in.entrySet()) {
            String k = h.getKey();
            if (k.equalsIgnoreCase("Origin") || k.equalsIgnoreCase("Referer") || k.equalsIgnoreCase("Host")
                    || k.equalsIgnoreCase("X-Requested-With") || k.toLowerCase().startsWith("sec-")) continue;
            c.setRequestProperty(k, h.getValue());
        }
        // بعض سيرفرات القنوات (MBC/شاهد) ترفض الطلب (403) بدون صفحة مصدر معروفة
        String host = c.getURL().getHost();
        if (host.endsWith("edgenextcdn.net") || host.endsWith("mbc.net")) {
            c.setRequestProperty("Referer", "https://shahid.mbc.net/");
            c.setRequestProperty("Origin", "https://shahid.mbc.net");
        }
        // ترويسات خاصة بالقناة (Referer / User-Agent) يحددها ملف القنوات لكل سيرفر
        String[] hv = HDR.get(host);
        if (hv != null) {
            if (hv[0] != null && !hv[0].isEmpty()) c.setRequestProperty("User-Agent", hv[0]);
            if (hv[1] != null && !hv[1].isEmpty()) {
                c.setRequestProperty("Referer", hv[1]);
                try { Uri r = Uri.parse(hv[1]); if (r.getScheme() != null && r.getHost() != null) c.setRequestProperty("Origin", r.getScheme() + "://" + r.getHost()); } catch (Exception ignore) {}
            }
        }
        int code = c.getResponseCode();
        if (code >= 300 && code < 400 && hops < 5) {
            String loc = c.getHeaderField("Location");
            c.disconnect();
            if (loc != null) return proxy(new URL(new URL(url), loc).toString(), in, hops + 1);
        }
        String type = c.getContentType();
        String mime = "application/octet-stream", enc = null;
        if (type != null) {
            String[] p = type.split(";");
            mime = p[0].trim();
            for (String x : p) if (x.trim().toLowerCase().startsWith("charset=")) enc = x.trim().substring(8);
        }
        Map<String, String> out = new HashMap<>();
        for (Map.Entry<String, List<String>> h : c.getHeaderFields().entrySet()) {
            if (h.getKey() == null || h.getValue() == null || h.getValue().isEmpty()) continue;
            String k = h.getKey();
            if (k.toLowerCase().startsWith("access-control-")) continue;
            if (k.equalsIgnoreCase("Content-Encoding") || k.equalsIgnoreCase("Transfer-Encoding")) continue;
            out.put(k, h.getValue().get(0));
        }
        out.put("Access-Control-Allow-Origin", "*");
        out.put("Access-Control-Allow-Headers", "*");
        out.put("Access-Control-Expose-Headers", "*");
        InputStream body = code >= 400 ? c.getErrorStream() : c.getInputStream();
        if (body == null) body = new java.io.ByteArrayInputStream(new byte[0]);
        String reason = c.getResponseMessage();
        if (reason == null || reason.isEmpty()) reason = code >= 400 ? "Error" : "OK";
        if (code < 200 || code >= 300 && code < 400) code = 200;
        return new WebResourceResponse(mime, enc, code, reason, out, body);
    }

    /** ملء الشاشة للفيديو. */
    private class Chrome extends WebChromeClient {
        /** إخفاء صورة التشغيل الرمادية الافتراضية للفيديو في WebView */
        @Override
        public android.graphics.Bitmap getDefaultVideoPoster() {
            return android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888);
        }

        @Override
        public void onShowCustomView(View view, CustomViewCallback cb) {
            if (fullView != null) { cb.onCustomViewHidden(); return; }
            fullView = view;
            fullCb = cb;
            root.addView(view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            web.setVisibility(View.GONE);
            immersive(true);
            // ملء الشاشة: الشاشة تدور حسب ما يمسك المستخدم الجهاز
            prevOrientation = getRequestedOrientation();
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR);
        }

        @Override
        public void onHideCustomView() {
            if (fullView == null) return;
            root.removeView(fullView);
            fullView = null;
            web.setVisibility(View.VISIBLE);
            if (fullCb != null) fullCb.onCustomViewHidden();
            immersive(false);
            setRequestedOrientation(prevOrientation);
        }
    }

    private void immersive(boolean on) {
        View d = getWindow().getDecorView();
        d.setSystemUiVisibility(on
                ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                : View.SYSTEM_UI_FLAG_VISIBLE);
    }

    private void saveCrash(Throwable ex) throws Exception {
        String at = "";
        for (StackTraceElement el : ex.getStackTrace()) {
            if (el.getClassName().startsWith("com.ahmed")) { at = el.getClassName().replaceAll(".*\\.", "") + "." + el.getMethodName() + ":" + el.getLineNumber(); break; }
        }
        String msg = ex.getClass().getSimpleName() + ": " + String.valueOf(ex.getMessage());
        msg = msg.replaceAll("[^A-Za-z0-9 ._:;,()=/-]", " ");
        if (msg.length() > 190) msg = msg.substring(0, 190);
        try (FileOutputStream o = new FileOutputStream(new File(getFilesDir(), "crash.txt"))) {
            o.write((msg + "\n" + at).getBytes("UTF-8"));
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean inPip, android.content.res.Configuration cfg) {
        super.onPictureInPictureModeChanged(inPip, cfg);
        if (web != null) web.evaluateJavascript("window.setPip&&setPip(" + inPip + ")", null);
    }

    /** واجهة JS: Android.rotate() */
    private class Bridge {
        @JavascriptInterface
        public void rotate() {
            runOnUiThread(() -> {
                boolean land = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
                setRequestedOrientation(land
                        ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                        : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            });
        }

        /** معلومات الواجهة الحالية: نسختها وبصمتها ونسخة التطبيق */
        @JavascriptInterface
        public String webInfo() {
            try {
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("v", wp().getLong("v", 0));
                o.put("sha", currentWebSha());
                o.put("vc", myVersionCode());
                o.put("ota", webServedOnce);
                return o.toString();
            } catch (Exception e) { return "{}"; }
        }

        /** تنزيل واجهة جديدة موقّعة (تتطبق بالفتحة الجاية أو فوراً عبر webApply) */
        @JavascriptInterface
        public void webUpdate(String json) { new Thread(() -> webDownload(json)).start(); }

        /** الواجهة اشتغلت بنجاح — نثبّتها */
        @JavascriptInterface
        public void webOk() { wp().edit().putBoolean("pending", false).apply(); BootGuard.ok(MainActivity.this); }

        /** تطبيق الواجهة الجديدة الآن */
        @JavascriptInterface
        public void webApply() {
            // التطبيق المتعمّد مو خلل: نشيل علامة "قيد التأكيد" قبل إعادة التحميل،
            // وإلا webOverride يحسبها تشغيلة فاشلة ويرجع الواجهة المدمجة ويحرق النسخة.
            wp().edit().putBoolean("pending", false).apply();
            runOnUiThread(() -> { webServedOnce = false; web.reload(); });
        }

        /** الرجوع للواجهة المدمجة بالتطبيق */
        @JavascriptInterface
        public void webReset() {
            new java.io.File(webDir(), "index.html").delete();
            wp().edit().remove("sha").remove("v").putBoolean("pending", false).apply();
            runOnUiThread(() -> { webServedOnce = false; web.reload(); });
        }

        /** تسجيل الدخول بحساب Google (Credential Manager) — النتيجة ترجع لـ onGoogle(idToken, خطأ) */
        @JavascriptInterface
        public void googleSignIn(String webClientId) {
            runOnUiThread(() -> {
                try {
                    androidx.credentials.CredentialManager cm = androidx.credentials.CredentialManager.create(MainActivity.this);
                    com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption opt =
                            new com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption.Builder(webClientId).build();
                    androidx.credentials.GetCredentialRequest req = new androidx.credentials.GetCredentialRequest.Builder()
                            .addCredentialOption(opt).build();
                    cm.getCredentialAsync(MainActivity.this, req, new android.os.CancellationSignal(),
                            java.util.concurrent.Executors.newSingleThreadExecutor(),
                            new androidx.credentials.CredentialManagerCallback<androidx.credentials.GetCredentialResponse, androidx.credentials.exceptions.GetCredentialException>() {
                                @Override
                                public void onResult(androidx.credentials.GetCredentialResponse r) {
                                    try {
                                        androidx.credentials.Credential c = r.getCredential();
                                        if (c instanceof androidx.credentials.CustomCredential && com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL.equals(c.getType())) {
                                            com.google.android.libraries.identity.googleid.GoogleIdTokenCredential g =
                                                    com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.createFrom(((androidx.credentials.CustomCredential) c).getData());
                                            js("onGoogle(" + org.json.JSONObject.quote(g.getIdToken()) + ",'')");
                                        } else js("onGoogle('','type')");
                                    } catch (Exception e) { js("onGoogle('','parse')"); }
                                }
                                @Override
                                public void onError(androidx.credentials.exceptions.GetCredentialException e) {
                                    js("onGoogle(''," + org.json.JSONObject.quote(e.getClass().getSimpleName()) + ")");
                                }
                            });
                } catch (Throwable t) { js("onGoogle('','init')"); }
            });
        }

        /** بحث صوتي: يفتح مستمع الكلام بالعربي، والنتيجة ترجع لـ onVoice(نص) */
        @JavascriptInterface
        public boolean voice() {
            Intent i = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "ar");
            i.putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "قل اسم القناة");
            if (i.resolveActivity(getPackageManager()) == null) return false;
            runOnUiThread(() -> { try { startActivityForResult(i, VOICE); } catch (Exception e) { web.evaluateJavascript("window.onVoice&&onVoice('')", null); } });
            return true;
        }

        /** الصفحة تبلّغ أبعاد الفيديو، فتطلع الشاشة المصغّرة بنفس مقاسه */
        @JavascriptInterface
        public void pipAspect(int w, int h) {
            if (w < 16 || h < 16) return;
            if (w == arW && h == arH) return;
            arW = w; arH = h;
            runOnUiThread(MainActivity.this::updatePipParams);
        }

        /** الصفحة تبلّغ إذا القناة شغّالة (حتى تتصغّر تلقائياً عند الخروج) */
        @JavascriptInterface
        public void playing(boolean on) {
            playing = on;
            runOnUiThread(MainActivity.this::updatePipParams);
        }

        /** شاشة عائمة فوق التطبيقات (Picture-in-Picture) */
        @JavascriptInterface
        public void pip() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 26) {
                    try {
                        android.app.PictureInPictureParams.Builder b = new android.app.PictureInPictureParams.Builder()
                                .setAspectRatio(new android.util.Rational(16, 9));
                        enterPictureInPictureMode(b.build());
                    } catch (Exception e) {
                        web.evaluateJavascript("window.setPip&&setPip(false)", null);
                    }
                } else {
                    web.evaluateJavascript("window.setPip&&setPip(false)", null);
                }
            });
        }

        /** ترويسات سيرفر: host + User-Agent + Referer (قيم فارغة = افتراضي) */
        @JavascriptInterface
        public void setHeaders(String host, String ua, String ref) {
            if (host == null || host.isEmpty() || host.length() > 200) return;
            if (ua != null && ua.length() > 300) ua = ua.substring(0, 300);
            if (ref != null && ref.length() > 300) ref = ref.substring(0, 300);
            if ((ua == null || ua.isEmpty()) && (ref == null || ref.isEmpty())) HDR.remove(host);
            else if (HDR.size() < 500) HDR.put(host, new String[]{ua, ref});
        }

        /** يرجّع آخر عطل محفوظ (سطرين: الرسالة ثم المكان) ويمسحه */
        @JavascriptInterface
        public String lastCrash() {
            File f = new File(getFilesDir(), "crash.txt");
            if (!f.exists()) return "";
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                byte[] b = new byte[(int) Math.min(f.length(), 400)];
                int n = in.read(b);
                f.delete();
                return n > 0 ? new String(b, 0, n, "UTF-8") : "";
            } catch (Exception e) { f.delete(); return ""; }
        }

        @JavascriptInterface
        public String version() {
            try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return ""; }
        }

        /** يفتح رابط خارجي (صفحة إرسال التقرير، واتساب…) بالمتصفح أو التطبيق المناسب */
        @JavascriptInterface
        public void open(String url) { runOnUiThread(() -> openExternal(url)); }

        @JavascriptInterface
        public int versionCode() {
            try {
                PackageInfo p = getPackageManager().getPackageInfo(getPackageName(), 0);
                return Build.VERSION.SDK_INT >= 28 ? (int) p.getLongVersionCode() : p.versionCode;
            } catch (Exception e) { return 0; }
        }

        /** ينزّل التحديث ويفتح شاشة التثبيت. التقدّم يوصل للصفحة عبر updProgress(0..100) */
        @JavascriptInterface
        public void update(String url) {
            new Thread(() -> {
                try {
                    // التحديث يُقبل فقط من صفحة إصدارات المطوّر على GitHub
                    Uri uu = Uri.parse(url);
                    if (!"https".equals(uu.getScheme()) || !"github.com".equals(uu.getHost())
                            || uu.getPath() == null || !uu.getPath().startsWith("/Alkaraonge/")) {
                        js("updState('error')");
                        return;
                    }
                    if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                        js("updState('perm')");
                        runOnUiThread(() -> startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + getPackageName()))));
                        return;
                    }
                    File dir = new File(getCacheDir(), "updates");
                    dir.mkdirs();
                    File apk = new File(dir, "tvlive-update.apk");
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setInstanceFollowRedirects(true);
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(30000);
                    int code = c.getResponseCode();
                    for (int hop = 0; code >= 300 && code < 400 && hop < 5; hop++) {
                        String loc = c.getHeaderField("Location");
                        c.disconnect();
                        URL nu = new URL(new URL(url), loc);
                        String nh = nu.getHost();
                        if (!"https".equals(nu.getProtocol()) || !(nh.equals("github.com") || nh.endsWith(".githubusercontent.com"))) {
                            js("updState('error')");
                            return;
                        }
                        c = (HttpURLConnection) nu.openConnection();
                        code = c.getResponseCode();
                    }
                    long total = c.getContentLength(), done = 0;
                    int last = -1;
                    try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(apk)) {
                        byte[] buf = new byte[32768];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            out.write(buf, 0, n);
                            done += n;
                            int p = total > 0 ? (int) (done * 100 / total) : -1;
                            if (p != last) { last = p; js("updProgress(" + p + ")"); }
                        }
                    }
                    // تأكيد إن الملف هو نفس التطبيق (نفس الحزمة) قبل التثبيت
                    PackageInfo pi = getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(), 0);
                    if (pi == null || !getPackageName().equals(pi.packageName)) {
                        apk.delete();
                        js("updState('error')");
                        return;
                    }
                    js("updState('install')");
                    Uri uri = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".files", apk);
                    Intent i = new Intent(Intent.ACTION_VIEW);
                    i.setDataAndType(uri, "application/vnd.android.package-archive");
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    runOnUiThread(() -> startActivity(i));
                } catch (Exception e) {
                    js("updState('error')");
                }
            }).start();
        }
    }

    /** يفتح فقط روابط آمنة (متصفح، واتساب، تيليغرام، بريد، متجر) — يمنع أي رابط نظام خطِر */
    private void openExternal(String url) {
        try {
            String sc = Uri.parse(url).getScheme();
            if (sc == null) return;
            sc = sc.toLowerCase();
            if (!(sc.equals("https") || sc.equals("http") || sc.equals("mailto") || sc.equals("tel")
                    || sc.equals("whatsapp") || sc.equals("tg") || sc.equals("market"))) return;
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) { }
    }


    /* ================= التحديث الفوري للواجهة (بدون تثبيت) =================
       الواجهة الجديدة تنزل موقّعة بمفتاح المطوّر (ECDSA P-256). أي ملف بدون توقيع صحيح يُرفض.
       إذا الواجهة الجديدة ما اشتغلت (ما وصل تأكيد webOk) يرجع التطبيق تلقائياً للنسخة المدمجة. */
    static final String WEB_PUB = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEBDIl99IZYfc30MyTPAa2VHOmUuQHBQ2Yr3anpLwy1lkmpjfgAeA7faSznLyvM7EDbHuU8zK9TJwtzhlQQr/nKQ==";
    private java.io.File webDir() { java.io.File d = new java.io.File(getFilesDir(), "web"); d.mkdirs(); return d; }
    private android.content.SharedPreferences wp() { return getSharedPreferences("webota", MODE_PRIVATE); }
    private boolean webServedOnce = false;

    private int myVersionCode() {
        try {
            PackageInfo p = getPackageManager().getPackageInfo(getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? (int) p.getLongVersionCode() : p.versionCode;
        } catch (Exception e) { return 0; }
    }

    /** يقرر أي واجهة تشتغل: المحدّثة (إذا موجودة وسليمة) أو المدمجة بالتطبيق */
    private synchronized WebResourceResponse webOverride() {
        try {
            android.content.SharedPreferences p = wp();
            int vc = myVersionCode();
            java.io.File f = new java.io.File(webDir(), "index.html");
            if (p.getInt("vc", -1) != vc) {           // التطبيق نفسه تحدّث: نرجع للواجهة المدمجة الأحدث
                f.delete();
                p.edit().clear().putInt("vc", vc).apply();
                return null;
            }
            if (!f.exists()) return null;
            if (!webServedOnce && p.getBoolean("pending", false)) {   // التشغيلة السابقة ما تأكدت = خلل
                f.delete();
                p.edit().putString("bad", p.getString("sha", "")).remove("sha").remove("v").putBoolean("pending", false).apply();
                return null;
            }
            String want = p.getString("sha", "");
            if (!want.equals(sha256(f))) { f.delete(); return null; }  // الملف تغيّر/تلف
            if (!webServedOnce) p.edit().putBoolean("pending", true).apply();
            webServedOnce = true;
            java.util.Map<String, String> h = new java.util.HashMap<>();
            h.put("Cache-Control", "no-cache");
            return new WebResourceResponse("text/html", "utf-8", 200, "OK", h, new java.io.FileInputStream(f));
        } catch (Exception e) { return null; }
    }

    static String sha256(java.io.File f) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        try (java.io.InputStream in = new java.io.FileInputStream(f)) {
            byte[] b = new byte[16384]; int n;
            while ((n = in.read(b)) > 0) md.update(b, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte x : md.digest()) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    static boolean verifySig(String msg, String sigB64) {
        try {
            java.security.PublicKey k = java.security.KeyFactory.getInstance("EC").generatePublic(
                    new java.security.spec.X509EncodedKeySpec(android.util.Base64.decode(WEB_PUB, android.util.Base64.NO_WRAP)));
            java.security.Signature s = java.security.Signature.getInstance("SHA256withECDSA");
            s.initVerify(k);
            s.update(msg.getBytes("UTF-8"));
            return s.verify(android.util.Base64.decode(sigB64, android.util.Base64.DEFAULT));
        } catch (Exception e) { return false; }
    }

    private String assetSha = null;
    private String currentWebSha() {
        try {
            java.io.File f = new java.io.File(webDir(), "index.html");
            String s = wp().getString("sha", "");
            if (f.exists() && !s.isEmpty() && webServedOnce) return s;
            if (assetSha == null) {
                java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
                try (java.io.InputStream in = getAssets().open("index.html")) {
                    byte[] b = new byte[16384]; int n;
                    while ((n = in.read(b)) > 0) md.update(b, 0, n);
                }
                StringBuilder sb = new StringBuilder();
                for (byte x : md.digest()) sb.append(String.format("%02x", x));
                assetSha = sb.toString();
            }
            return assetSha;
        } catch (Exception e) { return ""; }
    }

    private void webDownload(String json) {
        try {
            org.json.JSONObject m = new org.json.JSONObject(json);
            long v = m.getLong("v");
            String sha = m.getString("sha").toLowerCase();
            int min = m.optInt("min", 0);
            String sig = m.getString("sig");
            org.json.JSONArray urls = m.getJSONArray("urls");
            android.content.SharedPreferences p = wp();
            if (!verifySig(v + "|" + sha + "|" + min, sig)) { js("webState('badsig')"); return; }
            if (min > myVersionCode()) { js("webState('needapp')"); return; }
            if (sha.equals(currentWebSha()) || sha.equals(p.getString("bad", "")) || v <= p.getLong("v", 0)) { js("webState('same')"); return; }
            java.io.File tmp = new java.io.File(webDir(), "dl.tmp");
            for (int i = 0; i < urls.length(); i++) {
                String url = urls.getString(i);
                Uri uu = Uri.parse(url);
                String h = uu.getHost();
                if (!"https".equals(uu.getScheme()) || h == null || !(h.equals("cdn.jsdelivr.net") || h.equals("fastly.jsdelivr.net") || h.equals("raw.githubusercontent.com"))) continue;
                if (uu.getPath() == null || !uu.getPath().contains("Alkaraonge/app-build-tmp")) continue;
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setConnectTimeout(15000); c.setReadTimeout(30000);
                    if (c.getResponseCode() != 200) continue;
                    long total = 0;
                    try (java.io.InputStream in = c.getInputStream(); java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                        byte[] b = new byte[16384]; int n;
                        while ((n = in.read(b)) > 0) { out.write(b, 0, n); total += n; if (total > 12_000_000) throw new Exception("too big"); }
                    }
                    if (!sha.equals(sha256(tmp))) { tmp.delete(); continue; }
                    synchronized (this) {
                        java.io.File f = new java.io.File(webDir(), "index.html");
                        f.delete();
                        if (!tmp.renameTo(f)) continue;
                        p.edit().putString("sha", sha).putLong("v", v).putBoolean("pending", false).putInt("vc", myVersionCode()).apply();
                    }
                    js("webState('ready')");
                    return;
                } catch (Exception ignore) { tmp.delete(); }
            }
            js("webState('error')");
        } catch (Exception e) { js("webState('error')"); }
    }

    private void js(String code) {
        runOnUiThread(() -> { if (web != null) web.evaluateJavascript("window." + code.substring(0, code.indexOf('(')) + "&&" + code, null); });
    }

    @Override
    public void onBackPressed() {
        if (fullView != null) { new Chrome().onHideCustomView(); return; }
        // الرجوع داخل التطبيق: يرجع للصفحة السابقة. بالصفحة الرئيسية: ضغطتين للخروج.
        web.evaluateJavascript("(window.goBack&&goBack())?'1':'0'", r -> {
            if (r != null && r.contains("1")) return;
            long now = android.os.SystemClock.elapsedRealtime();
            if (now - lastBack < 2000) { finish(); return; }
            lastBack = now;
            android.widget.Toast.makeText(MainActivity.this, "اضغط رجوع مرة ثانية للخروج", android.widget.Toast.LENGTH_SHORT).show();
        });
    }

    private long lastBack = 0;
    private volatile boolean playing = false;

    /** شاشة مصغّرة تلقائياً عند الخروج من التطبيق والقناة شغّالة */
    /** أبعاد الفيديو الحقيقية، حتى تطلع الشاشة المصغّرة بنفس مقاسه بدون حواف سوداء */
    private volatile int arW = 16, arH = 9;

    private android.util.Rational pipRatio() {
        float r = (arH > 0 ? (float) arW / arH : 16f / 9f);
        if (r < 0.42f) r = 0.42f;        // حدود أندرويد: 0.418 إلى 2.39
        if (r > 2.38f) r = 2.38f;
        return new android.util.Rational(Math.round(r * 1000), 1000);
    }

    private void updatePipParams() {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            android.app.PictureInPictureParams.Builder b = new android.app.PictureInPictureParams.Builder()
                    .setAspectRatio(pipRatio());
            if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(playing).setSeamlessResizeEnabled(true);
            setPictureInPictureParams(b.build());
        } catch (Exception ignore) {}
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (playing && Build.VERSION.SDK_INT >= 26 && Build.VERSION.SDK_INT < 31) {
            try {
                web.evaluateJavascript("window.setPip&&setPip(true)", null);
                enterPictureInPictureMode(new android.app.PictureInPictureParams.Builder()
                        .setAspectRatio(pipRatio()).build());
            } catch (Exception e) {
                web.evaluateJavascript("window.setPip&&setPip(false)", null);
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    protected void onDestroy() {
        if (web != null) { web.destroy(); web = null; }
        super.onDestroy();
    }
}
