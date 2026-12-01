package com.ff6recomp;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A read-only index of the image streams in Atma Weapon 2026.2.2. */
final class AtmaPreviews {
    private static final String STORE = "atma-previews-2026.2.2.bin";
    static final long MAX_INSTALLER_SIZE = 80L << 20;

    private static final class Picture {
        final int position, size;
        final String ranges;

        Picture(int position, int size, String ranges) {
            this.position = position;
            this.size = size;
            this.ranges = ranges;
        }
    }

    private final Map<String, Long> sources = new LinkedHashMap<>();
    private final Map<String, Picture> images = new LinkedHashMap<>();
    private final Map<String, List<String>> options = new LinkedHashMap<>();
    private final File store;
    private int length;

    AtmaPreviews(Context context) {
        store = new File(context.getFilesDir(), STORE);
        for (String[] row : AtmaPresets.read(context, "atma_previews.tsv")) {
            switch (row[0]) {
                case "src":
                    sources.put(row[1], Long.parseLong(row[2]));
                    break;
                case "img":
                    int size = Integer.parseInt(row[2]);
                    images.put(row[1], new Picture(length, size, row[3]));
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

    boolean ready() {
        return length > 0 && store.isFile() && store.length() == length;
    }

    /** Decode one image from the local preview cache. */
    Bitmap bitmap(String name) throws IOException {
        Picture picture = images.get(name);
        if (picture == null || !ready()) return null;
        byte[] bytes = new byte[picture.size];
        try (RandomAccessFile input = new RandomAccessFile(store, "r")) {
            input.seek(picture.position);
            input.readFully(bytes);
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 1600) {
            options.inSampleSize *= 2;
        }
        options.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }

    /**
     * The source is the unmodified installer or its MSI. Verify it before using any offsets.
     * Each indexed stream starts after the MSI header, including inside the bootstrapper.
     * Only the indexed images are kept.
     */
    void install(File source, ModsPrep.Progress progress) throws IOException {
        if (source.length() > MAX_INSTALLER_SIZE) throw new IOException("That installer is too large.");
        progress.step("Checking the Atma Weapon installer…");
        Long base = sources.get(sha256(source, progress));
        if (base == null) throw new IOException("Visual previews require the Atma Weapon 2026.2.2 installer.");
        progress.step("Importing original and modded images…");
        File temp = File.createTempFile("atma-previews-", ".tmp", store.getParentFile());
        byte[] buffer = new byte[64 * 1024];
        try {
            try (RandomAccessFile input = new RandomAccessFile(source, "r");
                 OutputStream output = Files.newOutputStream(temp.toPath())) {
                for (Picture picture : images.values()) {
                    progress.check();
                    for (String range : picture.ranges.split(",")) {
                        int separator = range.indexOf(':');
                        input.seek(base + Long.parseLong(range.substring(0, separator)));
                        int remaining = Integer.parseInt(range.substring(separator + 1));
                        while (remaining > 0) {
                            int count = Math.min(remaining, buffer.length);
                            input.readFully(buffer, 0, count);
                            output.write(buffer, 0, count);
                            remaining -= count;
                        }
                    }
                }
            }
            if (temp.length() != length) throw new IOException("The preview index has an invalid image length.");
            progress.check();
            Files.move(temp.toPath(), store.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            temp.delete();
        }
    }

    private static String sha256(File source, ModsPrep.Progress progress) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        try (InputStream input = Files.newInputStream(source.toPath())) {
            byte[] buffer = new byte[64 * 1024];
            for (int count; (count = input.read(buffer)) != -1; ) {
                progress.check();
                digest.update(buffer, 0, count);
            }
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) {
            hex.append(Character.forDigit((b >> 4) & 15, 16));
            hex.append(Character.forDigit(b & 15, 16));
        }
        return hex.toString();
    }
}
