package com.ahmed.aradio;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.res.Configuration;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.core.content.FileProvider;
import androidx.webkit.WebViewAssetLoader;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;

/**
 * A-Radio — مضيف WebView لواجهة assets/index.html
 * يعمل على الهاتف واللوحي وشاشة السيارة والتلفاز (Leanback + D-pad).
 * يحتوي نظامَي تحديث: تحديث التطبيق (APK) وتحديث الواجهة الفوري الموقّع.
 */
public class MainActivity extends Activity {

    /* بصمة شهادة المطوّر مقسّمة — تُقارن وقت التشغيل لكشف أي نسخة معدّلة */
    private static final String K1 = "73468C1047F0C6A2";
    private static final String K2 = "80F0FCF2CBE54C69";
    private static final String K3 = "D33BB6C7FAC789BC";
    private static final String K4 = "044B21C9BFA4F68F";
    /** اسم المطوّر مخزّن مشفّرًا (XOR 0x5A) — يُفكّ وقت التشغيل */
    private static final String OWNER_X =
            "GzI3Pz56Gzg+LzYxOygzNw==";   // "Ahmed Abdulkarim" ^ 0x5A

    /** المفتاح العام لتوقيع تحديثات الواجهة (نفس مفتاح المطوّر) */
    static final String WEB_PUB = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEBDIl99IZYfc30MyTPAa2VHOmUuQHBQ2Yr3anpLwy1lkmpjfgAeA7faSznLyvM7EDbHuU8zK9TJwtzhlQQr/nKQ==";
    private static final String HOST = "appassets.androidplatform.net";
    private static final String HOME = "https://" + HOST + "/assets/index.html";

