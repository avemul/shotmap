package shotmap;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.*;

/** One background worker, never overlaps two downloads or imports. */
public class RefreshService {
    private final ShotDatabase db;
    private final DataImporter importer;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private volatile String state = "idle";
    private volatile String message = "Waiting for data.";

    public RefreshService(ShotDatabase db, DataImporter importer) {
        this.db = db;
        this.importer = importer;
    }

    public String state() {
        return state;
    }

    public String message() {
        return message;
    }

    public void start() {
        worker.scheduleWithFixedDelay(this::refresh, 0, 1, TimeUnit.HOURS);
    }

    public void stop() {
        worker.shutdownNow();
    }

    private void refresh() {
        boolean failed = false;
        String lastError = "";
        for (int season : new int[] {DataImporter.PREVIOUS, DataImporter.CURRENT}) {
            try {
                ShotDatabase.ImportInfo prior = db.imported(season);
                boolean due =
                        prior == null
                                || season == DataImporter.CURRENT
                                        && Duration.between(
                                                                Instant.parse(prior.importedAt()),
                                                                Instant.now())
                                                        .compareTo(Duration.ofHours(24))
                                                >= 0;
                if (!due) continue;
                state = "loading";
                message =
                        "Downloading and importing "
                                + season
                                + "–"
                                + (season + 1)
                                + " MoneyPuck data…";
                importer.download(season);
            } catch (Exception e) {
                failed = true;
                lastError = "Season " + season + " could not refresh: " + e.getMessage();
                System.err.println(lastError);
            }
        }
        if (failed) {
            state = "error";
            message = lastError + " Existing data is preserved. Check the terminal for details.";
        } else {
            state = "ready";
            message = "MoneyPuck data ready.";
        }
    }
}
