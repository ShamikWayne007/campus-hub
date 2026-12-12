package com.shamik.campushub;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;

/**
 * Shows the Campus Hub web app. All data (timetable, menu, placement mail) is fetched live
 * by the page from the Google Apps Script project. The page itself also stays current:
 * each launch downloads the newest version from the website and uses it next time,
 * falling back to the copy bundled in the APK.
 */
public class MainActivity extends Activity {

    static final String HOST = "appassets.androidplatform.net";
    static final String START = "https://" + HOST + "/index.html";
    static final String SITE = "https://shamikwayne007.github.io/campus-hub/index.html";
    static final String EXTRA_TAB = "tab";
    static final int BG = Color.parseColor("#07070b");

    private WebView web;
    private boolean loaded = false;
    private String pendingTab = null;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        web = new WebView(this);
        web.setBackgroundColor(BG);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);          // keeps each user's subjects, groups and leaves
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setUserAgentString(s.getUserAgentString() + " CampusHubAndroid/2");

        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (!HOST.equals(u.getHost())) return null;   // everything else goes to the network
                String path = u.getPath();
                if (path == null || path.isEmpty() || path.equals("/")) path = "/index.html";
                try {
                    InputStream in;
                    File latest = new File(getFilesDir(), "index.html");
                    if (path.equals("/index.html") && latest.length() > 20000) in = new FileInputStream(latest);
                    else in = getAssets().open(path.substring(1));
                    return new WebResourceResponse(mime(path), "utf-8", in);
                } catch (IOException e) {
                    return new WebResourceResponse("text/plain", "utf-8", 404, "Not found",
                            new HashMap<String, String>(), new ByteArrayInputStream(new byte[0]));
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (HOST.equals(u.getHost())) return false;
                openOutside(u);                                // mail links, PDFs, other sites
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                loaded = true;
                view.postDelayed(MainActivity.this::openPendingTab, 400);
            }
        });

        web.setDownloadListener((url, ua, disposition, mimetype, length) -> {
            if (url != null && url.startsWith("http")) openOutside(Uri.parse(url));
        });

        readTab(getIntent());
        if (saved != null) web.restoreState(saved);
        else web.loadUrl(START);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        }
        UpdateJob.schedule(this);
        fetchLatestPage();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        readTab(intent);
        if (loaded) openPendingTab();
    }

    private void readTab(Intent i) {
        if (i != null && i.getStringExtra(EXTRA_TAB) != null) pendingTab = i.getStringExtra(EXTRA_TAB);
    }

    /** Switches the page to a tab, e.g. "Placement" when a placement notification is tapped. */
    private void openPendingTab() {
        if (pendingTab == null || web == null) return;
        String name = pendingTab.replaceAll("[^A-Za-z ]", "");
        pendingTab = null;
        web.evaluateJavascript("(function(){var b=Array.prototype.find.call(document.querySelectorAll('[role=tab],#tabs button'),"
                + "function(x){return x.textContent.trim().toLowerCase().indexOf('" + name.toLowerCase() + "')===0});"
                + "if(b){b.click();window.scrollTo(0,0);}})()", null);
    }

    /** Saves the newest page from the website, so design updates arrive without a new APK. */
    private void fetchLatestPage() {
        new Thread(() -> {
            HttpURLConnection con = null;
            try {
                con = (HttpURLConnection) new URL(SITE + "?t=" + System.currentTimeMillis()).openConnection();
                con.setConnectTimeout(15000);
                con.setReadTimeout(30000);
                con.setUseCaches(false);
                if (con.getResponseCode() != 200) return;
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (InputStream in = con.getInputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                String page = out.toString("UTF-8");
                if (page.length() < 20000 || !page.contains("API_URL") || !page.trim().endsWith("</html>")) return;
                File tmp = new File(getFilesDir(), "index.html.tmp");
                try (FileOutputStream f = new FileOutputStream(tmp)) {
                    f.write(out.toByteArray());
                }
                tmp.renameTo(new File(getFilesDir(), "index.html"));
            } catch (Exception ignored) {
            } finally {
                if (con != null) con.disconnect();
            }
        }).start();
    }

    private void openOutside(Uri u) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, u));
        } catch (Exception ignored) {
        }
    }

    private static String mime(String path) {
        String p = path.toLowerCase();
        if (p.endsWith(".html")) return "text/html";
        if (p.endsWith(".js")) return "application/javascript";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".json")) return "application/json";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".svg")) return "image/svg+xml";
        return "application/octet-stream";
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) web.onResume();   // the page refreshes its data when it becomes visible again
    }

    @Override
    protected void onPause() {
        if (web != null) web.onPause();
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (web != null) web.saveState(out);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }
}
