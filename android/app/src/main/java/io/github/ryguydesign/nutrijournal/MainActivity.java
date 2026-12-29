package io.github.ryguydesign.nutrijournal;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import androidx.core.content.FileProvider;
import androidx.webkit.JavaScriptReplyProxy;
import androidx.webkit.WebMessageCompat;
import androidx.webkit.WebViewAssetLoader;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import java.io.File;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import org.json.JSONObject;

/**
 * The Android app: a full-screen WebView showing the web app from local files
 * (LocalContent), plus the Android pieces a browser can't do: camera
 * permission, photo picker with camera, saving backups through Android's
 * "save as" screen, the back button, updates (Updater) and the data for the
 * home-screen widget (NutriWidget).
 *
 * Security (OWASP MASVS): only the app's own origin is loaded in the WebView;
 * other links open in the browser. No file or content URL access. The bridge
 * (NutriNative) accepts messages only from the app's origin and main frame.
 * App data is excluded from Android cloud backup (GDPR: health data stays on
 * the phone unless the person exports it).
 */
public class MainActivity extends Activity implements Updater.Listener {
    static final String HOST = "appassets.androidplatform.net";
    static final String ORIGIN = "https://" + HOST;

    private static final int REQ_FILE = 1;
    private static final int REQ_SAVE = 2;
    private static final int REQ_CAMERA_FOR_PAGE = 3;
    private static final int REQ_CAMERA_FOR_CHOOSER = 4;
    private static final long RELOAD_AFTER_MS = 10 * 60 * 1000;
    private static final long CHECK_EVERY_MS = 6 * 60 * 60 * 1000;
    private static final int MAX_SAVE_CHARS = 60 * 1024 * 1024;

    private WebView web;
    private LocalContent content;
    private WebViewAssetLoader loader;

    private ValueCallback<Uri[]> fileCallback;
    private WebChromeClient.FileChooserParams pendingChooser;
    private Uri cameraUri;
    private File cameraFile;
    private PermissionRequest pendingPagePermission;
    private JavaScriptReplyProxy saveReply;
    private int saveId;
    private String saveText;
    private long pausedAt;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Updater.promoteReady(this);

        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#050806"));
        setContentView(web);
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setMediaPlaybackRequiresUserGesture(false); // camera preview in the barcode scanner
        s.setSupportMultipleWindows(false);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setUserAgentString(s.getUserAgentString() + " NutriJournalApp/" + BuildConfig.SHELL_VERSION);

