package io.github.ryguydesign.nutrijournal;

import android.content.Context;
import android.webkit.WebResourceResponse;
import androidx.webkit.WebViewAssetLoader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Serves the app's web files at https://appassets.androidplatform.net/ from
 * either an installed update (files/web/<version>) or the files bundled in
 * the APK (assets/www). Only one source is used at a time, so files from two
 * versions are never mixed. Nothing is loaded from the internet.
 */
final class LocalContent implements WebViewAssetLoader.PathHandler {
    private static final Map<String, String> TYPES = new HashMap<>();

    static {
        TYPES.put("html", "text/html");
        TYPES.put("js", "text/javascript");
        TYPES.put("mjs", "text/javascript");
        TYPES.put("css", "text/css");
        TYPES.put("json", "application/json");
        TYPES.put("webmanifest", "application/manifest+json");
        TYPES.put("svg", "image/svg+xml");
        TYPES.put("png", "image/png");
        TYPES.put("jpg", "image/jpeg");
        TYPES.put("jpeg", "image/jpeg");
        TYPES.put("woff2", "font/woff2");
        TYPES.put("txt", "text/plain");
    }

    private final Context context;
    private volatile File dir;

    LocalContent(Context context, File dir) {
        this.context = context;
        this.dir = dir;
    }

    void setDir(File dir) {
        this.dir = dir;
    }

    @Override
    public WebResourceResponse handle(String path) {
        if (path == null || path.isEmpty()) path = "index.html";
        if (path.startsWith("/") || path.contains("..") || path.contains("\\") || path.contains("\0")) return null;
        String ext = path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        String type = TYPES.get(ext);
        if (type == null) return null;
        try {
            InputStream in = open(path);
            if (in == null) return null;
            boolean text = type.startsWith("text/") || type.endsWith("json") || type.equals("image/svg+xml");
            WebResourceResponse r = new WebResourceResponse(type, text ? "utf-8" : null, in);
            Map<String, String> headers = new HashMap<>();
            headers.put("Cache-Control", "no-cache");
            headers.put("X-Content-Type-Options", "nosniff");
            r.setResponseHeaders(headers);
            return r;
        } catch (IOException e) {
            return null;
        }
    }

    private InputStream open(String path) throws IOException {
        File d = dir;
        if (d != null) {
            File f = new File(d, path);
            if (!f.getCanonicalPath().startsWith(d.getCanonicalPath() + File.separator) || !f.isFile()) return null;
            return new FileInputStream(f);
        }
        try {
            return context.getAssets().open("www/" + path);
        } catch (IOException e) {
            return null;
        }
    }
}
