package com.ff6recomp;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/** One progress timeline from the first required download to the completed mod profile. */
final class ModInstall {
    enum Phase {
        DOWNLOAD("Downloading mods", 50),
        EXTRACT("Extracting mods", 40),
        FINISH("Finishing touches", 10);

        final String title;
        final int weight;

        Phase(String title, int weight) {
            this.title = title;
            this.weight = weight;
        }
    }

    record Update(String phase, int process, int processes, int percent, int mod, int mods, String detail) {}

    static File run(Context context, File game, Set<String> selection, ModsPrep.Progress cancellation,
                    Consumer<Update> observer) throws IOException {
        if (selection.isEmpty()) return null;
        List<String> pending = AtmaDownloads.pending(context, selection, cancellation);
        int archives = game == null ? 0 : (int) selection.stream().filter(ModsPrep::isArchive).count();
        Tracker tracker = new Tracker(cancellation, observer, pending.size(), archives);
        if (!pending.isEmpty()) {
            AtmaCatalog catalog = AtmaCatalog.load(context);
            tracker.start(Phase.DOWNLOAD, pending.size());
            for (int i = 0; i < pending.size(); i++) {
                tracker.check();
                String file = pending.get(i);
                tracker.mod(i + 1, file);
                AtmaDownloads.download(context, catalog, file, tracker);
                tracker.fraction(1);
            }
        }
        File profile;
        if (game == null) {
            tracker.start(Phase.FINISH, 0);
            tracker.step("Saving installed files");
            profile = null;
        } else {
            profile = ModsPrep.prepare(context, game, selection, tracker);
        }
        tracker.check();
        tracker.complete();
        return profile;
    }

    static final class Tracker implements ModsPrep.Progress {
        private final ModsPrep.Progress cancellation;
        private final Consumer<Update> observer;
        private final int processes, weight;
        private Phase phase;
        private int process, completedWeight, mod, count, percent;
        private String detail = "";
        private double fraction;

        Tracker(ModsPrep.Progress cancellation, Consumer<Update> observer, int downloads, int archives) {
            this.cancellation = cancellation;
            this.observer = observer;
            processes = 1 + (downloads > 0 ? 1 : 0) + (archives > 0 ? 1 : 0);
            weight = Phase.FINISH.weight + (downloads > 0 ? Phase.DOWNLOAD.weight : 0)
                    + (archives > 0 ? Phase.EXTRACT.weight : 0);
        }

        void start(Phase next, int count) {
            if (phase != null) completedWeight += phase.weight;
            phase = next;
            process++;
            this.count = count;
            mod = 0;
            fraction = 0;
            detail = "";
            publish();
        }

        void mod(int current, String file) {
            mod = current;
            fraction = 0;
            step(file);
        }

        void fraction(double value) {
            fraction = Math.max(fraction, Math.min(1, value));
            publish();
        }

        @Override public void step(String message) {
            detail = message;
            publish();
        }

        @Override public void transfer(String name, long done, long total) {
            detail = ModsPrep.Progress.transferLabel(name, done, total);
            fraction(total > 0 ? (double) done / total : 0);
        }

        @Override public void check() throws IOException {
            cancellation.check();
        }

        void complete() {
            observer.accept(new Update(phase.title, process, processes, 100, 0, 0, "Mods ready"));
        }

        private void publish() {
            double work = count == 0 ? fraction : mod == 0 ? 0 : (mod - 1 + fraction) / count;
            percent = Math.max(percent, Math.min(99, (int) (100 * (completedWeight + phase.weight * work) / weight)));
            observer.accept(new Update(phase.title, process, processes, percent, mod, count, detail));
        }
    }
}
