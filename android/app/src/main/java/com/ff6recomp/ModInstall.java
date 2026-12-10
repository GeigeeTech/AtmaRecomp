package com.ff6recomp;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Gets a mod selection ready as one timeline for one progress bar: downloading what is missing,
 * extracting the archives that changed, then the finishing touches (the patched ROM and the mod
 * profile). A process with nothing to do is left out of the count.
 */
final class ModInstall {
    enum Phase {
        DOWNLOAD(Lang.mark("Downloading mods"), 50),           // English: looked up where shown
        EXTRACT(Lang.mark("Extracting mods"), 40),
        FINISH(Lang.mark("Finishing touches"), 10);

        final String title;
        /** Share of the bar when all three run. */
        final int weight;

        Phase(String title, int weight) {
            this.title = title;
            this.weight = weight;
        }
    }

    /** One state of the bar. mod and mods are 0 in a process that does not go mod by mod. */
    record Update(String phase, int process, int processes, int percent, int mod, int mods, String detail) {}

    /**
     * Downloads what the selection is missing. With the game folder, also extracts the archives
     * and writes the mod profile, which it returns; without one, or with nothing selected,
     * returns null. cancellation is checked throughout; observer receives every change of the bar
     * on this thread.
     */
    static File run(Context context, File game, Set<String> selection, ModsPrep.Progress cancellation,
                    Consumer<Update> observer) throws IOException {
        if (selection.isEmpty()) return null;
        AtmaCatalog catalog = AtmaCatalog.load(context);
        List<String> downloads = AtmaDownloads.pending(context, catalog, selection, cancellation);
        ModsPrep.Plan plan = ModsPrep.plan(context, selection);
        boolean extract = false;
        if (game != null) for (String file : plan.archives)
            extract |= downloads.contains(file) || !ModsPrep.extracted(context, ModsPrep.local(context, file));

        List<Phase> phases = new ArrayList<>();
        if (!downloads.isEmpty()) phases.add(Phase.DOWNLOAD);
        if (extract) phases.add(Phase.EXTRACT);
        phases.add(Phase.FINISH);
        Tracker tracker = new Tracker(cancellation, observer, phases);

        if (!downloads.isEmpty()) {
            tracker.start(Phase.DOWNLOAD, Collections.nCopies(downloads.size(), 1L));
            for (int i = 0; i < downloads.size(); i++) {
                tracker.mod(i + 1, downloads.get(i));
                AtmaDownloads.download(context, catalog, downloads.get(i), tracker);
            }
        }
        File profile = null;
        if (extract) {
            // In the installer's order. Each archive counts by its size.
            List<File> archives = new ArrayList<>();
            List<Long> sizes = new ArrayList<>();
            for (String file : plan.archives) {
                File local = ModsPrep.required(context, file);
                if (ModsPrep.extracted(context, local)) continue;
                archives.add(local);
                sizes.add(Math.max(1, local.length()));
            }
            tracker.start(Phase.EXTRACT, sizes);
            for (int i = 0; i < archives.size(); i++) {
                tracker.mod(i + 1, archives.get(i).getName());
                ModsPrep.extract(context, archives.get(i), tracker);
            }
        }
        tracker.start(Phase.FINISH, Collections.emptyList());
        if (game != null) profile = ModsPrep.finish(context, game, plan, tracker);
        tracker.check();
        tracker.complete(Lang.t(game == null ? "Mod files are on this device." : "Mods ready."));
        return profile;
    }

    /** Turns each process's progress into one percentage that only goes up. */
    static final class Tracker implements ModsPrep.Progress {
        private final ModsPrep.Progress cancellation;
        private final Consumer<Update> observer;
        private final List<Phase> phases;
        private final int weight;
        private Phase phase;
        private int finishedWeight, mod, percent;
        private List<Long> sizes = Collections.emptyList();
        private long sizeTotal, sizeDone;
        private double fraction;
        private String detail = "";

        Tracker(ModsPrep.Progress cancellation, Consumer<Update> observer, List<Phase> phases) {
            this.cancellation = cancellation;
            this.observer = observer;
            this.phases = phases;
            int sum = 0;
            for (Phase p : phases) sum += p.weight;
            weight = sum;
        }

        /** Begin the next process. sizes holds each mod's share of it; empty when it does not go mod by mod. */
        void start(Phase next, List<Long> sizes) throws IOException {
            check();
            if (phase != null) finishedWeight += phase.weight;
            phase = next;
            this.sizes = sizes;
            sizeTotal = 0;
            for (long size : sizes) sizeTotal += size;
            sizeDone = 0;
            mod = 0;
            fraction = 0;
            detail = "";
            publish();
        }

        /** Begin mod number current (from 1) of this process. */
        void mod(int current, String name) throws IOException {
            check();
            if (mod > 0) sizeDone += sizes.get(mod - 1);
            mod = current;
            fraction = 0;
            detail = name;
            publish();
        }

        @Override public void step(String message) {
            detail = message;
            publish();
        }

        @Override public void transfer(String name, long done, long total) {
            detail = ModsPrep.Progress.transferLabel(name, done, total);
            if (total > 0) fraction = Math.max(fraction, Math.min(1, (double) done / total));
            publish();
        }

        @Override public void check() throws IOException {
            cancellation.check();
        }

        void complete(String message) {
            percent = 100;
            observer.accept(new Update(phase.title, phases.indexOf(phase) + 1, phases.size(), 100, 0, 0, message));
        }

        private void publish() {
            double work = sizes.isEmpty() ? fraction
                    : mod == 0 ? 0 : (sizeDone + sizes.get(mod - 1) * fraction) / sizeTotal;
            int now = (int) (100 * (finishedWeight + phase.weight * work) / weight);
            percent = Math.max(percent, Math.min(99, now));
            observer.accept(new Update(phase.title, phases.indexOf(phase) + 1, phases.size(), percent,
                    mod, sizes.size(), detail));
        }
    }
}
