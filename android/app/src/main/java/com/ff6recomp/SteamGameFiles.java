package com.ff6recomp;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.Security;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import in.dragonbra.javasteam.enums.EDepotFileFlag;
import in.dragonbra.javasteam.enums.EResult;
import in.dragonbra.javasteam.steam.cdn.Client;
import in.dragonbra.javasteam.steam.cdn.Server;
import in.dragonbra.javasteam.steam.handlers.steamapps.PICSRequest;
import in.dragonbra.javasteam.steam.handlers.steamapps.SteamApps;
import in.dragonbra.javasteam.steam.handlers.steamcontent.SteamContent;
import in.dragonbra.javasteam.types.ChunkData;
import in.dragonbra.javasteam.types.DepotManifest;
import in.dragonbra.javasteam.types.FileData;
import in.dragonbra.javasteam.types.KeyValue;
import kotlinx.coroutines.GlobalScope;
import kotlinx.coroutines.future.FutureKt;

/** Verifies and stages the public Windows depot. A partial file contains only game bytes. */
final class SteamGameFiles {
    private static final int APP = SteamSession.APP_ID;
    private static final int DEPOT = 382901;
    private static final String STAGING = ".atma-steam-download";
    private static final int MAX_CHUNK_BYTES = 16 * 1024 * 1024;
    private static final Set<String> REQUIRED = Set.of("ff6.exe", "main.obb", "msvcp120.dll", "ftgl.dll",
            "obb/font/arial-bold.ttf");

    private SteamGameFiles() {}

    static String install(SteamSession session, File directory, ModsPrep.Progress progress) throws Exception {
        progress.step(Lang.t("Reading the FFVI file list from Steam…"));
        SteamApps apps = session.client.getHandler(SteamApps.class);
        SteamContent content = session.client.getHandler(SteamContent.class);
        long manifestId = manifestId(apps);
        var key = SteamSession.await(apps.getDepotDecryptionKey(DEPOT, APP).toFuture(), 30);
        if (key.getResult() != EResult.OK) throw new SteamSession.Failure(Lang.t("Steam denied access to the FFVI game files."));
        var servers = SteamSession.await(FutureKt.asCompletableFuture(
                content.getServersForSteamPipe(session.cell, 20, GlobalScope.INSTANCE)), 30).stream()
                .filter(server -> server.getProtocol() == Server.ConnectionProtocol.HTTPS
                        && !server.getUseAsProxy() && ("CDN".equals(server.getType()) || "SteamCache".equals(server.getType())))
                .collect(Collectors.toList());
        if (servers.isEmpty()) throw new SteamSession.Failure(Lang.t("Steam returned no secure download server. Try again."));
        long code = SteamSession.await(FutureKt.asCompletableFuture(
                content.getManifestRequestCode(DEPOT, APP, manifestId, "public", null, GlobalScope.INSTANCE)), 30);
        if (code == 0) throw new SteamSession.Failure(Lang.t("Steam did not authorize the FFVI manifest."));
        prepareDepotCrypto();
        Client cdn = new Client(session.client);
        try {
            return install(directory, new Depot(cdn, servers, key.getDepotKey()), manifestId, code, progress);
        } finally {
            Arrays.fill(key.getDepotKey(), (byte) 0);
        }
    }

    private static long manifestId(SteamApps apps) throws Exception {
        var tokens = SteamSession.await(apps.picsGetAccessTokens(APP, null).toFuture(), 30);
        var request = new PICSRequest(APP, tokens.getAppTokens().getOrDefault(APP, 0L));
        var results = SteamSession.await(apps.picsGetProductInfo(List.of(request), List.of()).toFuture(), 30);
        for (var response : results.getResults()) {
            var app = response.getApps().get(APP);
            if (app == null) continue;
            KeyValue branch = app.getKeyValues().get("depots").get(String.valueOf(DEPOT)).get("manifests").get("public");
            String id = branch.get("gid").getValue();
            if (id == null) id = branch.getValue();
            if (id != null) return Long.parseUnsignedLong(id);
        }
        throw new SteamSession.Failure(Lang.t("Steam did not return the public FFVI depot."));
    }

