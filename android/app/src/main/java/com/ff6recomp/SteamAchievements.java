package com.ff6recomp;

import android.content.Context;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;

import in.dragonbra.javasteam.base.ClientMsgProtobuf;
import in.dragonbra.javasteam.enums.EMsg;
import in.dragonbra.javasteam.enums.EResult;
import in.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserver.CMsgClientGamesPlayed;
import in.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserverUserstats.CMsgClientGetUserStats;
import in.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserverUserstats.CMsgClientStoreUserStats2;
import in.dragonbra.javasteam.steam.handlers.steamuserstats.callback.UserStatsCallback;
import in.dragonbra.javasteam.types.AsyncJobSingle;
import in.dragonbra.javasteam.types.KeyValue;

/** Reports only named achievements recorded by the game's Steam interface. */
final class SteamAchievements {
    private static final int APP = SteamSession.APP_ID;
    private record Bit(int stat, int mask) {}
    record Status(File folder, int unlocked, int total) {}

    private SteamAchievements() {}

    static Status sync(Context context, SteamSession session) throws Exception {
        long account = session.client.getSteamID().convertToUInt64();
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(Long.toUnsignedString(account).getBytes(StandardCharsets.US_ASCII));
        String key = android.util.Base64.encodeToString(digest, android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP);
        File folder = new File(context.getFilesDir(), "steam-achievements/" + key);
        File waiting = new File(folder, "pending"), saved = new File(folder, "unlocked");
        Files.createDirectories(waiting.toPath());
        Files.createDirectories(saved.toPath());
        UserStatsCallback stats = read(session, account);
        boolean presence = stats.getResult() != EResult.OK;
        if (presence) setPlaying(session, true);
        try {
            if (presence) {
                Thread.sleep(1500);
                stats = read(session, account);
            }
            Map<String, Bit> schema = schema(stats.getSchemaKeyValues());
            if (stats.getResult() != EResult.OK || schema.isEmpty()) {
                throw new SteamSession.Failure("Steam did not provide this game's achievements. Try again later.");
            }
            Map<Integer, Integer> values = values(stats), changed = new HashMap<>();
            for (var entry : schema.entrySet()) {
                if (!new File(waiting, entry.getKey()).isFile()) continue;
                Bit bit = entry.getValue();
                int old = changed.getOrDefault(bit.stat(), values.getOrDefault(bit.stat(), 0));
                if ((old & bit.mask()) == 0) changed.put(bit.stat(), old | bit.mask());
            }
            if (!changed.isEmpty()) {
                var message = new ClientMsgProtobuf<CMsgClientStoreUserStats2.Builder>(CMsgClientStoreUserStats2.class, EMsg.ClientStoreUserStats2);
                message.getBody().setGameId(APP).setSettorSteamId(account).setSetteeSteamId(account)
                        .setCrcStats(stats.getCrcStats()).setExplicitReset(false);
                changed.forEach((stat, value) -> message.getBody().addStats(CMsgClientStoreUserStats2.Stats.newBuilder()
                        .setStatId(stat).setStatValue(value)));
                session.client.send(message);
                for (int i = 0; i < 3; i++) {
                    Thread.sleep(1200);
                    var checked = read(session, account);
                    if (checked.getResult() != EResult.OK) continue;
                    values = values(checked);
                    boolean confirmed = true;
                    for (var change : changed.entrySet()) {
                        if ((values.getOrDefault(change.getKey(), 0) & change.getValue()) != change.getValue()) confirmed = false;
                    }
                    if (confirmed) break;
                }
            }
            int unlocked = 0;
            boolean pending = false;
            for (var entry : schema.entrySet()) {
                Bit bit = entry.getValue();
                File event = new File(waiting, entry.getKey());
                if ((values.getOrDefault(bit.stat(), 0) & bit.mask()) != 0) {
                    unlocked++;
                    Files.write(new File(saved, entry.getKey()).toPath(), new byte[0]);
                    Files.deleteIfExists(event.toPath());
                } else if (event.isFile()) {
                    pending = true;
                }
            }
            if (pending) throw new SteamSession.Failure("Some unlocks are still waiting for Steam. Press Sync achievements to retry.");
            return new Status(folder, unlocked, schema.size());
        } finally {
            if (presence) setPlaying(session, false);
        }
    }

    private static UserStatsCallback read(SteamSession session, long account) throws Exception {
        var request = new ClientMsgProtobuf<CMsgClientGetUserStats.Builder>(CMsgClientGetUserStats.class, EMsg.ClientGetUserStats);
        var job = session.client.getNextJobID();
        request.setSourceJobID(job);
        request.getBody().setGameId(APP).setSteamIdForUser(account).setCrcStats(0).setSchemaLocalVersion(-1);
        var pending = new AsyncJobSingle<UserStatsCallback>(session.client, job);
        session.client.send(request);
        return SteamSession.await(pending.toFuture(), 15);
    }

    private static void setPlaying(SteamSession session, boolean playing) {
        var message = new ClientMsgProtobuf<CMsgClientGamesPlayed.Builder>(CMsgClientGamesPlayed.class, EMsg.ClientGamesPlayedWithDataBlob);
        if (playing) message.getBody().addGamesPlayed(CMsgClientGamesPlayed.GamePlayed.newBuilder().setGameId(APP));
        session.client.send(message);
    }

    private static Map<Integer, Integer> values(UserStatsCallback stats) {
        Map<Integer, Integer> values = new HashMap<>();
        for (var stat : stats.getStats()) values.put(stat.getStatId(), stat.getStatValue());
        return values;
    }

    private static Map<String, Bit> schema(KeyValue root) {
        Map<String, Bit> entries = new HashMap<>();
        KeyValue stats = findStats(root, 3);
        if (stats == null) return entries;
        for (KeyValue row : stats.getChildren()) {
            for (KeyValue value : row.get("bits").getChildren()) {
                String name = value.get("name").getValue();
                if (name == null || !name.matches("[A-Za-z0-9_]{1,128}")) continue;
                try {
                    int bit = Integer.parseInt(value.getName());
                    if (bit >= 0 && bit < 32) entries.put(name, new Bit(Integer.parseInt(row.getName()), 1 << bit));
                } catch (NumberFormatException ignored) { }
            }
        }
        return entries;
    }

    private static KeyValue findStats(KeyValue key, int depth) {
        if (key == null) return null;
        if ("stats".equalsIgnoreCase(key.getName())) return key;
        if (depth > 0) for (KeyValue child : key.getChildren()) {
            KeyValue stats = findStats(child, depth - 1);
            if (stats != null) return stats;
        }
        return null;
    }
}
