package com.yuyu.todo;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.Toast;

import androidx.core.content.FileProvider;
import androidx.webkit.WebViewAssetLoader;
import androidx.webkit.WebViewClientCompat;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {

    /**
     * 用 WebViewAssetLoader 把页面挂到 https 虚拟域名下，
     * 这样 localStorage / matchMedia 才正常（file:// 会丢数据）。
     */
    private static final String SITE = "https://appassets.androidplatform.net";

    /**
     * 更新源。改了这个地址，App 就会去这儿找 version.json 和 index.html。
     */
    private static final String UPDATE_BASE = "https://nuodon.github.io/yuyutodo/fish-todo/";

    private WebView web;
    private File webDir;
    private File webFile;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        webDir = new File(getFilesDir(), "web");
        webFile = new File(webDir, "index.html");
        if (!webDir.exists()) webDir.mkdirs();

        web = new WebView(this);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setSupportZoom(false);
        s.setMediaPlaybackRequiresUserGesture(false);

        web.setBackgroundColor(0xFF0B1017);
        web.setOverScrollMode(WebView.OVER_SCROLL_NEVER);
        web.setWebChromeClient(new WebChromeClient());

        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .addPathHandler("/app/", new WebViewAssetLoader.InternalStoragePathHandler(this, webDir))
                .build();

        web.setWebViewClient(new WebViewClientCompat() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return loader.shouldInterceptRequest(request.getUrl());
            }
        });

        web.addJavascriptInterface(new Bridge(), "AndroidBridge");

        // 有下载过的新版就用新版，没有再回退到 APK 里自带的那份
        if (webFile.exists()) {
            web.loadUrl(SITE + "/app/index.html");
        } else {
            web.loadUrl(SITE + "/assets/index.html");
        }

        setContentView(web);

        // 启动时后台悄悄看一眼有没有新版（不打扰用户）
        new Thread(new Runnable() {
            @Override
            public void run() {
                tryUpdate(false);
            }
        }).start();
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.removeJavascriptInterface("AndroidBridge");
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    /**
     * 拉 version.json 比一下；不一样就把 index.html 下载到本地。
     *
     * @param manual true 表示用户在设置里点的，需要给出明确结果
     * @return "ok" | "none" | "err"；非手动时返回 null
     */
    private String tryUpdate(boolean manual) {
        try {
            String json = fetch(UPDATE_BASE + "version.json");
            if (json == null) return manual ? "err" : null;

            JSONObject obj = new JSONObject(json);
            String remote = obj.optString("version", "");
            if (remote.isEmpty()) return manual ? "err" : null;

            SharedPreferences sp = getSharedPreferences("yuyu", MODE_PRIVATE);
            String local = sp.getString("version", "");
            if (remote.equals(local)) return manual ? "none" : null;

            String html = fetch(UPDATE_BASE + "index.html");
            if (html == null) return manual ? "err" : null;

            if (!webDir.exists()) webDir.mkdirs();
            FileOutputStream fos = new FileOutputStream(webFile);
            fos.write(html.getBytes(StandardCharsets.UTF_8));
            fos.flush();
            fos.close();

            sp.edit().putString("version", remote).apply();
            return manual ? "ok" : null;

        } catch (Exception e) {
            return manual ? "err" : null;
        }
    }

    private String fetch(String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(urlStr);
            conn = (HttpURLConnection) u.openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("Cache-Control", "no-cache");
            if (conn.getResponseCode() != 200) return null;

            InputStream in = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            return new String(out.toByteArray(), StandardCharsets.UTF_8);

        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public class Bridge {

        @JavascriptInterface
        public boolean available() {
            return true;
        }

        /**
         * 用户在设置里点「检查更新」时调用。
         * 注意：这是个同步调用，最多卡 8 秒，所以只在用户主动点的时候用。
         */
        @JavascriptInterface
        public String checkUpdate() {
            return tryUpdate(true);
        }

        /**
         * 把文本写成文件，然后交给系统去打开（日历 App 一般会接 text/calendar）。
         *
         * @return "ok"    已发起打开
         *         "saved" 文件存好了，但没找到能打开的 App
         *         "err:…" 失败
         */
        @JavascriptInterface
        public String saveAndOpen(String filename, String content, String mime) {
            try {
                File dir = getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS);
                if (dir == null) dir = getFilesDir();
                if (!dir.exists() && !dir.mkdirs()) {
                    return "err:建不了目录";
                }

                File f = new File(dir, filename);
                FileOutputStream fos = new FileOutputStream(f);
                fos.write(content.getBytes(StandardCharsets.UTF_8));
                fos.flush();
                fos.close();

                final Uri uri = FileProvider.getUriForFile(
                        MainActivity.this,
                        getPackageName() + ".fileprovider",
                        f);

                final Intent intent = new Intent(Intent.ACTION_VIEW);
                intent.setDataAndType(uri, mime);
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);

                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            startActivity(Intent.createChooser(intent, "选一个 App 打开"));
                        } catch (Exception e) {
                            Toast.makeText(MainActivity.this,
                                    "文件存好了，但没找到能打开 .ics 的 App",
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                });
                return "ok";

            } catch (Exception e) {
                return "err:" + e.getMessage();
            }
        }

        @JavascriptInterface
        public void toast(final String msg) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
                }
            });
        }
    }
}
