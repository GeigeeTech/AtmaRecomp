package com.ff6recomp;

import android.content.Context;

import org.apache.commons.compress.archivers.sevenz.SevenZFile;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/** Saves only complete, checked mod files. Completed files are reused on the next install. */
final class AtmaDownloads {
    private static final Pattern DIF_LINE = Pattern.compile("[0-9A-Fa-f]{1,8}:\\s+[0-9A-Fa-f]{2}\\s+[0-9A-Fa-f]{2}");
    static final long MAX_PATCH_BYTES = 8L << 20;
    static final int SEVEN_Z_MEMORY_KB = 192 * 1024;

    interface Bytes {
        void transferred(long count) throws IOException;
    }

    /**
     * The selected files to download: missing ones, and copies that fail their check. Fails before
     * anything is downloaded when one of them has no download link.
     */
    static List<String> pending(Context c, AtmaCatalog catalog, Set<String> selection, ModsPrep.Progress progress)
            throws IOException {
        List<String> pending = new ArrayList<>();
        for (String file : selection) {
            progress.check();
            File local = ModsPrep.local(c, file);
            if (local != null) {
                try {
                    validate(local, file);
                    continue;
                } catch (IOException invalid) {
                    // A damaged copy is downloaded again when the catalog links it.
                    if (catalog.entry(file) == null) throw new IOException(file + " · " + invalid.getMessage(), invalid);
                }
            }
            if (catalog.entry(file) == null)
                throw new IOException(Lang.f("No download link for %s. Import the Atma catalog or add the mod file.", file));
            pending.add(file);
        }
        return pending;
    }

    static void download(Context c, AtmaCatalog catalog, String file, ModsPrep.Progress progress) throws IOException {
        File dest = destination(c, file);
        ModIntegrity.record(c, dest, downloadTo(catalog, file, dest, progress));
    }

    /** Returns the SHA-256 of what was saved to {@code dest}. */
    static String downloadTo(AtmaCatalog catalog, String file, File dest, ModsPrep.Progress progress) throws IOException {
        AtmaCatalog.Entry entry = catalog.entry(file);
        if (entry == null) throw new IOException(Lang.f("No download link for %s. Import the Atma catalog or add the mod file.", file));
        try {
            return fetch(entry, file, dest, progress);
        } catch (IOException e) {
            progress.check();
            throw new IOException(file + " · " + e.getMessage(), e);
        }
    }

