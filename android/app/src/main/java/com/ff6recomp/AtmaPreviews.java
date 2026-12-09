package com.ff6recomp;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.system.ErrnoException;
import android.system.Os;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Atma Weapon 2026.2.2's preview pictures, which the APK carries: assets/atma/previews.bin
 * (made from the release by tools/prepare_atma_previews.py and stored uncompressed, so each
 * picture is read in place) with its index, assets/atma_previews.tsv (each picture's name and
 * size, in store order, and the pictures of each choice).
 */
final class AtmaPreviews {
    static final String ASSET = "atma/previews.bin";
    /** Where pictures imported from the release went before the APK carried them. */
    private static final String IMPORTED = "atma-previews-2026.2.2.bin";

    private static final class Picture {
        final int position, size;

        Picture(int position, int size) {
            this.position = position;
            this.size = size;
        }
    }

    private final Map<String, Picture> images = new LinkedHashMap<>();
    private final Map<String, List<String>> options = new LinkedHashMap<>();
    private final Context context;
    private int length;
    private volatile Boolean ready;

    AtmaPreviews(Context context) {
        this.context = context.getApplicationContext();
        for (String[] row : AtmaPresets.read(context, "atma_previews.tsv")) {
            switch (row[0]) {
                case "img":
                    int size = Integer.parseInt(row[2]);
                    images.put(row[1], new Picture(length, size));
                    length += size;
                    break;
                case "option":
                    options.put(row[1] + "=" + row[2], Arrays.asList(row).subList(3, row.length));
                    break;
            }
        }
    }

    List<String> pictures(String option, String value) {
        return options.getOrDefault(option + "=" + value, java.util.Collections.emptyList());
    }

    /** The APK's pictures are there and match the index. */
    boolean ready() {
        Boolean known = ready;
        if (known == null) {
            try (AssetFileDescriptor fd = context.getAssets().openFd(ASSET)) {
                known = length > 0 && fd.getLength() == length;
            } catch (IOException e) {
                known = false;
            }
            ready = known;
            if (known) new File(context.getFilesDir(), IMPORTED).delete();   // an imported copy is not needed now
        }
        return known;
    }

    /** Decode one picture. */
    Bitmap bitmap(String name) throws IOException {
        return bitmap(name, 1600);
    }

    /** Decode one picture, halved until its longer side is at most limit (a list's thumbnails). */
    Bitmap bitmap(String name, int limit) throws IOException {
        Picture picture = images.get(name);
        if (picture == null || !ready()) return null;
        byte[] bytes = new byte[picture.size];
        try (AssetFileDescriptor fd = context.getAssets().openFd(ASSET)) {
            FileDescriptor apk = fd.getFileDescriptor();
            long at = fd.getStartOffset() + picture.position;
            for (int done = 0; done < bytes.length; ) {
                int count = Os.pread(apk, bytes, done, bytes.length - done, at + done);
                if (count <= 0) throw new IOException("The preview pictures are cut short.");
                done += count;
            }
        } catch (ErrnoException e) {
            throw new IOException("Could not read a preview picture: " + e.getMessage(), e);
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > limit) {
            options.inSampleSize *= 2;
        }
        options.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }
}
