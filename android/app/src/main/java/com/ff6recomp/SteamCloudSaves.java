package com.ff6recomp;

import android.content.Context;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.zip.ZipInputStream;

import in.dragonbra.javasteam.enums.EResult;
import in.dragonbra.javasteam.protobufs.steamclient.Enums.ECloudStoragePersistState;
import in.dragonbra.javasteam.steam.handlers.steamcloud.FileUploadBlockDetails;
import in.dragonbra.javasteam.steam.handlers.steamcloud.HttpHeaders;
import in.dragonbra.javasteam.steam.handlers.steamcloud.SteamCloud;
import kotlinx.coroutines.GlobalScope;

/** User-directed transfer of FFVI's native RemoteStorage file. Save States remain local. */
final class SteamCloudSaves {
    private static final int APP = SteamSession.APP_ID;
    private static final String NAME = "data";
    private static final int MAX_BYTES = 512 * 1024;

    private SteamCloudSaves() {}

    static String transfer(Context context, SteamSession session, String gameDir, boolean upload) throws Exception {
        SteamCloud cloud = session.client.getHandler(SteamCloud.class);
        var listing = SteamSession.await(cloud.getAppFileListChange(APP), 30);
        byte[] remote = null;
        for (var file : listing.getFiles()) {
            if (!NAME.equals(file.getFilename()) || file.getPersistState()
                    == ECloudStoragePersistState.k_ECloudStoragePersistStateDeleted) continue;
            int i = file.getPathPrefixIndex();
            if (i >= 0 && i < listing.getPathPrefixes().size() && !listing.getPathPrefixes().get(i).isEmpty()) {
                throw new SteamSession.Failure(Lang.t("The Steam Cloud save has an unexpected path."));
            }
            remote = download(cloud, file.getShaFile());
            break;
        }

        byte[] local = SaveStates.readContainer(gameDir);
        if (upload && local == null) throw new SteamSession.Failure(Lang.t("There is no valid local FFVI save to upload."));
        if (!upload && remote == null) throw new SteamSession.Failure(Lang.t("This Steam account has no FFVI Cloud save."));
        if (Arrays.equals(local, remote)) return Lang.t("The local and Steam Cloud saves already match.");
        if (upload) {
            backup(context, "steam-", remote);
            upload(cloud, session.cell, listing.getCurrentChangeNumber(), local);
            return Lang.t("Uploaded the FFVI save to Steam Cloud.");
        }
        backup(context, "local-", local);
        SaveStates.writeContainer(gameDir, remote);
        return Lang.t("Imported the FFVI save from Steam Cloud.");
    }