    private static synchronized void prepareDepotCrypto() {
        // JavaSteam explicitly requests its bundled BC provider. Android's provider has the same name.
        if (!(Security.getProvider("BC") instanceof org.bouncycastle.jce.provider.BouncyCastleProvider)) {
            Security.removeProvider("BC");
            Security.addProvider(new org.bouncycastle.jce.provider.BouncyCastleProvider());
        }
    }

    private record Entry(FileData data, File target, File partial) {}

    private static String install(File directory, Depot depot, long manifestId, long code, ModsPrep.Progress progress)
            throws Exception {
        DepotManifest manifest = depot.retry(server -> SteamSession.await(
                depot.cdn.downloadManifestFuture(DEPOT, manifestId, code, server, depot.key), 45));
        if (manifest.getFilenamesEncrypted() && !manifest.decryptFilenames(depot.key)) {
            throw new SteamSession.Failure(Lang.t("Could not read the FFVI depot filenames."));
        }
        File root = directory.getCanonicalFile();
        List<Entry> entries = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (FileData data : manifest.getFiles()) {
            if (data.getFlags().contains(EDepotFileFlag.Directory)) continue;
            if (data.getFlags().contains(EDepotFileFlag.Symlink)) throw new SteamSession.Failure(Lang.t("Unexpected depot symlink."));
            String name = data.getFileName().replace('\\', '/');
            String key = name.toLowerCase(Locale.ROOT);
            if (key.equals("userdata") || key.startsWith("userdata/")) continue;
            if (!names.add(key) || key.equals(STAGING) || key.startsWith(STAGING + "/")) {
                throw new SteamSession.Failure(Lang.t("Unexpected duplicate or reserved depot path."));
            }
            if (key.equals("ff6.exe")) {
                if (!hex(data.getFileHash()).equals(GameFiles.FF6_EXE_SHA1))
                    throw new SteamSession.Failure(Lang.t("Steam's FF6.exe does not match the build AtmaRecomp supports."));
                name = "FF6.exe";
            }
            entries.add(new Entry(data, safe(root, name), safe(root, STAGING + "/" + name)));
        }
        if (!names.containsAll(REQUIRED)) throw new SteamSession.Failure(Lang.t("The Steam depot is missing files AtmaRecomp needs."));
        long total = entries.stream().mapToLong(entry -> entry.data().getTotalSize()).sum();
        long done = 0;
        int repaired = 0;
        for (Entry entry : entries) {
            progress.check();
            progress.transfer(Lang.t("Verifying FFVI files"), done, total);
            if (!matches(entry.target(), entry.data())) {
                transfer(depot, entry, done, total, progress);
                repaired++;
            }
            done += entry.data().getTotalSize();
        }
        return repaired == 0 ? Lang.t("All FFVI files match Steam.") : Lang.f("Verified FFVI files. Downloaded or repaired %d.", repaired);
    }

