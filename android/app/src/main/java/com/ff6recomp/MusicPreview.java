package com.ff6recomp;

import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/** Plays the selected song's Ogg stream from the game's AKB wrapper. */
final class MusicPreview {
    interface Listener {
        void update(boolean active, String message);
    }

    private static final AudioAttributes ATTRIBUTES = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();

    private record Track(File file, int offset, boolean temporary) {
        void discard() {
            if (temporary) file.delete();
        }
    }

    private final ModsActivity activity;
    private final ExecutorService io;
    private final AudioManager audio;
    // Only accessed on io, which runs preview and close requests in order.
    private File sessionCache;
    private Future<?> loading;
    private MediaPlayer player;
    private AudioFocusRequest focus;
    private Listener listener;
    private int request;

    MusicPreview(ModsActivity activity, ExecutorService io) {
        this.activity = activity;
        this.io = io;
        audio = activity.getSystemService(AudioManager.class);
    }

    /** Starts or stops the current preview. Playback state and callbacks belong to the UI thread. */
    void toggle(String song, String archive, File game, AtmaCatalog catalog, boolean temporary, Listener listener) {
        if (this.listener != null) {
            stop();
            return;
        }
        this.listener = listener;
        listener.update(true, Lang.t("Preparing preview…"));
        int id = ++request;
        ModsPrep.Progress progress = message -> activity.runOnUiThread(() -> {
            if (id == request) listener.update(true, message);
        });
        loading = io.submit(() -> {
            try {
                Track track = archive == null ? original(game, song)
                        : arrangement(catalog, archive, song, temporary, progress);
                activity.runOnUiThread(() -> prepare(id, track));
            } catch (IOException | RuntimeException error) {
                String message = error.getMessage();
                activity.runOnUiThread(() -> {
                    if (id == request) finish(message == null ? Lang.t("Could not prepare this preview.") : message);
                });
            }
        });
    }

    private Track original(File game, String song) throws IOException {
        if (game == null) throw new IOException(Lang.t("Choose your game folder to preview the original track."));
        byte[] data;
        try (ObbReader obb = new ObbReader(new File(game, "main.obb"))) {
            data = obb.read("sound/" + song + ".akb");
        }
        if (data == null) throw new IOException(Lang.t("This track was not found in main.obb."));
        int offset = oggOffset(data);
        File temporary = File.createTempFile("music-preview-", ".ogg", activity.getCacheDir());
        try (FileOutputStream out = new FileOutputStream(temporary)) {
            out.write(data, offset, data.length - offset);
        } catch (IOException error) {
            temporary.delete();
            throw error;
        }
        return new Track(temporary, 0, true);
    }

    private Track arrangement(AtmaCatalog catalog, String archive, String song, boolean temporary,
                              ModsPrep.Progress progress) throws IOException {
        if (!ModsPrep.supported(archive) || !ModsPrep.isArchive(archive))
            throw new IOException(Lang.t("This arrangement does not have a music archive."));
        if (temporary && sessionCache == null) {
            sessionCache = Files.createTempDirectory(activity.getCacheDir().toPath(), "music-preview-").toFile();
        }
        File cached = temporary ? new File(sessionCache, archive) : null;
        File local;
        if (cached != null && cached.isFile()) {
            local = cached;
        } else if (AtmaDownloads.pending(activity, catalog, Collections.singleton(archive), progress).isEmpty()) {
            local = ModsPrep.local(activity, archive);
        } else {
            progress.step(Lang.t("Downloading this arrangement…"));
            if (cached == null) {
                AtmaDownloads.download(activity, catalog, archive, progress);
                local = ModsPrep.local(activity, archive);
            } else {
                AtmaDownloads.downloadTo(catalog, archive, cached, progress);
                local = cached;
            }
        }
        if (local == null) throw new IOException(Lang.t("The arrangement file is unavailable."));
        progress.step(Lang.t("Preparing music…"));
        File folder = temporary ? ModsPrep.extract(new File(sessionCache, "extracted"), local, progress)
                : ModsPrep.extract(activity, local, progress);
        File track = new File(folder, "obb/sound/" + song + ".akb");
        if (!track.isFile()) track = musicFile(folder, song);
        if (!track.isFile()) throw new IOException(Lang.t("This arrangement has no audio file for the song."));
        try (RandomAccessFile input = new RandomAccessFile(track, "r")) {
            byte[] header = new byte[(int) Math.min(input.length(), 65536)];
            input.readFully(header);
            return new Track(track, oggOffset(header), false);
        }
    }

