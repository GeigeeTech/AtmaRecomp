package com.ff6recomp;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The latest published stable GitHub release, when it is newer than this installation. */
record AppUpdate(String tag) {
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
        return new AppUpdate(tag);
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