    private static byte[] download(SteamCloud cloud, byte[] expected) throws Exception {
        var info = SteamSession.await(cloud.clientFileDownload(APP, NAME), 30);
        if (info.getEncrypted() || info.getRawFileSize() > MAX_BYTES || info.getFileSize() > MAX_BYTES)
            throw new SteamSession.Failure(Lang.t("Steam Cloud returned an unsupported FFVI save."));
        HttpURLConnection http = connection(info.getUseHttps(), info.getUrlHost(), info.getUrlPath(), info.getRequestHeaders());
        byte[] data;
        try {
            if (http.getResponseCode() != HttpURLConnection.HTTP_OK) throw new SteamSession.Failure(Lang.t("Could not download the Steam Cloud save."));
            try (InputStream input = http.getInputStream()) { data = read(input); }
        } finally {
            http.disconnect();
        }
        if (info.getRawFileSize() != info.getFileSize()) {
            try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(data))) {
                if (zip.getNextEntry() == null) throw new SteamSession.Failure(Lang.t("Steam Cloud returned an empty save archive."));
                data = read(zip);
            }
        }
        if (!SaveStates.validContainer(data) || !MessageDigest.isEqual(expected, sha(data)))
            throw new SteamSession.Failure(Lang.t("The Steam Cloud save failed verification."));
        return data;
    }

    private static void upload(SteamCloud cloud, int cell, long change, byte[] data) throws Exception {
        byte[] sha = sha(data);
        long clientId = new SecureRandom().nextLong() & Long.MAX_VALUE;
        long batch = SteamSession.await(cloud.beginAppUploadBatch(APP, "AtmaRecomp", List.of(NAME), List.of(), clientId, change), 30).getBatchID();
        EResult result = EResult.Fail;
        try {
            var request = SteamSession.await(cloud.beginFileUpload(APP, data.length, data.length, sha, new Date(), NAME,
                    -1, cell, false, false, null, batch, GlobalScope.INSTANCE), 30);
            boolean sent = false;
            try {
                for (var block : request.getBlockRequests()) send(block, data);
                sent = true;
            } finally {
                if (!SteamSession.await(cloud.commitFileUpload(sent, APP, sha, NAME), 30) && sent)
                    throw new SteamSession.Failure(Lang.t("Steam Cloud could not commit the upload."));
            }
            result = EResult.OK;
        } finally {
            SteamSession.await(cloud.completeAppUploadBatch(APP, batch, result), 30);
        }
    }

    private static void send(FileUploadBlockDetails block, byte[] data) throws IOException {
        int method = block.getHttpMethod();
        if (method != 3 && method != 4) throw new SteamSession.Failure(Lang.t("Steam returned an unsupported upload request."));
        byte[] body = block.getExplicitBodyData();
        if (body == null || body.length == 0) {
            long offset = block.getBlockOffset();
            int length = block.getBlockLength();
            if (offset < 0 || length < 0 || offset > data.length - length) throw new SteamSession.Failure(Lang.t("Invalid Cloud upload range."));
            body = Arrays.copyOfRange(data, (int) offset, (int) offset + length);
        }
        HttpURLConnection http = connection(block.getUseHttps(), block.getUrlHost(), block.getUrlPath(), block.getRequestHeaders());
        try {
            http.setRequestMethod(method == 4 ? "PUT" : "POST");
            http.setDoOutput(true);
            http.setFixedLengthStreamingMode(body.length);
            try (var out = http.getOutputStream()) { out.write(body); }
            int status = http.getResponseCode();
            if (status < 200 || status >= 300) throw new SteamSession.Failure(Lang.t("Steam Cloud did not accept the upload."));
        } finally {
            http.disconnect();
        }
    }

    private static HttpURLConnection connection(boolean https, String host, String path, List<HttpHeaders> headers)
            throws IOException {
        if (!https || host == null || !host.matches("[a-zA-Z0-9.-]+") || path == null || !path.startsWith("/"))
            throw new SteamSession.Failure(Lang.t("Steam Cloud did not offer a secure transfer URL."));
        var http = (HttpURLConnection) new URL("https", host, path).openConnection();
        http.setConnectTimeout(15000);
        http.setReadTimeout(20000);
        http.setInstanceFollowRedirects(false);
        http.setRequestProperty("User-Agent", "AtmaRecomp");    // Android's own names the device
        for (HttpHeaders header : headers) http.setRequestProperty(header.getName(), header.getValue());
        return http;
    }

    private static byte[] read(InputStream input) throws IOException {
        var out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = input.read(buffer)) != -1; ) {
            if (out.size() + n > MAX_BYTES) throw new SteamSession.Failure(Lang.t("The Steam Cloud save is too large."));
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    private static byte[] sha(byte[] data) throws Exception {
        return MessageDigest.getInstance("SHA-1").digest(data);
    }

    private static void backup(Context context, String prefix, byte[] data) throws IOException {
        if (data == null) return;
        File dir = new File(SaveStates.dir(context), "cloud-backups");
        Files.createDirectories(dir.toPath());
        Files.write(Files.createTempFile(dir.toPath(), prefix, ".bin"), data);
    }
}