    private static File musicFile(File folder, String song) {
        for (String part : new String[] {"obb", "sound", song + ".akb"}) {
            File[] matches = folder.listFiles((dir, name) -> name.equalsIgnoreCase(part));
            folder = matches == null || matches.length == 0 ? new File(folder, part) : matches[0];
        }
        return folder;
    }

    private static int oggOffset(byte[] data) throws IOException {
        // The AKB header precedes a complete Ogg stream. Find its beginning-of-stream page.
        for (int i = 0, limit = Math.min(data.length, 65536); i + 27 <= limit; i++) {
            if (data[i] == 'O' && data[i + 1] == 'g' && data[i + 2] == 'g' && data[i + 3] == 'S'
                    && data[i + 4] == 0 && (data[i + 5] & 2) != 0) return i;
        }
        throw new IOException(Lang.t("This track has no playable Ogg audio."));
    }

    private void prepare(int id, Track track) {
        try {
            if (id != request) return;
            loading = null;
            player = new MediaPlayer();
            player.setAudioAttributes(ATTRIBUTES);
            player.setOnPreparedListener(p -> {
                if (player == p) start(id);
            });
            player.setOnCompletionListener(p -> {
                if (player == p) stop();
            });
            player.setOnErrorListener((p, what, extra) -> {
                if (player == p) finish(Lang.t("Could not play this track."));
                return true;
            });
            try (FileInputStream input = new FileInputStream(track.file())) {
                player.setDataSource(input.getFD(), track.offset(), track.file().length() - track.offset());
            }
            player.prepareAsync();
        } catch (IOException | RuntimeException error) {
            finish(Lang.t("Could not play this track."));
        } finally {
            track.discard();
        }
    }

    private void start(int id) {
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(ATTRIBUTES)
                .setOnAudioFocusChangeListener(change -> {
                    if (id == request && change < 0) stop();
                }).build();
        try {
            if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                finish(Lang.t("Audio is unavailable. Try Preview again."));
                return;
            }
            player.start();
            listener.update(true, Lang.t("Playing preview"));
        } catch (RuntimeException error) {
            finish(Lang.t("Could not play this track."));
        }
    }

    void stop() {
        finish("");
    }

    /** On confirmation, retain only the downloaded archive for the choice that was saved. */
    void closeSession(String selectedArchive) {
        stop();
        if (io.isShutdown()) return;
        io.execute(() -> {
            String error = null;
            try {
                if (sessionCache != null && selectedArchive != null) keepDownload(selectedArchive);
            } catch (IOException e) {
                error = Lang.t("Could not keep the preview download. Use To download to get the selected track.");
            } finally {
                if (sessionCache != null) {
                    ModsPrep.deleteTree(sessionCache);
                    sessionCache = null;
                }
            }
            String message = error;
            activity.runOnUiThread(() -> activity.musicPreviewClosed(message));
        });
    }

    private void keepDownload(String archive) throws IOException {
        File cached = new File(sessionCache, archive);
        if (!cached.isFile()) return;
        File existing = ModsPrep.local(activity, archive);
        if (existing != null) {
            try {
                AtmaDownloads.validate(existing, archive);
                return;
            } catch (IOException damaged) {
                // The validated preview can replace the damaged copy if the user chose it.
            }
        }
        try (FileInputStream input = new FileInputStream(cached)) {
            AtmaDownloads.save(activity, archive, input, cached.length(), archive, message -> {});
        }
    }

    private void finish(String message) {
        request++;
        if (loading != null) {
            loading.cancel(true);
            loading = null;
        }
        if (player != null) {
            player.release();
            player = null;
        }
        if (focus != null) {
            audio.abandonAudioFocusRequest(focus);
            focus = null;
        }
        Listener stopped = listener;
        listener = null;
        if (stopped != null) stopped.update(false, message);
    }
}
