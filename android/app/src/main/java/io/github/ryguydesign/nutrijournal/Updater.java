package io.github.ryguydesign.nutrijournal;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * Keeps the app's web files current without a new APK.
 *
 * Each build on GitHub publishes a release with web.zip, manifest.json and
 * manifest.json.sig. The app downloads the manifest from the latest release,
 * checks its signature and version (UpdateCore), downloads web.zip, checks
 * its SHA-256 against the manifest, unpacks it into files/web/<version>, and
 * marks it "ready". The next time the app starts (or returns after a long
 * pause) the ready version becomes active. Bundled files in the APK are used
 * whenever nothing newer has been installed.
 *
 * When the manifest says a newer app shell is needed (new Android features),
 * the app offers to download the new APK instead.
 */
final class Updater {
    static final String REPO = "https://github.com/RyguyDesign/Nutri-journal/";
    static final String MANIFEST_URL = REPO + "releases/latest/download/manifest.json";
    static final String SIGNATURE_URL = REPO + "releases/latest/download/manifest.json.sig";

    private static final String PREFS = "updates";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();

    /** What a check found. Null fields: nothing of that kind. */
    static final class Result {
        String apkUrl;      // newer app (APK) to download
        String apkVersion;  // its version name, e.g. 1.3.12
        String webReady;    // newer web files downloaded, used on restart
    }

    interface Listener {
        void onApkAvailable(String url);
        void onWebReady(String version);
    }

    private Updater() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static File webRoot(Context c) {
        return new File(c.getFilesDir(), "web");
    }

    /** Version of the web files inside the APK. */
    static String bundledVersion(Context c) {
        try (InputStream in = c.getAssets().open("www/version.json")) {
            return new JSONObject(new String(readAll(in, 4096), StandardCharsets.UTF_8)).optString("version", "0");
        } catch (Exception e) {
            return "0";
        }
    }

    private static boolean usable(File dir) {
        return dir != null && new File(dir, "index.html").isFile() && new File(dir, "version.json").isFile();
    }

    /** Folder to serve from, or null for the files bundled in the APK. */
    static File activeDir(Context c) {
        String v = prefs(c).getString("active", null);
        if (v == null || UpdateCore.compareVersions(v, bundledVersion(c)) <= 0) return null;
        File dir = new File(webRoot(c), v);
        return usable(dir) ? dir : null;
    }

    /** Version currently served. */
    static String currentVersion(Context c) {
        File dir = activeDir(c);
        return dir != null ? dir.getName() : bundledVersion(c);
    }

    /**
     * Make a downloaded ("ready") version active if it is newer than what is
     * served. Returns true when the active files changed. Also removes old
     * versions.
     */
    static boolean promoteReady(Context c) {
        SharedPreferences p = prefs(c);
        String ready = p.getString("ready", null);
        boolean changed = false;
        if (ready != null && UpdateCore.compareVersions(ready, currentVersion(c)) > 0 && usable(new File(webRoot(c), ready))) {
            p.edit().putString("active", ready).remove("ready").apply();
            changed = true;
        }
        cleanup(c);
        return changed;
    }

    private static void cleanup(Context c) {
        File[] dirs = webRoot(c).listFiles();
        if (dirs == null) return;
        File active = activeDir(c);
        String ready = prefs(c).getString("ready", null);
        for (File d : dirs) {
            boolean keep = (active != null && d.getName().equals(active.getName())) || d.getName().equals(ready);
            if (!keep) UpdateCore.deleteTree(d);
        }
    }

    /** Check for updates in the background; callbacks run on the main thread. */
    static void checkAsync(Context context, Listener listener) {
        final Context c = context.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        IO.execute(() -> {
            try {
                Result r = check(c);
                if (r.apkUrl != null) main.post(() -> listener.onApkAvailable(r.apkUrl));
                if (r.webReady != null) main.post(() -> listener.onWebReady(r.webReady));
            } catch (Exception e) {
                // Offline or a bad update: keep using what we have.
            }
        });
    }

    interface Done {
        void done(Result result, Exception error);
    }

    /** Check now (the "Check for updates" button); the answer comes on the main thread. */
    static void checkNow(Context context, Done done) {
        final Context c = context.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        IO.execute(() -> {
            try {
                Result r = check(c);
                main.post(() -> done.done(r, null));
            } catch (Exception e) {
                main.post(() -> done.done(null, e));
            }
        });
    }