    static File safe(File root, String relative) throws IOException {
        for (String part : relative.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..") || part.indexOf(':') >= 0
                    || part.indexOf('\\') >= 0 || part.indexOf('\0') >= 0) throw new SteamSession.Failure(Lang.t("Invalid depot path."));
        }
        File path = new File(root, relative);
        if (!path.getCanonicalFile().equals(path)) throw new SteamSession.Failure(Lang.t("A game path points outside its expected location."));
        return path;
    }

    private static boolean matches(File file, FileData data) throws IOException {
        if (!file.isFile() || file.length() != data.getTotalSize()) return false;
        try (FileInputStream in = new FileInputStream(file)) {
            return hex(data.getFileHash()).equals(GameFiles.sha1(in));
        }
    }

    private static void transfer(Depot depot, Entry entry, long done, long total, ModsPrep.Progress progress)
            throws Exception {
        File part = entry.partial(), target = entry.target();
        Files.createDirectories(part.getParentFile().toPath());
        Files.createDirectories(target.getParentFile().toPath());
        List<ChunkData> chunks = new ArrayList<>(entry.data().getChunks());
        chunks.sort(Comparator.comparingLong(ChunkData::getOffset));
        long size = entry.data().getTotalSize(), offset = 0;
        MessageDigest sha = MessageDigest.getInstance("SHA-1");
        try (RandomAccessFile output = new RandomAccessFile(part, "rw");
             RandomAccessFile existing = target.isFile() ? new RandomAccessFile(target, "r") : null) {
            for (ChunkData chunk : chunks) {
                progress.check();
                int count = chunk.getUncompressedLength(), bufferSize = Math.max(count, chunk.getCompressedLength());
                if (chunk.getOffset() != offset || count <= 0 || count > size - offset || bufferSize > MAX_CHUNK_BYTES) {
                    throw new SteamSession.Failure(Lang.t("Steam returned an invalid file range."));
                }
                byte[] buffer = new byte[bufferSize];
                if (!readVerified(output, chunk, buffer, sha)) {
                    if (!readVerified(existing, chunk, buffer, sha)) {
                        if (part.getUsableSpace() < count && output.length() < offset + count)
                            throw new SteamSession.Failure(Lang.t("Free up storage to continue the Steam download."));
                        int length = depot.retry(server -> SteamSession.await(
                                depot.cdn.downloadDepotChunkFuture(DEPOT, chunk, server, buffer, depot.key), 45));
                        if (length != count || !verified(chunk, buffer, sha))
                            throw new SteamSession.Failure(Lang.t("A Steam download chunk failed its integrity check."));
                    }
                    output.seek(offset);
                    output.write(buffer, 0, count);
                }
                offset += count;
                progress.transfer(Lang.t("Verifying and downloading FFVI"), done + offset, total);
            }
            if (offset != size) throw new SteamSession.Failure(Lang.t("Steam's file list is incomplete."));
            output.setLength(size);
            output.getFD().sync();
        }
        if (!matches(part, entry.data())) throw new SteamSession.Failure(Lang.t("A downloaded file failed its Steam checksum."));
        progress.check();
        Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static boolean readVerified(RandomAccessFile file, ChunkData chunk, byte[] buffer, MessageDigest sha)
            throws IOException {
        if (file == null || file.length() - chunk.getOffset() < chunk.getUncompressedLength()) return false;
        file.seek(chunk.getOffset());
        file.readFully(buffer, 0, chunk.getUncompressedLength());
        return verified(chunk, buffer, sha);
    }

    private static boolean verified(ChunkData chunk, byte[] buffer, MessageDigest sha) {
        sha.update(buffer, 0, chunk.getUncompressedLength());
        return MessageDigest.isEqual(sha.digest(), chunk.getChunkID());
    }

    private static String hex(byte[] hash) {
        StringBuilder hex = new StringBuilder(hash.length * 2);
        for (byte value : hash) hex.append(Character.forDigit((value & 255) >>> 4, 16)).append(Character.forDigit(value & 15, 16));
        return hex.toString();
    }

    private interface Fetch<T> { T get(Server server) throws Exception; }

    private static final class Depot {
        final Client cdn;
        final List<Server> servers;
        final byte[] key;
        private int next;

        Depot(Client cdn, List<Server> servers, byte[] key) {
            this.cdn = cdn;
            this.servers = servers;
            this.key = key;
        }

        <T> T retry(Fetch<T> fetch) throws Exception {
            for (int retry = 0; ; retry++) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                try {
                    return fetch.get(servers.get(next));
                } catch (InterruptedException interrupted) {
                    throw interrupted;
                } catch (Exception failure) {
                    next = (next + 1) % servers.size();
                    if (retry == 3) throw new SteamSession.Failure(Lang.t("Steam's download server did not complete the request. Try again."));
                    Thread.sleep(500L << retry);
                }
            }
        }
    }
}