    private static String fetch(AtmaCatalog.Entry entry, String file, File dest, ModsPrep.Progress progress)
            throws IOException {
        URL url = new URL(entry.url);
        // Dropbox's shared-link preview page is HTML. dl=1 serves the actual file.
        if (url.getHost().equalsIgnoreCase("www.dropbox.com") || url.getHost().equalsIgnoreCase("dropbox.com")) {
            String query = url.getQuery();
            query = query == null ? "dl=1" : query.matches("(?:.*&)?dl=[^&]*(?:&.*)?")
                    ? query.replaceFirst("(^|&)dl=[^&]*", "$1dl=1") : query + "&dl=1";
            url = new URL("https", url.getHost(), url.getPort(), url.getPath() + "?" + query);
        }
        for (int redirects = 0; redirects <= 8; redirects++) {
            progress.check();
            if (!url.getProtocol().equalsIgnoreCase("https")) throw new IOException(Lang.t("Download URLs must use HTTPS."));
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            try {
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(15000);
                conn.setRequestProperty("Accept-Encoding", "identity");
                conn.setRequestProperty("User-Agent", "AtmaRecomp");    // Android's own names the device
                int status = conn.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = conn.getHeaderField("Location");
                    if (location == null) throw new IOException(Lang.t("The host redirected without a download URL."));
                    url = new URL(url, location);
                    continue;
                }
                if (status != HttpURLConnection.HTTP_OK) throw new IOException(Lang.f("Download host returned HTTP %d.", status));
                String type = conn.getContentType();
                if (type != null && type.toLowerCase(Locale.ROOT).startsWith("text/html")) {
                    throw new IOException(Lang.t("The host sent a web page. The link may have expired."));
                }
                long size = conn.getContentLengthLong();
                try (InputStream in = conn.getInputStream()) {
                    return save(file, dest, in, size, file, progress);
                }
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException(Lang.t("Too many download redirects."));
    }

    static void save(Context c, String file, InputStream in, long size, String title, ModsPrep.Progress progress)
            throws IOException {
        if (in == null) throw new IOException(Lang.t("Choose a .7z, .zip, .ips or .dif mod file."));
        File dest = destination(c, file);
        ModIntegrity.record(c, dest, save(file, dest, in, size, title, progress));
    }

    private static File destination(Context c, String file) throws IOException {
        if (!ModsPrep.supported(file)) throw new IOException(Lang.t("Choose a .7z, .zip, .ips or .dif mod file."));
        File old = ModsPrep.local(c, file);
        File dir = ModsPrep.isArchive(file) ? ModsPrep.modsDir(c) : ModsPrep.patchesDir(c);
        return old == null ? new File(dir, file) : old;
    }

    private static String save(String file, File dest, InputStream in, long size, String title, ModsPrep.Progress progress)
            throws IOException {
        File dir = dest.getParentFile();
        long limit = ModsPrep.isArchive(file) ? Long.MAX_VALUE : MAX_PATCH_BYTES;
        File tmp = File.createTempFile(".atma-", ".part", dir);
        try {
            if (size > limit) throw new IOException(Lang.t("Patch is too large."));
            if (size > dir.getUsableSpace()) throw new IOException(Lang.t("Free up space to download this mod."));
            long[] updated = {0};
            long written = copy(in, tmp, limit, count -> {
                progress.check();
                long now = System.nanoTime();
                if (now - updated[0] < 250_000_000L) return;
                updated[0] = now;
                progress.transfer(title, count, size);
            });
            if (size >= 0 && written != size) throw new IOException(Lang.t("The download ended early. Try again."));
            validate(tmp, file);
            String sha256 = ModIntegrity.sha256(tmp);
            progress.check();
            Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return sha256;
        } finally {
            tmp.delete();
        }
    }

    static long copy(InputStream in, File to, long limit, Bytes callback) throws IOException {
        long size = 0;
        byte[] buf = new byte[64 * 1024];
        try (OutputStream out = Files.newOutputStream(to.toPath())) {
            for (int n; (n = in.read(buf)) != -1; ) {
                size += n;
                if (size > limit) throw new IOException(Lang.t("File is too large."));
                if (callback != null) callback.transferred(size);
                out.write(buf, 0, n);
            }
        }
        return size;
    }

    static void validate(File source, String file) throws IOException {
        String name = AtmaOrder.key(file);
        if (ModsPrep.isArchive(name)) {
            if (name.endsWith(".7z")) {
                try (SevenZFile archive = SevenZFile.builder().setFile(source).setMaxMemoryLimitKb(SEVEN_Z_MEMORY_KB).get()) {
                    if (!archive.getEntries().iterator().hasNext()) throw new IOException(Lang.t("The mod archive is empty."));
                }
            } else {
                try (ZipFile archive = new ZipFile(source)) {
                    if (archive.size() == 0) throw new IOException(Lang.t("The mod archive is empty."));
                }
            }
            return;
        }
        if (source.length() > MAX_PATCH_BYTES) throw new IOException(Lang.t("Patch is too large."));
        byte[] data = Files.readAllBytes(source.toPath());
        if (name.endsWith(".ips")) Ips.validate(data);
        else if (name.endsWith(".dif")) {
            String patch = new String(data, StandardCharsets.ISO_8859_1);
            for (String line : patch.split("\\r?\\n"))
                if (DIF_LINE.matcher(line.trim()).matches()) return;
            throw new IOException(Lang.t("Invalid DIF patch."));
        }
    }
}
