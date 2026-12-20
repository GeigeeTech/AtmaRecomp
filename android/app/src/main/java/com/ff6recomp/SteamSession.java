package com.ff6recomp;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

import in.dragonbra.javasteam.enums.EResult;
import in.dragonbra.javasteam.networking.steam3.ProtocolTypes;
import in.dragonbra.javasteam.steam.authentication.AuthPollResult;
import in.dragonbra.javasteam.steam.authentication.AuthSessionDetails;
import in.dragonbra.javasteam.steam.authentication.QrAuthSession;
import in.dragonbra.javasteam.steam.discovery.MemoryServerListProvider;
import in.dragonbra.javasteam.steam.handlers.steamapps.SteamApps;
import in.dragonbra.javasteam.steam.handlers.steamuser.LogOnDetails;
import in.dragonbra.javasteam.steam.handlers.steamuser.SteamUser;
import in.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOffCallback;
import in.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOnCallback;
import in.dragonbra.javasteam.steam.steamclient.SteamClient;
import in.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackManager;
import in.dragonbra.javasteam.steam.steamclient.callbacks.ConnectedCallback;
import in.dragonbra.javasteam.steam.steamclient.callbacks.DisconnectedCallback;
import in.dragonbra.javasteam.steam.steamclient.configuration.SteamConfiguration;
import okhttp3.OkHttpClient;

/** An authenticated connection to Valve. The QR result is used once and never serialized. */
final class SteamSession implements AutoCloseable {
    /** A fixed, user-facing failure message that contains no response or authentication data. */
    static final class Failure extends IOException {
        Failure(String message) { super(message); }
    }
    static final int APP_ID = 382900;
    private static final SteamConfiguration CONFIG = SteamConfiguration.create(builder -> builder
            .withProtocolTypes(ProtocolTypes.WEB_SOCKET)
            .withServerListProvider(new MemoryServerListProvider())
            .withHttpClient(new OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build()));

    final SteamClient client = new SteamClient(CONFIG);
    private final SteamUser user = client.getHandler(SteamUser.class);
    private final CompletableFuture<Boolean> connected = new CompletableFuture<>();
    private final CompletableFuture<LoggedOnCallback> signedIn = new CompletableFuture<>();
    private final Thread pump;
    private volatile boolean open = true;
    int cell;

    private SteamSession(Runnable disconnected) {
        CallbackManager callbacks = new CallbackManager(client);
        callbacks.subscribe(ConnectedCallback.class, status -> connected.complete(true));
        callbacks.subscribe(LoggedOnCallback.class, signedIn::complete);
        callbacks.subscribe(LoggedOffCallback.class, status -> client.disconnect());
        callbacks.subscribe(DisconnectedCallback.class, status -> {
            open = false;
            IOException ended = new IOException(Lang.t("The connection to Steam ended. Try again."));
            connected.completeExceptionally(ended);
            signedIn.completeExceptionally(ended);
            disconnected.run();
        });
        pump = new Thread(() -> {
            while (open) callbacks.runWaitCallbacks(200L);
        }, "Steam callbacks");
        pump.setDaemon(true);
        pump.start();
    }

    static SteamSession signIn(Consumer<String> qr, Runnable disconnected) throws Exception {
        for (int attempt = 0; ; attempt++) {
            SteamSession session = new SteamSession(disconnected);
            QrAuthSession challenge;
            try {
                session.client.connect();
                await(session.connected, 15);
                AuthSessionDetails details = new AuthSessionDetails();
                details.deviceFriendlyName = "AtmaRecomp";
                details.persistentSession = false;
                challenge = await(session.client.getAuthentication().beginAuthSessionViaQR(details), 20);
            } catch (Exception failure) {
                session.close();
                if (failure instanceof InterruptedException || attempt == 2) throw failure;
                continue;
            }
            try {
                challenge.setChallengeUrlChanged(update -> qr.accept(update.getChallengeUrl()));
                qr.accept(challenge.getChallengeUrl());
                AuthPollResult approval = await(challenge.pollingWaitForResult(), 160);
                LogOnDetails logon = new LogOnDetails();
                logon.setUsername(approval.getAccountName());
                logon.setAccessToken(approval.getRefreshToken());
                logon.setShouldRememberPassword(false);
                logon.setMachineName("AtmaRecomp");     // JavaSteam would send the device's maker and model
                logon.setLoginID(new SecureRandom().nextInt(Integer.MAX_VALUE - 1) + 1);
                session.user.logOn(logon);
                LoggedOnCallback status = await(session.signedIn, 25);
                if (status.getResult() != EResult.OK) throw new Failure(Lang.t("Steam did not approve this session. Scan a new QR code."));
                session.cell = status.getCellID();
                SteamApps apps = session.client.getHandler(SteamApps.class);
                if (await(apps.getAppOwnershipTicket(APP_ID).toFuture(), 25).getResult() != EResult.OK) {
                    throw new Failure(Lang.t("Steam could not verify access to FINAL FANTASY VI (2015) for this account."));
                }
                return session;
            } catch (Exception failure) {
                session.close();
                throw failure;
            } finally {
                challenge.setChallengeUrlChanged(null);
            }
        }
    }

    boolean active() {
        return open && client.isConnected();
    }

    static <T> T await(CompletableFuture<T> result, int seconds) throws Exception {
        try {
            return result.get(seconds, TimeUnit.SECONDS);
        } catch (InterruptedException | TimeoutException stopped) {
            result.cancel(true);
            throw stopped;
        }
    }

    @Override public void close() {
        open = false;
        try {
            if (client.isConnected()) user.logOff();
        } finally {
            client.disconnect();
        }
    }
}
