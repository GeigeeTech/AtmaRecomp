package com.ff6recomp;

import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hides what names the player in anything that leaves the app (the problem report, saved and copied
 * logs): the folders they chose for the game and its files, an SD card's ID, and the folder name
 * made from their Steam ID. Each hidden character becomes a '*', so a path keeps its slashes and
 * length, and Android's binary crash traces stay readable.
 */
final class PrivatePaths {
    /** An SD card's ID, any other folder of the player's (one chosen before; its end isn't known, so
     *  the names after it go too), a picked folder's address, and SteamAchievements.prepare's folder. */
    private static final Pattern ALWAYS = Pattern.compile("(?<=/storage/)[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}"
            + "|(?<=/storage/(?:emulated/[0-9]{1,3}|[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4})/)(?!Android/|\\*)[^\"';:<>\\x00-\\x1F]+"
            + "|(?<=content://com\\.android\\.externalstorage\\.documents/)[^\\s\"<>\\x00-\\x1F]+"
            + "|(?<=steam-achievements/)[A-Za-z0-9_=-]{43,44}");
    private static final Pattern VOLUME = Pattern.compile("/storage/(?:emulated/[0-9]+|[^/]+)");

    /** The chosen folders, as their UTF-8 bytes read as Latin-1 (like the text searched), longest first. */
    private final List<String> folders = new ArrayList<>();

    PrivatePaths(Context c) {
        add(Storage.custom(c));
        String tree = c.getSharedPreferences("ff6recomp", Context.MODE_PRIVATE).getString("game_tree", null);
        if (tree != null) try {
            add(Storage.treeToPath(Uri.parse(tree)));
        } catch (IllegalArgumentException notATree) {
            // nothing to hide
        }
        folders.sort(Comparator.comparingInt(String::length).reversed());
    }

    private void add(File folder) {
        if (folder == null) return;
        String path = latin1(folder.getAbsolutePath());
        Matcher m = VOLUME.matcher(path);
        if (path.length() > (m.lookingAt() ? m.end() + 1 : 1)) folders.add(path);
    }

    byte[] hide(byte[] data) {
        return hideLatin1(new String(data, StandardCharsets.ISO_8859_1)).getBytes(StandardCharsets.ISO_8859_1);
    }

    String hide(String text) {
        return new String(hide(text.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
    }

    private String hideLatin1(String s) {
        for (String folder : folders) {
            Matcher m = VOLUME.matcher(folder);
            int keep = m.lookingAt() ? m.end() : 0;
            s = s.replace(folder, folder.substring(0, keep) + stars(folder.substring(keep)));
        }
        Matcher m = ALWAYS.matcher(s);
        StringBuffer out = new StringBuffer();
        while (m.find()) m.appendReplacement(out, stars(m.group()));
        return m.appendTail(out).toString();
    }

    private static String stars(String s) {
        return s.replaceAll("[^/]", "*");
    }

    private static String latin1(String s) {
        return new String(s.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
    }

    /** What a fix may need to know of a chosen folder: "on the SD card, 34 characters, with spaces". */
    static String kind(File folder) {
        String path = folder.getAbsolutePath();
        return (path.startsWith("/storage/emulated/") ? "on the device" : "on the SD card") + ", " + path.length() + " characters"
                + (path.indexOf(' ') >= 0 ? ", with spaces" : "")
                + (path.chars().anyMatch(ch -> ch > 126) ? ", with letters outside A-Z" : "");
    }
}
