package com.ff6recomp;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Finds and verifies the player's Steam "Final Fantasy 6" folder. */
final class GameFiles {
    /** FF6.exe of the 2015 Steam release (app 382900), the build the recompiler is pinned to. */
    static final String FF6_EXE_SHA1 = "235bc6bfaa4950c3fb2e8c1ab70509fd6258e359";
    private static final String STARTUP_FONT = "obb/font/Arial-Bold.ttf";

    static final class Result {
        boolean exeFound, obbFound, fontFound, exeMatches, msvcpFound, ftglFound;
        long obbSize;
        String exeSha1 = "";
        String error;
        /** A folder directly inside the chosen one that has FF6.exe (the player picked its parent). */
        String gameSubfolder;

        /** Why a folder cannot be used and what to do about it, in a sentence or two. */
        String advice() {
            if (error != null) return Lang.t("Could not read that folder. Choose it again.");
            if (!exeFound && gameSubfolder != null) return Lang.f("The game is one folder deeper, in \"%s\". Press Choose "
                    + "game folder again and open that folder.", gameSubfolder);
            if (!exeFound) return Lang.t("This is not the game folder: FF6.exe is not in it. Choose the folder you copied "
                    + "from Steam, the one with FF6.exe inside.");
            if (!exeMatches) return Lang.t("This FF6.exe is a different version. AtmaRecomp needs the 2015 Steam release, "
                    + "not the Pixel Remaster.");
            StringBuilder missing = new StringBuilder();
            if (!obbFound || obbSize == 0) missing.append(", main.obb");
            if (!msvcpFound) missing.append(", msvcp120.dll");
            if (!ftglFound) missing.append(", ftgl.dll");
            if (!fontFound) missing.append(", ").append(Lang.t("the obb/font folder"));
            return Lang.f("Some of the game's files are missing or empty (%s). Copy the whole folder from Steam again.",
                    missing.substring(2));
        }

        String describe() {
            if (error != null) return Lang.f("Error: %s", error);
            StringBuilder s = new StringBuilder();
            if (!exeFound) s.append("FF6.exe: ").append(Lang.t("not found in this folder")).append('\n');
            else if (exeMatches) s.append("FF6.exe: ").append(Lang.t("verified (2015 Steam release)")).append('\n');
            else s.append("FF6.exe: ").append(Lang.f("unsupported version (SHA-1 %s)", exeSha1)).append('\n');
            if (!obbFound) s.append("main.obb: ").append(Lang.t("not found")).append('\n');
            else if (obbSize == 0) s.append("main.obb: ").append(Lang.t("empty. Copy it again from Steam.")).append('\n');
            else s.append("main.obb: ").append(String.format(Locale.US, Lang.t("found (%,d MB)"), obbSize >> 20)).append('\n');
            if (!msvcpFound) s.append("msvcp120.dll: ").append(Lang.t("not found")).append('\n');
            if (!ftglFound) s.append("ftgl.dll: ").append(Lang.t("not found")).append('\n');
            if (!fontFound) s.append(STARTUP_FONT).append(": ").append(Lang.t("missing or unreadable. Copy the whole Steam folder."));
            return s.toString().trim();
        }

        boolean ok() {
            return error == null && exeFound && exeMatches && obbFound && obbSize > 0
                    && msvcpFound && ftglFound && fontFound;
        }
    }

    private GameFiles() {}

    /** A folder picked with the system file picker (ACTION_OPEN_DOCUMENT_TREE). */
    static Result checkTree(ContentResolver cr, Uri tree) {
        Result r = new Result();
        String root = DocumentsContract.getTreeDocumentId(tree);
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, root);
        String[] cols = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE};
        String exeId = null;
        java.util.Map<String, String> folders = new java.util.LinkedHashMap<>();    // id -> name
        try (Cursor c = cr.query(children, cols, null, null, null)) {
            while (c != null && c.moveToNext()) {
                String name = c.getString(1);
                boolean dir = DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(2));
                if (dir && folders.size() < 40) folders.put(c.getString(0), name);
                if (name.equalsIgnoreCase("FF6.exe") && !dir) { r.exeFound = true; exeId = c.getString(0); }
                else if (name.equalsIgnoreCase("main.obb") && !dir) { r.obbFound = true; r.obbSize = c.getLong(3); }
                else if (name.equalsIgnoreCase("msvcp120.dll") && !dir) r.msvcpFound = true;
                else if (name.equalsIgnoreCase("ftgl.dll") && !dir) r.ftglFound = true;
            }
            if (exeId == null) r.gameSubfolder = subfolderWithExe(cr, tree, folders);
            if (exeId != null) {
                try (InputStream in = cr.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, exeId))) {
                    r.exeSha1 = sha1(in);
                }
                r.exeMatches = FF6_EXE_SHA1.equals(r.exeSha1);
            }
        } catch (Exception e) {
            r.error = e.getMessage();
        }
        // The primary internal-storage provider addresses children relative to the picked tree.
        // This font ships beside main.obb and the original renderer opens it directly.
        String fontId = root + (root.endsWith(":") ? "" : "/") + STARTUP_FONT;
        try (InputStream in = cr.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, fontId))) {
            r.fontFound = in != null && in.read() >= 0;
        } catch (IOException | IllegalArgumentException | SecurityException ignored) {
            // describe() identifies the missing or unreadable font.
        }
        return r;
    }

    /** The name of the first of these folders (id -> name) with FF6.exe directly in it, or null. */
    private static String subfolderWithExe(ContentResolver cr, Uri tree, java.util.Map<String, String> folders) {
        String[] cols = {DocumentsContract.Document.COLUMN_DISPLAY_NAME};
        for (java.util.Map.Entry<String, String> folder : folders.entrySet()) {
            Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder.getKey());
            try (Cursor c = cr.query(kids, cols, null, null, null)) {
                while (c != null && c.moveToNext()) if ("FF6.exe".equalsIgnoreCase(c.getString(0))) return folder.getValue();
            } catch (RuntimeException ignored) {
                // an unreadable folder is not the game's
            }
        }
        return null;
    }

    /** Developer path: the folder pushed with adb to Android/data/com.ff6recomp/files/game. */
    static Result checkDir(File dir) {
        Result r = new Result();
        File exe = new File(dir, "FF6.exe"), obb = new File(dir, "main.obb");
        r.exeFound = exe.isFile();
        r.obbFound = obb.isFile();
        r.msvcpFound = new File(dir, "msvcp120.dll").isFile();
        r.ftglFound = new File(dir, "ftgl.dll").isFile();
        r.obbSize = obb.length();
        File font = new File(dir, STARTUP_FONT);
        r.fontFound = font.isFile() && font.length() > 0;
        if (r.exeFound) {
            try (InputStream in = new FileInputStream(exe)) {
                r.exeSha1 = sha1(in);
                r.exeMatches = FF6_EXE_SHA1.equals(r.exeSha1);
            } catch (IOException e) {
                r.error = e.getMessage();
            }
        }
        return r;
    }

    static String sha1(InputStream in) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) md.update(buf, 0, n);
            StringBuilder s = new StringBuilder();
            for (byte b : md.digest()) s.append(String.format("%02x", b));
            return s.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }
}
