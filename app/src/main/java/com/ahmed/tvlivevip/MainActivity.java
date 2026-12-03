package com.ahmed.tvlivevip;

import android.app.Activity;
import android.content.pm.ActivityInfo;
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
 * TV LIVE VIP — واجهة الموقع داخل WebView.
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
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#0E2A24"));
        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#0E2A24"));
        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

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
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setUserAgentString(s.getUserAgentString() + " TVLiveVIP/1.0");

        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new Chrome());
        if (b != null) web.restoreState(b);
        else web.loadUrl("https://" + HOST + "/index.html");
    }

    /** وكيل: يجيب الطلب بنفسه ويضيف CORS. الصور والخطوط تمر مباشرة. */
    private class Client extends WebViewClient {
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
            Uri u = req.getUrl();
            if (HOST.equals(u.getHost())) return assets.shouldInterceptRequest(u);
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
            return !HOST.equals(req.getUrl().getHost());
        }
    }

    private WebResourceResponse proxy(String url, Map<String, String> in, int hops) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(12000);
        c.setReadTimeout(20000);
        for (Map.Entry<String, String> h : in.entrySet()) {
            String k = h.getKey();
            if (k.equalsIgnoreCase("Origin") || k.equalsIgnoreCase("Referer") || k.equalsIgnoreCase("Host")) continue;
            c.setRequestProperty(k, h.getValue());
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

        @JavascriptInterface
        public String version() { return "1.0.0"; }
    }

    @Override
    public void onBackPressed() {
        if (fullView != null) { new Chrome().onHideCustomView(); return; }
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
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