        content = new LocalContent(this, Updater.activeDir(this));
        loader = new WebViewAssetLoader.Builder().setDomain(HOST).addPathHandler("/", content).build();

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return loader.shouldInterceptRequest(request.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if ("https".equals(u.getScheme()) && HOST.equals(u.getHost())) return false;
                if ("https".equals(u.getScheme()) || "mailto".equals(u.getScheme())) openExternal(u);
                return true; // never navigate the app's WebView away from the app
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                recreate();
                return true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(PermissionRequest request) {
                boolean ours = HOST.equals(request.getOrigin().getHost());
                boolean videoOnly = Arrays.asList(request.getResources()).equals(
                        Collections.singletonList(PermissionRequest.RESOURCE_VIDEO_CAPTURE));
                if (!ours || !videoOnly) {
                    request.deny();
                    return;
                }
                if (hasCamera()) {
                    request.grant(new String[] {PermissionRequest.RESOURCE_VIDEO_CAPTURE});
                } else {
                    pendingPagePermission = request;
                    requestPermissions(new String[] {Manifest.permission.CAMERA}, REQ_CAMERA_FOR_PAGE);
                }
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                if (wantsImage(params) && !hasCamera()) {
                    pendingChooser = params;
                    requestPermissions(new String[] {Manifest.permission.CAMERA}, REQ_CAMERA_FOR_CHOOSER);
                } else {
                    launchChooser(params);
                }
                return true;
            }
        });

        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(web, "NutriNative", Collections.singleton(ORIGIN), this::onBridgeMessage);
        }

        web.loadUrl(ORIGIN + "/index.html");
        Updater.checkAsync(this, this);
    }

    // ---- Back button, pause / resume --------------------------------------

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else moveTaskToBack(true);
    }

    @Override
    protected void onPause() {
        super.onPause();
        pausedAt = System.currentTimeMillis();
        web.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        long now = System.currentTimeMillis();
        // An update downloaded meanwhile: switch to it when coming back after
        // a while, so it never reloads under someone in the middle of typing.
        if (pausedAt > 0 && now - pausedAt > RELOAD_AFTER_MS && Updater.promoteReady(this)) {
            content.setDir(Updater.activeDir(this));
            web.reload();
        }
        if (now - Updater.lastCheck(this) > CHECK_EVERY_MS) Updater.checkAsync(this, this);
        // Let the page pick up water logged on the widget and refresh it.
        web.evaluateJavascript("window.__nutriNativeEvent && window.__nutriNativeEvent('resume')", null);
    }

    @Override
    protected void onDestroy() {
        if (web != null) web.destroy();
        super.onDestroy();
    }

    // ---- Updates -----------------------------------------------------------

    @Override
    public void onApkAvailable(String url) {
        SharedPreferences p = getSharedPreferences("ui", MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (now - p.getLong("apkPrompt", 0) < 24L * 60 * 60 * 1000 || isFinishing()) return;
        p.edit().putLong("apkPrompt", now).apply();
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(R.string.apk_update_title)
                .setMessage(R.string.apk_update_body)
                .setPositiveButton(R.string.apk_update_download, (d, w) -> openExternal(Uri.parse(url)))
                .setNegativeButton(R.string.later, null)
                .show();
    }

    @Override
    public void onWebReady(String version) {
        // Used the next time the app opens or comes back after a while.
    }

    // ---- Bridge (js/native.js) ----------------------------------------------

    private void onBridgeMessage(WebView view, WebMessageCompat message, Uri sourceOrigin, boolean isMainFrame, JavaScriptReplyProxy reply) {
        if (!isMainFrame || !HOST.equals(sourceOrigin.getHost()) || message.getData() == null) return;
        int id = 0;
        try {
            JSONObject msg = new JSONObject(message.getData());
            id = msg.optInt("id");
            switch (msg.optString("type")) {
                case "saveFile":
                    startSave(id, msg, reply);
                    break;
                case "appInfo":
                    JSONObject info = new JSONObject()
                            .put("id", id).put("ok", true)
                            .put("shell", BuildConfig.SHELL_VERSION)
                            .put("versionName", BuildConfig.VERSION_NAME)
                            .put("webVersion", Updater.currentVersion(this));
                    reply.postMessage(info.toString());
                    break;
                case "checkUpdates":
                    checkUpdates(id, reply);
                    break;
                case "applyUpdate":
                    // Switch to the downloaded web files now (the person asked).
                    if (Updater.promoteReady(this)) {
                        replyOk(reply, id, null);
                        content.setDir(Updater.activeDir(this));
                        web.post(() -> web.reload());
                    } else {
                        replyError(reply, id, "nothing to apply", false);
                    }
                    break;
                case "openApk":
                    String url = msg.optString("url", "");
                    if (url.startsWith(Updater.REPO)) {
                        openExternal(Uri.parse(url));
                        replyOk(reply, id, null);
                    } else {
                        replyError(reply, id, "not allowed", false);
                    }
                    break;
                case "widgetData":
                    if (NutriWidget.saveSummary(this, msg.optJSONObject("summary"))) replyOk(reply, id, null);
                    else replyError(reply, id, "bad summary", false);
                    break;
                case "pendingWater":
                    replyOk(reply, id, new JSONObject().put("items", NutriWidget.pending(this)));
                    break;
                case "ackWater":
                    NutriWidget.ack(this, msg.optJSONArray("ids") != null ? msg.optJSONArray("ids") : new org.json.JSONArray());
                    NutriWidget.updateAll(this);
                    replyOk(reply, id, null);
                    break;
                default:
                    replyError(reply, id, "unknown request", false);
            }
        } catch (Exception e) {
            replyError(reply, id, "bad request", false);
        }
    }

    private void checkUpdates(int id, JavaScriptReplyProxy reply) {
        Updater.checkNow(this, (r, error) -> {
            if (error != null) {
                replyError(reply, id, "offline", false);
                return;
            }
            try {
                JSONObject out = new JSONObject()
                        .put("versionName", BuildConfig.VERSION_NAME)
                        .put("webVersion", Updater.currentVersion(this));
                if (r.apkUrl != null) out.put("apkUrl", r.apkUrl).put("apkVersion", r.apkVersion);
                if (r.webReady != null) out.put("webReady", r.webReady);
                replyOk(reply, id, out);
            } catch (Exception e) {
                replyError(reply, id, "failed", false);
            }
        });
    }

    private void startSave(int id, JSONObject msg, JavaScriptReplyProxy reply) {
        if (saveReply != null) {
            replyError(reply, id, "busy", false);
            return;
        }
        String text = msg.optString("text", "");
        String mime = msg.optString("mime", "application/json");
        if (text.length() > MAX_SAVE_CHARS || !(mime.equals("application/json") || mime.equals("text/plain"))) {
            replyError(reply, id, "not allowed", false);
            return;
        }
        String name = msg.optString("name", "nutri-journal.json").replaceAll("[^A-Za-z0-9._-]", "_");
        if (name.length() > 100) name = name.substring(0, 100);
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(mime)
                .putExtra(Intent.EXTRA_TITLE, name);
        saveReply = reply;
        saveId = id;
        saveText = text;
        try {
            startActivityForResult(i, REQ_SAVE);
        } catch (ActivityNotFoundException e) {
            finishSave(false, "no file app", false);
        }
    }

    private void finishSave(boolean ok, String error, boolean cancelled) {
        JavaScriptReplyProxy r = saveReply;
        int id = saveId;
        saveReply = null;
        saveText = null;
        if (r == null) return;
        if (ok) {
            try {
                r.postMessage(new JSONObject().put("id", id).put("ok", true).toString());
            } catch (Exception ignored) {
                // nothing to report to
            }
        } else {
            replyError(r, id, error, cancelled);
        }
    }

    private static void replyOk(JavaScriptReplyProxy reply, int id, JSONObject extra) {
        try {
            JSONObject r = extra != null ? extra : new JSONObject();
            reply.postMessage(r.put("id", id).put("ok", true).toString());
        } catch (Exception ignored) {
            // nothing to report to
        }
    }

    private static void replyError(JavaScriptReplyProxy reply, int id, String error, boolean cancelled) {
        try {
            reply.postMessage(new JSONObject().put("id", id).put("ok", false).put("error", error).put("cancelled", cancelled).toString());
        } catch (Exception ignored) {
            // nothing to report to
        }
    }

    // ---- Camera and file picker ------------------------------------------------

    private boolean hasCamera() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private static boolean wantsImage(WebChromeClient.FileChooserParams params) {
        for (String t : params.getAcceptTypes()) if (t != null && t.startsWith("image")) return true;
        return false;
    }

    private void launchChooser(WebChromeClient.FileChooserParams params) {
        Intent pick = params.createIntent();
        Intent camera = null;
        cameraUri = null;
        cameraFile = null;
        if (wantsImage(params) && hasCamera()) {
            try {
                File dir = new File(getCacheDir(), "photos");
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IllegalStateException();
                File[] old = dir.listFiles();
                if (old != null) for (File f : old) //noinspection ResultOfMethodCallIgnored
                    f.delete();
                cameraFile = new File(dir, "label-" + System.currentTimeMillis() + ".jpg");
                cameraUri = FileProvider.getUriForFile(this, getPackageName() + ".files", cameraFile);
                camera = new Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                        .putExtra(MediaStore.EXTRA_OUTPUT, cameraUri)
                        .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception e) {
                camera = null;
            }
        }
        Intent launch;
        if (camera != null && params.isCaptureEnabled()) {
            launch = camera;
        } else {
            launch = Intent.createChooser(pick, null);
            if (camera != null) launch.putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[] {camera});
        }
        try {
            startActivityForResult(launch, REQ_FILE);
        } catch (ActivityNotFoundException e) {
            if (fileCallback != null) fileCallback.onReceiveValue(null);
            fileCallback = null;
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        boolean granted = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        if (requestCode == REQ_CAMERA_FOR_PAGE && pendingPagePermission != null) {
            if (granted) pendingPagePermission.grant(new String[] {PermissionRequest.RESOURCE_VIDEO_CAPTURE});
            else pendingPagePermission.deny();
            pendingPagePermission = null;
        } else if (requestCode == REQ_CAMERA_FOR_CHOOSER && pendingChooser != null) {
            WebChromeClient.FileChooserParams p = pendingChooser;
            pendingChooser = null;
            launchChooser(p); // without the camera option if it was refused
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE) {
            Uri[] result = null;
            if (resultCode == RESULT_OK) {
                if (data != null && data.getData() != null) result = new Uri[] {data.getData()};
                else if (cameraFile != null && cameraFile.length() > 0) result = new Uri[] {cameraUri};
            }
            if (fileCallback != null) fileCallback.onReceiveValue(result);
            fileCallback = null;
        } else if (requestCode == REQ_SAVE) {
            if (resultCode != RESULT_OK || data == null || data.getData() == null) {
                finishSave(false, "cancelled", true);
                return;
            }
            try (OutputStream out = getContentResolver().openOutputStream(data.getData(), "wt")) {
                if (out == null) throw new IllegalStateException();
                out.write(saveText.getBytes(StandardCharsets.UTF_8));
                finishSave(true, null, false);
            } catch (Exception e) {
                finishSave(false, "could not write the file", false);
            }
        }
    }

    private void openExternal(Uri u) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, u).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.no_browser, Toast.LENGTH_SHORT).show();
        }
    }
}
