package com.ff6recomp;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The app's own words (the launcher, the in-game settings and the second screen) in the game's
 * language, GameSettings.LANGUAGE. The English text is the key: the files in assets/lang give, for
 * each, a line per language (tools/lang_check.py checks them against the code). Missing words stay
 * English. The mod catalog's own words go through catalog(); mod names and files never do, so they
 * stay as their authors wrote them.
 *
 * Code looks words up where it shows them: t("…") and f("…", args). Lists built once (the
 * settings' choices, the story guide) mark theirs with mark("…") and look them up when shown, so a
 * change of language shows at once.
 */
final class Lang {
    private Lang() {}

    /** The codes in the files, by the game's text slot (GameSettings.LANGUAGE's values; 2 is empty). */
    private static final String[] CODES = {"ja", "en", null, "de", "fr", "it", "es", "zh-CN", "zh-TW", "ko", "th", "ru", "pt-BR"};
    private static final String DIR = "lang";

    private static volatile int language = 1;
    private static volatile Map<String, String> words = Collections.emptyMap();

    /** The launcher's processes: the language its settings hold. */
    static void fromSettings(Context c) {
        SharedPreferences p = c.getSharedPreferences("ff6recomp", Context.MODE_PRIVATE);
        use(c, GameSettings.LANGUAGE.get(p));
    }

    /** The words of another language from now on; true if it changed. */
    static synchronized boolean use(Context c, int slot) {
        if (slot < 0 || slot >= CODES.length || CODES[slot] == null) slot = 1;
        if (slot == language) return false;
        words = slot == 1 ? Collections.emptyMap() : read(c.getApplicationContext().getAssets(), CODES[slot]);
        language = slot;
        return true;
    }

    static int language() {
        return language;
    }

    /** The words in the current language (English, the key, when there are none). */
    static String t(String english) {
        if (english == null) return null;
        String w = words.get(english);
        return w != null ? w : english;
    }

    /** t, then its %s and %d filled in. */
    static String f(String english, Object... args) {
        return String.format(Locale.ROOT, t(english), args);
    }

    /** The mod catalog's words (its sections, option titles that name a part of the game, the
     *  presets): translated where assets/lang/catalog.txt has them. Option titles that are a mod's
     *  own name, choice names and files have no entry there, so they stay as written. */
    static String catalog(String english) {
        return t(english);
    }

    /** Words kept in a list built once: looked up with t when shown. */
    static String mark(String english) {
        return english;
    }

    /** The language's own rules (dates, sorting), for the system's formatters. */
    static Locale locale() {
        String code = CODES[language];
        return code == null ? Locale.ENGLISH : Locale.forLanguageTag(code);
    }

    /** Every file's lines for one language: "= English" starts an entry, "<code> words" follows. */
    private static Map<String, String> read(AssetManager assets, String code) {
        Map<String, String> map = new HashMap<>();
        String prefix = code + " ";
        try {
            String[] files = assets.list(DIR);
            if (files == null) return map;
            for (String name : files) {
                if (!name.endsWith(".txt")) continue;
                try (BufferedReader in = new BufferedReader(new InputStreamReader(assets.open(DIR + "/" + name),
                        StandardCharsets.UTF_8))) {
                    String key = null, line;
                    while ((line = in.readLine()) != null) {
                        if (line.startsWith("= ")) key = unescape(line.substring(2));
                        else if (key != null && line.startsWith(prefix)) map.put(key, unescape(line.substring(prefix.length())));
                    }
                }
            }
        } catch (IOException e) {
            Log.w(BuildInfo.LOG_TAG, "Could not read the " + code + " words: " + e.getMessage());
        }
        return map;
    }

    /** \n is a new line, \s a space kept at an end, \\ a backslash. */
    private static String unescape(String s) {
        if (s.indexOf('\\') < 0) return s;
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                b.append(n == 'n' ? '\n' : n == 's' ? ' ' : n == 't' ? '\t' : n);
            } else {
                b.append(ch);
            }
        }
        return b.toString();
    }
}
