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

/** Finds and verifies the player's Steam "Final Fantasy 6" folder. */
final class GameFiles {
    /** FF6.exe of the 2015 Steam release (app 382900), the build the recompiler is pinned to. */
    static final String FF6_EXE_SHA1 = "235bc6bfaa4950c3fb2e8c1ab70509fd6258e359";

    static final class Result {
        boolean exeFound, obbFound, looseObbDir, exeMatches, msvcpFound, ftglFound;
        long obbSize;
        String exeSha1 = "";
        String error;

        String describe() {
            if (error != null) return "Error: " + error;
            StringBuilder s = new StringBuilder();
            if (!exeFound) s.append("FF6.exe: not found in this folder\n");
            else if (exeMatches) s.append("FF6.exe: verified (2015 Steam release)\n");
            else s.append("FF6.exe: unsupported version (SHA-1 ").append(exeSha1).append(")\n");
            s.append(obbFound ? String.format("main.obb: found (%,d MB)\n", obbSize >> 20) : "main.obb: not found\n");
            if (!msvcpFound) s.append("msvcp120.dll: not found\n");
            if (!ftglFound) s.append("ftgl.dll: not found\n");
            s.append(looseObbDir ? "obb/ folder: found" : "obb/ folder: not found");
            return s.toString();
        }

        boolean ok() {
            return error == null && exeFound && exeMatches && obbFound && msvcpFound && ftglFound;
        }
    }

    private GameFiles() {}

    /** A folder picked with the system file picker (ACTION_OPEN_DOCUMENT_TREE). */
    static Result checkTree(ContentResolver cr, Uri tree) {
        Result r = new Result();
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        String[] cols = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE};
        String exeId = null;
        try (Cursor c = cr.query(children, cols, null, null, null)) {
            while (c != null && c.moveToNext()) {
                String name = c.getString(1);
                boolean dir = DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(2));
                if (name.equalsIgnoreCase("FF6.exe") && !dir) { r.exeFound = true; exeId = c.getString(0); }
                else if (name.equalsIgnoreCase("main.obb") && !dir) { r.obbFound = true; r.obbSize = c.getLong(3); }
                else if (name.equalsIgnoreCase("msvcp120.dll") && !dir) r.msvcpFound = true;
                else if (name.equalsIgnoreCase("ftgl.dll") && !dir) r.ftglFound = true;
                else if (name.equalsIgnoreCase("obb") && dir) r.looseObbDir = true;
            }
            if (exeId != null) {
                try (InputStream in = cr.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, exeId))) {
                    r.exeSha1 = sha1(in);
                }
                r.exeMatches = FF6_EXE_SHA1.equals(r.exeSha1);
            }
        } catch (Exception e) {
            r.error = e.getMessage();
        }
        return r;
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
        r.looseObbDir = new File(dir, "obb").isDirectory();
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