    private WebView web;
    private WebViewAssetLoader assets;
    private MediaSession session;
    private ValueCallback<Uri[]> filePick;
    private volatile boolean webServedOnce = false;
    private String assetSha = null;
    private static final int REQ_FILE = 4201;
    private static final int REQ_VOICE = 4202;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED);

        assets = new WebViewAssetLoader.Builder()
                .setDomain(HOST)
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        if (Build.VERSION.SDK_INT >= 21) s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        web.setBackgroundColor(0xFF02101D);
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);
        web.addJavascriptInterface(new Bridge(), "ARadio");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (HOST.equals(u.getHost())) {
                    String p = u.getPath() == null ? "" : u.getPath();
                    if (p.startsWith("/rec/")) return recResponse(p, req);
                    if (p.equals("/assets/index.html") || p.equals("/assets/") || p.equals("/")) {
                        WebResourceResponse w = webOverride();
                        if (w != null) return w;
                    }
                    return assets.shouldInterceptRequest(u);
                }
                return null;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (HOST.equals(u.getHost())) return false;
                openExternal(u.toString());
                return true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onConsoleMessage(ConsoleMessage m) { return true; }
            @Override public void onPermissionRequest(PermissionRequest r) { r.deny(); }
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (filePick != null) filePick.onReceiveValue(null);
                filePick = cb;
                try {
                    Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("*/*");
                    startActivityForResult(Intent.createChooser(i, "اختر ملف قائمة"), REQ_FILE);
                    return true;
                } catch (Exception e) { filePick = null; return false; }
            }
        });

        setupSession();
        web.loadUrl(HOME);
    }

    /* ================= أزرار الوسائط ================= */
    private void setupSession() {
        try {
            session = new MediaSession(this, "A-Radio");
            session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                    | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
            session.setCallback(new MediaSession.Callback() {
                @Override public void onPlay()  { click("pPlay"); }
                @Override public void onPause() { click("pPlay"); }
                @Override public void onStop()  { js("document.getElementById('au').pause()"); }
                @Override public void onSkipToNext()     { click("pNext"); }
                @Override public void onSkipToPrevious() { click("pPrev"); }
            });
            session.setActive(true);
        } catch (Exception ignored) { }
    }

    private void click(final String id) { js("document.getElementById('" + id + "').click()"); }

    /* تركيز الصوت: يوقف البث عند مكالمة أو تشغيل تطبيق صوتي آخر */
    private Object focusReq;
    private final android.media.AudioManager.OnAudioFocusChangeListener focusListener =
            new android.media.AudioManager.OnAudioFocusChangeListener() {
        public void onAudioFocusChange(int f) {
            if (f == android.media.AudioManager.AUDIOFOCUS_LOSS
                    || f == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                js("(function(){var a=document.getElementById('au');if(a&&!a.paused)a.pause()})()");
            } else if (f == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                js("(function(){var a=document.getElementById('au');if(a)a.volume=Math.min(a.volume,.25)})()");
            }
        }
    };

    private void audioFocus(boolean want) {
        try {
            android.media.AudioManager am =
                    (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            if (am == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                if (want) {
                    android.media.AudioFocusRequest r = new android.media.AudioFocusRequest.Builder(
                            android.media.AudioManager.AUDIOFOCUS_GAIN)
                            .setAudioAttributes(new android.media.AudioAttributes.Builder()
                                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
                            .setOnAudioFocusChangeListener(focusListener).build();
                    focusReq = r;
                    am.requestAudioFocus(r);
                } else if (focusReq != null) {
                    am.abandonAudioFocusRequest((android.media.AudioFocusRequest) focusReq);
                    focusReq = null;
                }
            } else {
                if (want) am.requestAudioFocus(focusListener,
                        android.media.AudioManager.STREAM_MUSIC,
                        android.media.AudioManager.AUDIOFOCUS_GAIN);
                else am.abandonAudioFocus(focusListener);
            }
        } catch (Exception ignored) { }
    }

    private void js(final String code) {
        runOnUiThread(new Runnable() {
            public void run() { try { web.evaluateJavascript(code, null); } catch (Exception ignored) { } }
        });
    }

    /** ينادي دالة في الصفحة فقط إذا كانت موجودة: jsFn("updState('ready')") */
    private void jsFn(final String call) {
        int i = call.indexOf('(');
        final String name = i > 0 ? call.substring(0, i) : call;
        js("window." + name + "&&" + call);
    }

    private void sessionState(boolean playing, String title, String sub) {
        if (session == null) return;
        try {
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, sub == null || sub.isEmpty() ? "A-Radio" : sub)
                    .build());
            long a = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                    | PlaybackState.ACTION_STOP | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS;
            session.setPlaybackState(new PlaybackState.Builder().setActions(a)
                    .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, 0, 1f).build());
        } catch (Exception ignored) { }
    }

    /* ================= الجسر مع الواجهة ================= */
    private class Bridge {

        @JavascriptInterface
        public void setPlaying(final boolean playing, final String title, final String sub) {
            runOnUiThread(new Runnable() {
                public void run() {
                    sessionState(playing, title, sub);
                    audioFocus(playing);
                    Intent i = new Intent(MainActivity.this, PlayerService.class);
                    i.putExtra("title", title);
                    i.putExtra("sub", sub);
                    if (playing) {
                        i.setAction(PlayerService.ACTION_START);
                        try {
                            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
                        } catch (Exception ignored) { }
                        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    } else {
                        i.setAction(PlayerService.ACTION_STOP);
                        try { startService(i); } catch (Exception ignored) { }
                        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    }
                }
            });
        }

        @JavascriptInterface
        public String saveFile(String name, String content) {
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
                    cv.put(MediaStore.Downloads.MIME_TYPE, "application/json");
                    Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    if (u == null) return "تعذّر الحفظ";
                    OutputStream os = getContentResolver().openOutputStream(u);
                    os.write(content.getBytes("UTF-8"));
                    os.close();
                } else {
                    File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                    if (!dir.exists()) dir.mkdirs();
                    FileOutputStream fo = new FileOutputStream(new File(dir, name));
                    fo.write(content.getBytes("UTF-8"));
                    fo.close();
                }
                return "تم الحفظ في مجلد التنزيلات: " + name;
            } catch (Exception e) { return "تعذّر الحفظ: " + e.getMessage(); }
        }

        @JavascriptInterface
        public void toast(final String msg) {
            runOnUiThread(new Runnable() {
                public void run() { Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show(); }
            });
        }

        /** نوع الجهاز بمقياس أندرويد: uiMode ثم smallestScreenWidthDp */
        @JavascriptInterface
        public String deviceHint() {
            try {
                Configuration c = getResources().getConfiguration();
                int type = c.uiMode & Configuration.UI_MODE_TYPE_MASK;
                if (type == Configuration.UI_MODE_TYPE_TELEVISION) return "tv";
                if (type == Configuration.UI_MODE_TYPE_CAR) return "car";
                // لا نخمّن «سيارة» من المقاس: الهاتف الأفقي يشبهها. تُضبط يدويًا أو من uiMode
                if (c.smallestScreenWidthDp >= 600) return "tablet";
                return "phone";
            } catch (Exception e) { return ""; }
        }

        /* ---------- التسجيل ---------- */
        @JavascriptInterface
        public String startRecord(final String url, final String title) {
            if (recThread != null) return "يوجد تسجيل جارٍ";
            if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) return "رابط غير صالح";
            recStop = false;
            recName = title == null ? "محطة" : title;
            recThread = new Thread(new Runnable() { public void run() { recordStream(url, recName); } });
            recThread.start();
            try {
                Intent i = new Intent(MainActivity.this, PlayerService.class);
                i.setAction(PlayerService.ACTION_START);
                i.putExtra("title", "جارٍ التسجيل: " + recName);
                i.putExtra("sub", "A-Radio");
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
            } catch (Exception ignored) { }
            return "بدأ التسجيل";
        }

        @JavascriptInterface
        public void stopRecord() { recStop = true; }

        @JavascriptInterface
        public String recInfo() {
            try {
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("rec", recThread != null);
                o.put("name", recName);
                o.put("bytes", recBytes);
                return o.toString();
            } catch (Exception e) { return "{}"; }
        }

        @JavascriptInterface
        public String listRecordings() {
            org.json.JSONArray a = new org.json.JSONArray();
            try {
                File[] fs = recDir().listFiles();
                if (fs != null) {
                    java.util.Arrays.sort(fs, new java.util.Comparator<File>() {
                        public int compare(File x, File y) { return Long.compare(y.lastModified(), x.lastModified()); }
                    });
                    for (File f : fs) {
                        if (f.isDirectory() || f.length() < 8000) continue;
                        org.json.JSONObject o = new org.json.JSONObject();
                        String n = f.getName();
                        int u = n.lastIndexOf('_');
                        String disp = u > 0 ? n.substring(0, u).replace('_', ' ') : n;
                        o.put("file", n);
                        o.put("name", disp);
                        o.put("size", f.length());
                        o.put("time", f.lastModified());
                        a.put(o);
                    }
                }
            } catch (Exception ignored) { }
            return a.toString();
        }

        @JavascriptInterface
        public boolean deleteRecording(String name) {
            try {
                if (name == null || name.contains("/") || name.contains("..")) return false;
                File f = new File(recDir(), name);
                return f.exists() && f.delete();
            } catch (Exception e) { return false; }
        }

        /* ---------- المطوّر والفحص والأذونات ---------- */
        @JavascriptInterface
        public String appInfo() {
            org.json.JSONObject o = new org.json.JSONObject();
            try {
                PackageInfo p = getPackageManager().getPackageInfo(getPackageName(), 0);
                o.put("owner", owner());
                o.put("version", p.versionName);
                o.put("code", myVersionCode());
                o.put("pkg", getPackageName());
                o.put("official", isOfficial());
                o.put("sig", signerSha());
                o.put("android", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
                o.put("device", Build.MANUFACTURER + " " + Build.MODEL);
                o.put("dev", new Bridge().deviceHint());
                o.put("notif", notifOk());
                o.put("install", installOk());
                o.put("space", getFilesDir().getUsableSpace() / 1048576);
                File[] fs = recDir().listFiles();
                o.put("recs", fs == null ? 0 : fs.length);
            } catch (Exception ignored) { }
            return o.toString();
        }

        @JavascriptInterface
        public boolean notifOk() {
            if (Build.VERSION.SDK_INT < 33) return true;
            return checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        }

        @JavascriptInterface
        public boolean installOk() {
            if (Build.VERSION.SDK_INT < 26) return true;
            try { return getPackageManager().canRequestPackageInstalls(); } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public void askNotif() {
            if (Build.VERSION.SDK_INT < 33) return;
            try { requestPermissions(new String[]{ "android.permission.POST_NOTIFICATIONS" }, 7701); } catch (Exception ignored) { }
        }

        @JavascriptInterface
        public void askInstall() {
            if (Build.VERSION.SDK_INT < 26) return;
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) { }
        }

        @JavascriptInterface
        public void askBattery() {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) { }
        }

        @JavascriptInterface
        public boolean copy(String text) {
            try {
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(android.content.ClipData.newPlainText("A-Radio", text));
                return true;
            } catch (Exception e) { return false; }
        }

        /** بحث صوتي: يفتح مُحرّك التعرّف على الكلام في النظام ويعيد النص للصفحة */
        @JavascriptInterface
        public boolean voice(final String lang) {
            try {
                final Intent i = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE,
                        (lang == null || lang.isEmpty()) ? "ar" : lang);
                i.putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "قل اسم المحطة");
                if (i.resolveActivity(getPackageManager()) == null) return false;
                runOnUiThread(new Runnable() {
                    public void run() { try { startActivityForResult(i, REQ_VOICE); } catch (Exception ignored) { } }
                });
                return true;
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public String version() {
            try {
                return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            } catch (Exception e) { return ""; }
        }

        @JavascriptInterface
        public int versionCode() { return myVersionCode(); }

        /** ينزّل تحديث التطبيق ويفتح شاشة التثبيت — التقدّم يصل للصفحة عبر updProgress */
        @JavascriptInterface
        public void update(final String url) {
            new Thread(new Runnable() { public void run() { downloadApk(url); } }).start();
        }

        /* ---------- تحديث الواجهة الفوري ---------- */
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

        @JavascriptInterface
        public void webUpdate(final String json) {
            new Thread(new Runnable() { public void run() { webDownload(json); } }).start();
        }

        /** الواجهة اشتغلت بنجاح — نثبّتها */
        @JavascriptInterface
        public void webOk() { wp().edit().putBoolean("pending", false).apply(); }

        @JavascriptInterface
        public void webApply() {
            runOnUiThread(new Runnable() {
                public void run() { webServedOnce = false; web.loadUrl(HOME); }
            });
        }

        @JavascriptInterface
        public void webReset() {
            new File(webDir(), "index.html").delete();
            wp().edit().remove("sha").remove("v").putBoolean("pending", false).apply();
            runOnUiThread(new Runnable() {
                public void run() { webServedOnce = false; web.loadUrl(HOME); }
            });
        }

        @JavascriptInterface
        public void open(final String url) {
            runOnUiThread(new Runnable() { public void run() { openExternal(url); } });
        }
    }

    /* ================= الأصالة واسم المطوّر ================= */
    static String owner() {
        try {
            byte[] b = android.util.Base64.decode(OWNER_X, android.util.Base64.DEFAULT);
            byte[] o = new byte[b.length];
            for (int i = 0; i < b.length; i++) o[i] = (byte) (b[i] ^ 0x5A);
            return new String(o, "UTF-8");
        } catch (Exception e) { return "Ahmed Abdulkarim"; }
    }

    private String signerSha() {
        try {
            PackageInfo p;
            byte[] cert;
            if (Build.VERSION.SDK_INT >= 28) {
                p = getPackageManager().getPackageInfo(getPackageName(),
                        android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES);
                cert = p.signingInfo.getApkContentsSigners()[0].toByteArray();
            } else {
                p = getPackageManager().getPackageInfo(getPackageName(),
                        android.content.pm.PackageManager.GET_SIGNATURES);
                cert = p.signatures[0].toByteArray();
            }
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            StringBuilder sb = new StringBuilder();
            for (byte x : md.digest(cert)) sb.append(String.format("%02X", x));
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    private boolean isOfficial() { return (K1 + K2 + K3 + K4).equals(signerSha()); }

    /* ================= التسجيل للاستماع بدون إنترنت ================= */
    private volatile Thread recThread;
    private volatile boolean recStop = false;
    private volatile String recName = "", recFileName = "";
    private volatile long recBytes = 0;

    private File recDir() { File d = new File(getFilesDir(), "rec"); d.mkdirs(); return d; }

    private static String safeName(String s) {
        if (s == null) s = "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length() && b.length() < 40; i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c) || c == ' ' || c == '-' || c == '_') b.append(c == ' ' ? '_' : c);
        }
        String r = b.toString().trim();
        return r.isEmpty() ? "radio" : r;
    }

    private static String mimeOf(String f) {
        String l = f.toLowerCase();
        if (l.endsWith(".aac")) return "audio/aac";
        if (l.endsWith(".ogg") || l.endsWith(".opus")) return "audio/ogg";
        if (l.endsWith(".m4a")) return "audio/mp4";
        if (l.endsWith(".wav")) return "audio/wav";
        return "audio/mpeg";
    }

    /** يخدم ملفات التسجيل للصفحة مع دعم Range حتى يعمل التقديم والترجيع */
    private WebResourceResponse recResponse(String path, WebResourceRequest req) {
        try {
            String n = Uri.decode(path.substring("/rec/".length()));
            if (n.contains("/") || n.contains("..")) return null;
            File f = new File(recDir(), n);
            if (!f.exists() || !f.getCanonicalPath().startsWith(recDir().getCanonicalPath())) return null;
            long len = f.length(), start = 0, end = len - 1;
            String range = null;
            if (req != null && req.getRequestHeaders() != null) {
                range = req.getRequestHeaders().get("Range");
                if (range == null) range = req.getRequestHeaders().get("range");
            }
            boolean partial = false;
            if (range != null && range.startsWith("bytes=")) {
                String[] parts = range.substring(6).split("-", 2);
                try {
                    if (!parts[0].isEmpty()) start = Long.parseLong(parts[0].trim());
                    if (parts.length > 1 && !parts[1].trim().isEmpty()) end = Long.parseLong(parts[1].trim());
                } catch (Exception ignored) { }
                if (start < 0 || start >= len) { start = 0; }
                if (end >= len) end = len - 1;
                partial = true;
            }
            final long remain = end - start + 1;
            FileInputStream fis = new FileInputStream(f);
            fis.skip(start);
            InputStream limited = new InputStream() {
                long left = remain;
                public int read() throws java.io.IOException {
                    if (left <= 0) return -1;
                    int b = fis.read(); if (b >= 0) left--; return b;
                }
                public int read(byte[] b, int off, int l) throws java.io.IOException {
                    if (left <= 0) return -1;
                    int n2 = fis.read(b, off, (int) Math.min(l, left));
                    if (n2 > 0) left -= n2;
                    return n2;
                }
                public void close() throws java.io.IOException { fis.close(); }
            };
            Map<String, String> h = new HashMap<String, String>();
            h.put("Accept-Ranges", "bytes");
            h.put("Content-Length", String.valueOf(remain));
            h.put("Cache-Control", "no-store");
            if (partial) h.put("Content-Range", "bytes " + start + "-" + end + "/" + len);
            return new WebResourceResponse(mimeOf(n), null, partial ? 206 : 200,
                    partial ? "Partial Content" : "OK", h, limited);
        } catch (Exception e) { return null; }
    }

    private void recordStream(String url, String title) {
        FileOutputStream out = null;
        File f = null;
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setInstanceFollowRedirects(true);
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "A-Radio/1.0");
            if (c.getResponseCode() >= 400) { jsFn("recState('error')"); return; }
            String ct = String.valueOf(c.getContentType()).toLowerCase();
            String ext = ct.contains("aac") ? ".aac" : ct.contains("ogg") || ct.contains("opus") ? ".ogg"
                    : ct.contains("mp4") ? ".m4a" : ".mp3";
            recFileName = safeName(title) + "_" + System.currentTimeMillis() + ext;
            f = new File(recDir(), recFileName);
            out = new FileOutputStream(f);
            InputStream in = c.getInputStream();
            byte[] buf = new byte[32768];
            int n;
            long tick = 0;
            recBytes = 0;
            jsFn("recState('rec')");
            while (!recStop && (n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                recBytes += n;
                if (recBytes - tick > 400000) { tick = recBytes; jsFn("recTick(" + recBytes + ")"); }
                if (recBytes > 400L * 1024 * 1024) break;     // سقف 400 ميغابايت
            }
            out.close(); out = null;
            in.close();
            jsFn("recState('done')");
        } catch (Exception e) {
            jsFn("recState('error')");
        } finally {
            try { if (out != null) out.close(); } catch (Exception ignored) { }
            if (f != null && f.exists() && f.length() < 8000) f.delete();   // تسجيل فارغ
            recThread = null;
            recStop = false;
            recBytes = 0;
        }
    }

    private class RecBridge { }   // (مكان محجوز)

    /* ================= تحديث التطبيق (APK) ================= */
    private void downloadApk(String url) {
        try {
            Uri uu = Uri.parse(url);
            if (!"https".equals(uu.getScheme()) || !"github.com".equals(uu.getHost())
                    || uu.getPath() == null || !uu.getPath().startsWith("/Alkaraonge/")) {
                jsFn("updState('error')"); return;
            }
            if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                jsFn("updState('perm')");
                final Intent st = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName()));
                runOnUiThread(new Runnable() { public void run() { try { startActivity(st); } catch (Exception ignored) { } } });
                return;
            }
            File dir = new File(getCacheDir(), "updates");
            dir.mkdirs();
            File apk = new File(dir, "aradio-update.apk");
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
                if (!"https".equals(nu.getProtocol())
                        || !(nh.equals("github.com") || nh.endsWith(".githubusercontent.com"))) {
                    jsFn("updState('error')"); return;
                }
                c = (HttpURLConnection) nu.openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(30000);
                code = c.getResponseCode();
            }
            long total = c.getContentLength(), done = 0;
            int last = -1;
            InputStream in = c.getInputStream();
            FileOutputStream out = new FileOutputStream(apk);
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                done += n;
                int p = total > 0 ? (int) (done * 100 / total) : -1;
                if (p != last) { last = p; jsFn("updProgress(" + p + ")"); }
            }
            out.close(); in.close();

            PackageInfo pi = getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(), 0);
            if (pi == null || !getPackageName().equals(pi.packageName)) {
                apk.delete(); jsFn("updState('error')"); return;
            }
            jsFn("updState('install')");
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", apk);
            final Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            runOnUiThread(new Runnable() { public void run() { try { startActivity(i); } catch (Exception e) { jsFn("updState('error')"); } } });
        } catch (Exception e) {
            jsFn("updState('error')");
        }
    }

    /* ================= تحديث الواجهة الفوري ================= */
    private File webDir() { File d = new File(getFilesDir(), "web"); d.mkdirs(); return d; }
    private SharedPreferences wp() { return getSharedPreferences("webota", MODE_PRIVATE); }

    private int myVersionCode() {
        try {
            PackageInfo p = getPackageManager().getPackageInfo(getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? (int) p.getLongVersionCode() : p.versionCode;
        } catch (Exception e) { return 0; }
    }

    /** يقرر أي واجهة تُعرض: المحدّثة (إن كانت سليمة) أو المدمجة */
    private synchronized WebResourceResponse webOverride() {
        try {
            SharedPreferences p = wp();
            int vc = myVersionCode();
            File f = new File(webDir(), "index.html");
            if (p.getInt("vc", -1) != vc) {      // التطبيق تحدّث: نرجع للواجهة المدمجة الأحدث
                f.delete();
                p.edit().clear().putInt("vc", vc).apply();
                return null;
            }
            if (!f.exists()) return null;
            if (!webServedOnce && p.getBoolean("pending", false)) {   // تشغيلة سابقة ما تأكدت = خلل
                f.delete();
                p.edit().putString("bad", p.getString("sha", "")).remove("sha").remove("v")
                        .putBoolean("pending", false).apply();
                return null;
            }
            String want = p.getString("sha", "");
            if (!want.equals(sha256(f))) { f.delete(); return null; }
            if (!webServedOnce) p.edit().putBoolean("pending", true).apply();
            webServedOnce = true;
            Map<String, String> h = new HashMap<String, String>();
            h.put("Cache-Control", "no-cache");
            return new WebResourceResponse("text/html", "utf-8", 200, "OK", h, new FileInputStream(f));
        } catch (Exception e) { return null; }
    }

    static String sha256(File f) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        InputStream in = new FileInputStream(f);
        byte[] b = new byte[16384]; int n;
        while ((n = in.read(b)) > 0) md.update(b, 0, n);
        in.close();
        StringBuilder sb = new StringBuilder();
        for (byte x : md.digest()) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    static boolean verifySig(String msg, String sigB64) {
        try {
            java.security.PublicKey k = java.security.KeyFactory.getInstance("EC").generatePublic(
                    new java.security.spec.X509EncodedKeySpec(
                            android.util.Base64.decode(WEB_PUB, android.util.Base64.NO_WRAP)));
            java.security.Signature s = java.security.Signature.getInstance("SHA256withECDSA");
            s.initVerify(k);
            s.update(msg.getBytes("UTF-8"));
            return s.verify(android.util.Base64.decode(sigB64, android.util.Base64.DEFAULT));
        } catch (Exception e) { return false; }
    }

    private String currentWebSha() {
        try {
            File f = new File(webDir(), "index.html");
            String s = wp().getString("sha", "");
            if (f.exists() && !s.isEmpty() && webServedOnce) return s;
            if (assetSha == null) {
                java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
                InputStream in = getAssets().open("index.html");
                byte[] b = new byte[16384]; int n;
                while ((n = in.read(b)) > 0) md.update(b, 0, n);
                in.close();
                StringBuilder sb = new StringBuilder();
                for (byte x : md.digest()) sb.append(String.format("%02x", x));
                assetSha = sb.toString();
            }
            return assetSha;
        } catch (Exception e) { return ""; }
    }

    private void webDownload(String json) {
        File tmp = new File(webDir(), "dl.tmp");
        try {
            org.json.JSONObject m = new org.json.JSONObject(json);
            long v = m.getLong("v");
            String sha = m.getString("sha").toLowerCase();
            int min = m.optInt("min", 0);
            String sig = m.getString("sig");
            org.json.JSONArray urls = m.getJSONArray("urls");
            SharedPreferences p = wp();
            if (!verifySig(v + "|" + sha + "|" + min, sig)) { jsFn("webState('badsig')"); return; }
            if (min > myVersionCode()) { jsFn("webState('needapp')"); return; }
            if (sha.equals(currentWebSha()) || sha.equals(p.getString("bad", "")) || v <= p.getLong("v", 0)) {
                jsFn("webState('same')"); return;
            }
            for (int i = 0; i < urls.length(); i++) {
                String url = urls.getString(i);
                Uri uu = Uri.parse(url);
                String h = uu.getHost();
                if (!"https".equals(uu.getScheme()) || h == null
                        || !(h.equals("cdn.jsdelivr.net") || h.equals("fastly.jsdelivr.net")
                             || h.equals("raw.githubusercontent.com"))) continue;
                if (uu.getPath() == null || !uu.getPath().contains("Alkaraonge/app-build-tmp")) continue;
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setConnectTimeout(15000); c.setReadTimeout(30000);
                    if (c.getResponseCode() != 200) continue;
                    long total = 0;
                    InputStream in = c.getInputStream();
                    FileOutputStream out = new FileOutputStream(tmp);
                    byte[] b = new byte[16384]; int n;
                    while ((n = in.read(b)) > 0) {
                        out.write(b, 0, n); total += n;
                        if (total > 12000000L) throw new Exception("too big");
                    }
                    out.close(); in.close();
                    if (!sha.equals(sha256(tmp))) { tmp.delete(); continue; }
                    synchronized (this) {
                        File f = new File(webDir(), "index.html");
                        f.delete();
                        if (!tmp.renameTo(f)) continue;
                        p.edit().putString("sha", sha).putLong("v", v)
                                .putBoolean("pending", false).putInt("vc", myVersionCode()).apply();
                    }
                    jsFn("webState('ready')");
                    return;
                } catch (Exception ignore) { tmp.delete(); }
            }
            jsFn("webState('error')");
        } catch (Exception e) {
            tmp.delete();
            jsFn("webState('error')");
        }
    }

    /* ================= روابط خارجية ================= */
    private void openExternal(String url) {
        try {
            String sc = Uri.parse(url).getScheme();
            if (sc == null) return;
            sc = sc.toLowerCase();
            if (!(sc.equals("https") || sc.equals("http") || sc.equals("mailto")
                    || sc.equals("tel") || sc.equals("whatsapp") || sc.equals("tg") || sc.equals("market"))) return;
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception ignored) { }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_VOICE) {
            String said = "";
            try {
                if (res == RESULT_OK && data != null) {
                    java.util.ArrayList<String> r = data.getStringArrayListExtra(
                            android.speech.RecognizerIntent.EXTRA_RESULTS);
                    if (r != null && r.size() > 0) said = r.get(0);
                }
            } catch (Exception ignored) { }
            jsFn("onVoice(" + org.json.JSONObject.quote(said) + ")");
            return;
        }
        if (req == REQ_FILE) {
            if (filePick != null) {
                Uri[] out = null;
                if (res == RESULT_OK && data != null && data.getData() != null) out = new Uri[]{ data.getData() };
                filePick.onReceiveValue(out);
                filePick = null;
            }
            return;
        }
        super.onActivityResult(req, res, data);
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_BACK) {
            js("(function(){var s=document.getElementById('sheet');"
                    + "if(s&&s.dataset.open==='1'){s.dataset.open='0';return 1}return 0})()");
            moveTaskToBack(true);   // نترك الصوت شغّالاً بدل الإغلاق
            return true;
        }
        if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || code == KeyEvent.KEYCODE_MEDIA_PLAY
                || code == KeyEvent.KEYCODE_MEDIA_PAUSE || code == KeyEvent.KEYCODE_HEADSETHOOK) {
            click("pPlay"); return true;
        }
        if (code == KeyEvent.KEYCODE_MEDIA_NEXT) { click("pNext"); return true; }
        if (code == KeyEvent.KEYCODE_MEDIA_PREVIOUS) { click("pPrev"); return true; }
        return super.onKeyDown(code, e);
    }

    @Override
    protected void onDestroy() {
        try { if (session != null) { session.setActive(false); session.release(); } } catch (Exception ignored) { }
        try {
            Intent i = new Intent(this, PlayerService.class);
            i.setAction(PlayerService.ACTION_STOP);
            startService(i);
        } catch (Exception ignored) { }
        try { web.destroy(); } catch (Exception ignored) { }
        super.onDestroy();
    }
}