    /** A newer web version is downloaded and waiting for a restart. */
    static String readyVersion(Context c) {
        String ready = prefs(c).getString("ready", null);
        return ready != null && UpdateCore.compareVersions(ready, currentVersion(c)) > 0 ? ready : null;
    }

    static long lastCheck(Context c) {
        return prefs(c).getLong("lastCheck", 0);
    }

    private static Result check(Context c) throws Exception {
        Result result = new Result();
        byte[] manifest = get(MANIFEST_URL, 256 * 1024);
        String signature = new String(get(SIGNATURE_URL, 4096), StandardCharsets.US_ASCII);
        if (!UpdateCore.verify(manifest, signature, UpdateCore.publicKey(UpdateCore.UPDATE_PUBLIC_KEY))) {
            throw new SecurityException("update manifest signature is invalid");
        }
        JSONObject json = new JSONObject(new String(manifest, StandardCharsets.UTF_8));

        JSONObject apk = json.optJSONObject("apk");
        if (apk != null && apk.optInt("shell", 0) > BuildConfig.SHELL_VERSION) {
            String url = apk.optString("url", "");
            if (url.startsWith(REPO)) {
                result.apkUrl = url;
                result.apkVersion = apk.optString("versionName", "");
            }
        }
        prefs(c).edit().putLong("lastCheck", System.currentTimeMillis()).apply();
        result.webReady = readyVersion(c);

        JSONObject web = json.optJSONObject("web");
        if (web == null || web.optInt("minShell", 1) > BuildConfig.SHELL_VERSION) return result;
        String version = web.optString("version", "");
        String newest = currentVersion(c);
        String ready = prefs(c).getString("ready", null);
        if (ready != null && UpdateCore.compareVersions(ready, newest) > 0) newest = ready;
        if (UpdateCore.compareVersions(version, newest) <= 0) return result;

        String url = web.optString("url", "");
        String sha = web.optString("sha256", "").toLowerCase(Locale.ROOT);
        if (!url.startsWith(REPO) || !sha.matches("[0-9a-f]{64}")) return result;

        File zip = new File(c.getCacheDir(), "web-update.zip");
        download(url, zip, UpdateCore.MAX_ZIP_BYTES);
        try {
            if (!sha.equals(UpdateCore.sha256Hex(zip))) throw new SecurityException("update file does not match");
            File tmp = new File(webRoot(c), version + ".tmp");
            File dest = new File(webRoot(c), version);
            UpdateCore.deleteTree(tmp);
            UpdateCore.deleteTree(dest);
            try (InputStream in = new FileInputStream(zip)) {
                UpdateCore.unzip(in, tmp);
            }
            // The unpacked files must say the same version the signed manifest did.
            String inside;
            try (InputStream in = new FileInputStream(new File(tmp, "version.json"))) {
                inside = new JSONObject(new String(readAll(in, 4096), StandardCharsets.UTF_8)).optString("version");
            }
            if (!version.equals(inside) || !usable(tmp) || !tmp.renameTo(dest)) {
                UpdateCore.deleteTree(tmp);
                throw new IOException("update unusable");
            }
            prefs(c).edit().putString("ready", version).apply();
            result.webReady = version;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            zip.delete();
        }
        return result;
    }

    private static HttpURLConnection open(String url) throws IOException {
        if (!url.startsWith("https://")) throw new IOException("https only");
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setInstanceFollowRedirects(true); // github.com -> GitHub's file servers, https only
        con.setConnectTimeout(15000);
        con.setReadTimeout(30000);
        con.setRequestProperty("User-Agent", "NutriJournalApp/" + BuildConfig.SHELL_VERSION);
        if (con.getResponseCode() != 200) {
            con.disconnect();
            throw new IOException("HTTP " + con.getResponseCode());
        }
        if (!con.getURL().getProtocol().equals("https")) {
            con.disconnect();
            throw new IOException("redirected off https");
        }
        return con;
    }

    private static byte[] get(String url, int max) throws IOException {
        HttpURLConnection con = open(url);
        try (InputStream in = con.getInputStream()) {
            return readAll(in, max);
        } finally {
            con.disconnect();
        }
    }

    private static void download(String url, File to, long max) throws IOException {
        HttpURLConnection con = open(url);
        long total = 0;
        byte[] buf = new byte[64 * 1024];
        try (InputStream in = con.getInputStream(); OutputStream out = new FileOutputStream(to)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > max) throw new IOException("download too large");
                out.write(buf, 0, n);
            }
        } finally {
            con.disconnect();
        }
    }

    private static byte[] readAll(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (out.size() + n > max) throw new IOException("response too large");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
}
