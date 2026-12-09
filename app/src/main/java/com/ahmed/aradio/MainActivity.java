package com.ahmed.aradio;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.content.ContentValues;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * A-Radio — مضيف WebView لواجهة assets/index.html
 * يعمل على الهاتف واللوحي وشاشة السيارة والتلفاز (Leanback + D-pad).
 */
public class MainActivity extends Activity {

    private WebView web;
    private MediaSession session;
    private ValueCallback<Uri[]> filePick;
    private static final int REQ_FILE = 4201;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED);

        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        if (Build.VERSION.SDK_INT >= 21) {
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }
        web.setBackgroundColor(0xFF02101D);
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);

        web.addJavascriptInterface(new Bridge(), "ARadio");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                if (url.startsWith("file:") || url.startsWith("about:")) return false;
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                    return true;
                } catch (Exception e) {
                    return false;
                }
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                return true;
            }

            @Override
            public void onPermissionRequest(PermissionRequest r) {
                r.deny();
            }

            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb,
                                             FileChooserParams params) {
                if (filePick != null) filePick.onReceiveValue(null);
                filePick = cb;
                try {
                    Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("*/*");
                    startActivityForResult(Intent.createChooser(i, "اختر ملف قائمة"), REQ_FILE);
                    return true;
                } catch (Exception e) {
                    filePick = null;
                    return false;
                }
            }
        });

        setupSession();
        web.loadUrl("file:///android_asset/index.html");
    }

    /* ---------- أزرار الوسائط: الريموت، سماعة الرأس، مقود السيارة ---------- */
    private void setupSession() {
        try {
            session = new MediaSession(this, "A-Radio");
            session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                    | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
            session.setCallback(new MediaSession.Callback() {
                @Override public void onPlay()  { js("document.getElementById('pPlay').click()"); }
                @Override public void onPause() { js("document.getElementById('pPlay').click()"); }
                @Override public void onStop()  { js("document.getElementById('au').pause()"); }
                @Override public void onSkipToNext()     { js("document.getElementById('pNext').click()"); }
                @Override public void onSkipToPrevious() { js("document.getElementById('pPrev').click()"); }
            });
            session.setActive(true);
        } catch (Exception ignored) { }
    }

    private void js(final String code) {
        runOnUiThread(new Runnable() {
            public void run() {
                try { web.evaluateJavascript(code, null); } catch (Exception ignored) { }
            }
        });
    }

    private void sessionState(boolean playing, String title, String sub) {
        if (session == null) return;
        try {
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, sub == null ? "A-Radio" : sub)
                    .build());
            long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                    | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP
                    | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS;
            session.setPlaybackState(new PlaybackState.Builder()
                    .setActions(actions)
                    .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, 0, 1f)
                    .build());
        } catch (Exception ignored) { }
    }

    /* ---------- الجسر مع الواجهة ---------- */
    private class Bridge {

        @JavascriptInterface
        public void setPlaying(final boolean playing, final String title, final String sub) {
            runOnUiThread(new Runnable() {
                public void run() {
                    sessionState(playing, title, sub);
                    Intent i = new Intent(MainActivity.this, PlayerService.class);
                    i.putExtra("title", title);
                    i.putExtra("sub", sub);
                    if (playing) {
                        i.setAction(PlayerService.ACTION_START);
                        try {
                            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
                            else startService(i);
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

        /** يحفظ ملفًا نصيًا في مجلد التنزيلات ويعيد رسالة للواجهة */
        @JavascriptInterface
        public String saveFile(String name, String content) {
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
                    cv.put(MediaStore.Downloads.MIME_TYPE, "application/json");
                    Uri u = getContentResolver()
                            .insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    if (u == null) return "تعذّر الحفظ";
                    OutputStream os = getContentResolver().openOutputStream(u);
                    os.write(content.getBytes("UTF-8"));
                    os.close();
                } else {
                    File dir = Environment
                            .getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                    if (!dir.exists()) dir.mkdirs();
                    FileOutputStream fo = new FileOutputStream(new File(dir, name));
                    fo.write(content.getBytes("UTF-8"));
                    fo.close();
                }
                return "تم الحفظ في مجلد التنزيلات: " + name;
            } catch (Exception e) {
                return "تعذّر الحفظ: " + e.getMessage();
            }
        }

        @JavascriptInterface
        public void toast(final String msg) {
            runOnUiThread(new Runnable() {
                public void run() { Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show(); }
            });
        }

        /** نوع الجهاز بمقياس أندرويد الرسمي: uiMode ثم smallestScreenWidthDp */
        @JavascriptInterface
        public String deviceHint() {
            try {
                Configuration c = getResources().getConfiguration();
                int type = c.uiMode & Configuration.UI_MODE_TYPE_MASK;
                if (type == Configuration.UI_MODE_TYPE_TELEVISION) return "tv";
                if (type == Configuration.UI_MODE_TYPE_CAR) return "car";
                int sw = c.smallestScreenWidthDp;          // 320-480 هاتف، 600+ لوحي
                boolean land = c.orientation == Configuration.ORIENTATION_LANDSCAPE;
                int wdp = c.screenWidthDp, hdp = c.screenHeightDp;
                // شاشة سيارة: عريضة جداً وقصيرة بالعرض الأفقي
                if (land && wdp >= 900 && hdp <= 560) return "car";
                if (sw >= 720) return "tablet";
                if (sw >= 600) return "tablet";
                return "phone";
            } catch (Exception e) {
                return "";
            }
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_FILE) {
            if (filePick != null) {
                Uri[] out = null;
                if (res == RESULT_OK && data != null && data.getData() != null) {
                    out = new Uri[]{ data.getData() };
                }
                filePick.onReceiveValue(out);
                filePick = null;
            }
            return;
        }
        super.onActivityResult(req, res, data);
    }

    /* ---------- أزرار الريموت ---------- */
    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_BACK) {
            js("(function(){var s=document.getElementById('sheet');"
                    + "if(s&&s.dataset.open==='1'){s.dataset.open='0';return 1}return 0})()");
            // نترك التطبيق في الخلفية ليستمر الصوت بدل إغلاقه
            moveTaskToBack(true);
            return true;
        }
        if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || code == KeyEvent.KEYCODE_MEDIA_PLAY
                || code == KeyEvent.KEYCODE_MEDIA_PAUSE || code == KeyEvent.KEYCODE_HEADSETHOOK) {
            js("document.getElementById('pPlay').click()");
            return true;
        }
        if (code == KeyEvent.KEYCODE_MEDIA_NEXT) { js("document.getElementById('pNext').click()"); return true; }
        if (code == KeyEvent.KEYCODE_MEDIA_PREVIOUS) { js("document.getElementById('pPrev').click()"); return true; }
        return super.onKeyDown(code, e);
    }

    @Override
    protected void onDestroy() {
        try {
            if (session != null) { session.setActive(false); session.release(); }
        } catch (Exception ignored) { }
        try {
            Intent i = new Intent(this, PlayerService.class);
            i.setAction(PlayerService.ACTION_STOP);
            startService(i);
        } catch (Exception ignored) { }
        try { web.destroy(); } catch (Exception ignored) { }
        super.onDestroy();
    }
}
