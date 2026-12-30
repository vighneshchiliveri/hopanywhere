package com.hopanywhere.app;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Base64;
import android.view.WindowManager;
import android.webkit.*;
import android.widget.Toast;
import java.io.*;
import java.net.*;
import org.json.*;

public class MainActivity extends Activity {
    private static final String HOST = "hopanywhere.vercel.app";
    private static final String LATEST =
        "https://api.github.com/repos/vighneshchiliveri/hopanywhere/releases/latest";
    // Saves received files to Downloads in small pieces
    private static final String SAVE_JS =
        "if(!window.__hop){window.__hop=1;let busy=false;document.addEventListener('click',async e=>{"
      + "const a=e.target.closest('a[download]');if(!a)return;e.preventDefault();if(busy)return;busy=true;"
      + "try{const b=await(await fetch(a.href)).blob();if(Android.begin(a.download,b.type)){"
      + "for(let o=0;o<b.size;o+=524288){const u=await new Promise(r=>{const f=new FileReader();"
      + "f.onload=()=>r(f.result.split(',')[1]);f.readAsDataURL(b.slice(o,o+524288))});Android.write(u)}"
      + "Android.end()}}finally{busy=false}},true)}";

    private WebView web;
    private ValueCallback<Uri[]> picker;
    private long downloadId = -1;
    private Uri apk;

    private final BroadcastReceiver downloaded = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -2) != downloadId) return;
            apk = getSystemService(DownloadManager.class).getUriForDownloadedFile(downloadId);
            if (apk == null) toast("Update download failed");
            else install();
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        web = new WebView(this);
        setContentView(web);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.addJavascriptInterface(new Saver(), "Android");
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                if (HOST.equals(r.getUrl().getHost())) return false;
                startActivity(new Intent(Intent.ACTION_VIEW, r.getUrl()));
                return true;
            }
            @Override public void onPageFinished(WebView v, String url) {
                v.evaluateJavascript(SAVE_JS, null);
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb,
                                                       FileChooserParams p) {
                if (picker != null) picker.onReceiveValue(null);
                picker = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT).setType("*/*")
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                startActivityForResult(i, 1);
                return true;
            }
        });
        web.loadUrl("https://" + HOST + "/");

        IntentFilter f = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(downloaded, f, Context.RECEIVER_EXPORTED);
        else registerReceiver(downloaded, f);
        checkForUpdate();
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        if (code != 1 || picker == null) return;
        Uri[] uris = null;
        if (result == RESULT_OK && data != null) {
            ClipData clip = data.getClipData();
            if (clip != null) {
                uris = new Uri[clip.getItemCount()];
                for (int i = 0; i < uris.length; i++) uris[i] = clip.getItemAt(i).getUri();
            } else if (data.getData() != null) uris = new Uri[]{data.getData()};
        }
        picker.onReceiveValue(uris);
        picker = null;
    }

    private void checkForUpdate() {
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(LATEST).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                if (c.getResponseCode() != 200) return;
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                try (InputStream in = c.getInputStream()) {
                    byte[] buf = new byte[8192];
                    for (int n; (n = in.read(buf)) > 0; ) body.write(buf, 0, n);
                }
                JSONObject release = new JSONObject(body.toString("UTF-8"));
                int latest = Integer.parseInt(release.getString("tag_name").substring(1));
                if (latest <= BuildConfig.VERSION_CODE) return;
                String url = release.getJSONArray("assets").getJSONObject(0)
                                    .getString("browser_download_url");
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    new AlertDialog.Builder(this)
                        .setTitle("Update available")
                        .setMessage("Version 1." + latest + " is ready.")
                        .setPositiveButton("Update", (d, w) -> download(url, latest))
                        .setNegativeButton("Later", null)
                        .show();
                });
            } catch (Exception ignored) { /* offline: try next launch */ }
        }).start();
    }

    private void download(String url, int version) {
        DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url))
            .setTitle("Hopanywhere update")
            .setMimeType("application/vnd.android.package-archive")
            .setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS,
                                              "hopanywhere-" + version + ".apk");
        downloadId = getSystemService(DownloadManager.class).enqueue(r);
        toast("Downloading update…");
    }

    private void install() {
        if (!getPackageManager().canRequestPackageInstalls()) {
            toast("Allow installs, then come back");
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                     Uri.parse("package:" + getPackageName())));
            return;
        }
        startActivity(new Intent(Intent.ACTION_VIEW)
            .setDataAndType(apk, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        apk = null;
    }

    @Override protected void onResume() {
        super.onResume();
        if (apk != null && getPackageManager().canRequestPackageInstalls()) install();
    }

    @Override protected void onDestroy() {
        unregisterReceiver(downloaded);
        web.destroy();
        super.onDestroy();
    }

    private void toast(String s) {
        runOnUiThread(() -> Toast.makeText(this, s, Toast.LENGTH_LONG).show());
    }

    private class Saver {
        private OutputStream out;
        private boolean failed;

        @JavascriptInterface public boolean begin(String name, String mime) {
            try {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Downloads.DISPLAY_NAME, name);
                if (mime != null && !mime.isEmpty()) v.put(MediaStore.Downloads.MIME_TYPE, mime);
                Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                out = getContentResolver().openOutputStream(u);
                failed = false;
                toast("Saving " + name);
                return true;
            } catch (Exception e) { toast("Could not save file"); return false; }
        }
        @JavascriptInterface public void write(String b64) {
            try { out.write(Base64.decode(b64, Base64.DEFAULT)); }
            catch (Exception e) { failed = true; }
        }
        @JavascriptInterface public void end() {
            try { out.close(); } catch (Exception e) { failed = true; }
            toast(failed ? "Could not save file" : "Saved to Downloads");
        }
    }
}
