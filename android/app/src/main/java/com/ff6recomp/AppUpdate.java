package com.ff6recomp;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The latest published stable GitHub release, when it is newer than this installation, with its APK
 * (null when the release has none, or GitHub gave no SHA-256 for it: then only its page can be
 * opened). {@code sha256} is GitHub's digest of the APK in hex; AppInstaller installs nothing else.
 */
record AppUpdate(String tag, String apkUrl, long apkSize, String sha256) {
    /** The project on GitHub (also BugReport's issue form). */
    static final String REPO = "GeigeeTech/AtmaRecomp";
    private static final String API = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final Pattern VERSION = Pattern.compile("[vV]?([0-9]{1,9})\\.([0-9]{1,9})\\.([0-9]{1,9})(-NonThorFix)?");

    String releaseUrl() {
        return "https://github.com/" + REPO + "/releases/tag/" + tag;
    }

    static AppUpdate latest(String installed) throws IOException, JSONException {
        HttpURLConnection connection = (HttpURLConnection) new URL(API).openConnection();
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(5000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", "application/vnd.github+json");
        connection.setRequestProperty("User-Agent", "AtmaRecomp/" + installed);
        try {
            int status = connection.getResponseCode();
            if (status == HttpURLConnection.HTTP_NOT_FOUND) return null;
            if (status != HttpURLConnection.HTTP_OK) throw new IOException("GitHub returned HTTP " + status);
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream response = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                for (int n; (n = input.read(buffer)) != -1; ) {
                    if (response.size() + n > MAX_RESPONSE_BYTES) throw new IOException("Release response is too large");
                    response.write(buffer, 0, n);
                }
                return parse(new String(response.toByteArray(), StandardCharsets.UTF_8), installed);
            }
        } finally {
            connection.disconnect();
        }
    }

    static AppUpdate parse(String response, String installed) throws JSONException {
        JSONObject release = new JSONObject(response);
        String tag = release.optString("tag_name", "");
        if (release.optBoolean("draft") || release.optBoolean("prerelease") || !isNewer(tag, installed)) return null;
        JSONArray assets = release.optJSONArray("assets");
        JSONObject apk = null;
        for (int i = 0; assets != null && i < assets.length(); i++) {
            JSONObject asset = assets.getJSONObject(i);
            String name = asset.optString("name", "");
            if (!name.toLowerCase(Locale.ROOT).endsWith(".apk") || !"uploaded".equals(asset.optString("state", "uploaded"))) continue;
            // One APK per release; should there be more, the one named for the app.
            if (apk == null || name.startsWith("AtmaRecomp")) apk = asset;
        }
        if (apk == null) return new AppUpdate(tag, null, 0, null);
        String url = apk.optString("browser_download_url", "");
        if (!url.startsWith("https://")) return new AppUpdate(tag, null, 0, null);
        String digest = apk.optString("digest", "");
        String sha256 = digest.matches("sha256:[0-9a-fA-F]{64}") ? digest.substring(7).toLowerCase(Locale.ROOT) : null;
        // No checksum, no install: without one only the release page is offered.
        if (sha256 == null) return new AppUpdate(tag, null, 0, null);
        return new AppUpdate(tag, url, Math.max(0, apk.optLong("size", 0)), sha256);
    }

    private static boolean isNewer(String tag, String installed) {
        if (installed == null) return false;
        Matcher latest = VERSION.matcher(tag), current = VERSION.matcher(installed);
        if (!latest.matches() || !current.matches()) return false;
        for (int i = 1; i <= 3; i++) {
            int comparison = Integer.compare(Integer.parseInt(latest.group(i)), Integer.parseInt(current.group(i)));
            if (comparison != 0) return comparison > 0;
        }
        return latest.group(4) != null && current.group(4) == null;
    }
}
