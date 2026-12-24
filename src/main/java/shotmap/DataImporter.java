package shotmap;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Imports only the published MoneyPuck shot archives, or a user-provided CSV/ZIP. */
public class DataImporter {
    public static final int CURRENT = 2026;
    public static final int PREVIOUS = 2025;
    public static final String DATA_PAGE = "https://moneypuck.com/data.htm";
    private static final Map<Integer, String> URLS =
            Map.of(
                    2025, "https://peter-tanner.com/moneypuck/downloads/shots_2025.zip",
                    2026, "https://peter-tanner.com/moneypuck/downloads/shots_2026.zip");
    private static final long MAX_DOWNLOAD = 100_000_000L;
    private final ShotDatabase database;
    private final HttpClient client =
            HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(15))
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .build();

    public DataImporter(ShotDatabase database) {
        this.database = database;
    }

    public ShotDatabase.ImportInfo download(int season) throws Exception {
        String url = URLS.get(season);
        if (url == null)
            throw new IllegalArgumentException("No configured download for season " + season);
        Path temp = Files.createTempFile("shotmap-shots-", ".zip");
        try {
            HttpRequest request =
                    HttpRequest.newBuilder(URI.create(url))
                            .timeout(Duration.ofMinutes(3))
                            .header("User-Agent", "ShotMapEducationalAnalytics/1.0")
                            .GET()
                            .build();
            HttpResponse<InputStream> response =
                    client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = response.body();
                    OutputStream out = Files.newOutputStream(temp)) {
                if (response.statusCode() != 200)
                    throw new IOException("MoneyPuck returned HTTP " + response.statusCode());
                byte[] buffer = new byte[65536];
                long total = 0;
                int read;
                while ((read = in.read(buffer)) != -1) {
                    total += read;
                    if (total > MAX_DOWNLOAD) throw new IOException("Download too large");
                    out.write(buffer, 0, read);
                }
            }
            return importFile(season, temp, url, 1000);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** Reads a CSV directly, or the first CSV member of the archive. No extraction to disk. */
    private static InputStream openCsv(Path path) throws IOException {
        InputStream raw = new BufferedInputStream(Files.newInputStream(path));
        raw.mark(4);
        int a = raw.read(), b = raw.read();
        raw.reset();
        if (a != 'P' || b != 'K') return raw;
        ZipInputStream zip = new ZipInputStream(raw);
        try {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (!entry.isDirectory()
                        && entry.getName().toLowerCase(Locale.ROOT).endsWith(".csv")) return zip;
            }
            throw new IOException("No CSV in ZIP");
        } catch (IOException e) {
            zip.close();
            throw e;
        }
    }

    public ShotDatabase.ImportInfo importFile(int season, Path path, String source, int minimum)
            throws Exception {
        int read = 0, accepted = 0, rejected = 0;
        try (BufferedReader reader =
                        new BufferedReader(
                                new InputStreamReader(openCsv(path), StandardCharsets.UTF_8));
                Connection c = database.connect()) {
            String first = reader.readLine();
            if (first == null) throw new IOException("Empty file");
            List<String> headers = Csv.parse(first.replace("\uFEFF", ""));
            Map<String, Integer> columns = new HashMap<>();
            for (int i = 0; i < headers.size(); i++) columns.put(headers.get(i), i);
            for (String required :
                    List.of(
                            "season",
                            "game_id",
                            "goalieIdForShot",
                            "goalieNameForShot",
                            "shooterPlayerId",
                            "shooterName",
                            "teamCode",
                            "shotType",
                            "event",
                            "goal",
                            "shotWasOnGoal",
                            "xGoal",
                            "xCordAdjusted",
                            "yCordAdjusted",
                            "shotDistance",
                            "shotAngleAdjusted",
                            "period",
                            "time",
                            "shotRebound",
                            "shotOnEmptyNet",
                            "homeSkatersOnIce",
                            "awaySkatersOnIce",
                            "team",
                            "isPlayoffGame")) {
                if (!columns.containsKey(required))
                    throw new IOException("Missing MoneyPuck column: " + required);
            }
            c.setAutoCommit(false);
            try (PreparedStatement delete = c.prepareStatement("DELETE FROM shots WHERE season=?");
                    PreparedStatement insert =
                            c.prepareStatement(
                                    """
INSERT INTO shots VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
""");
                    PreparedStatement metadata =
                            c.prepareStatement(
                                    """
INSERT INTO imports VALUES(?,?,?,?,?)
ON CONFLICT(season) DO UPDATE SET imported_at=excluded.imported_at,
rows_read=excluded.rows_read,included=excluded.included,source=excluded.source
""")) {
                delete.setInt(1, season);
                delete.executeUpdate();
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank()) continue;
                    read++;
                    if (read > 500000) throw new IOException("Unexpectedly large season archive");
                    if (line.length() > 50000) throw new IOException("Unexpectedly large CSV row");
                    List<String> row;
                    try {
                        row = Csv.parse(line);
                    } catch (IllegalArgumentException invalid) {
                        rejected++;
                        continue;
                    }
                    if (row.size() != headers.size()) {
                        rejected++;
                        continue;
                    }
                    Shot shot;
                    try {
                        shot = toShot(season, read, columns, row);
                    } catch (IllegalArgumentException invalid) {
                        rejected++;
                        continue;
                    }
                    if (shot == null) {
                        rejected++;
                        continue;
                    }
                    bind(insert, shot);
                    insert.addBatch();
                    accepted++;
                    if (accepted % 1000 == 0) insert.executeBatch();
                }
                insert.executeBatch();
                if (accepted < minimum || accepted < read / 2)
                    throw new IOException(
                            "Invalid/incomplete shot import ("
                                    + accepted
                                    + " of "
                                    + read
                                    + " records)");
                ShotDatabase.ImportInfo previous = database.imported(season);
                if (previous != null && accepted < previous.included() * 0.8)
                    throw new IOException("Unexpectedly smaller source; preserved existing season");
                String now = Instant.now().toString();
                metadata.setInt(1, season);
                metadata.setString(2, now);
                metadata.setInt(3, read);
                metadata.setInt(4, accepted);
                metadata.setString(5, source);
                metadata.executeUpdate();
                c.commit();
                System.out.println(
                        "Imported "
                                + season
                                + ": "
                                + accepted
                                + " eligible shots; "
                                + rejected
                                + " excluded/invalid.");
                return new ShotDatabase.ImportInfo(season, now, read, accepted, source);
            } catch (Exception e) {
                c.rollback();
                throw e;
            }
        }
    }

    private static String value(Map<String, Integer> cols, List<String> row, String key) {
        return row.get(cols.get(key)).strip();
    }

    private static double number(Map<String, Integer> cols, List<String> row, String key) {
        double d = Double.parseDouble(value(cols, row, key));
        if (!Double.isFinite(d)) throw new IllegalArgumentException("Non-finite " + key);
        return d;
    }

    private static int integer(Map<String, Integer> cols, List<String> row, String key) {
        double n = number(cols, row, key);
        if (n != Math.rint(n) || n < Integer.MIN_VALUE || n > Integer.MAX_VALUE)
            throw new IllegalArgumentException("Not integer: " + key);
        return (int) n;
    }

    private static Shot toShot(int season, int id, Map<String, Integer> cols, List<String> r) {
        if (integer(cols, r, "season") != season)
            throw new IllegalArgumentException("Wrong season");
        if (integer(cols, r, "shotOnEmptyNet") != 0) return null;
        int goalie = integer(cols, r, "goalieIdForShot"),
                shooter = integer(cols, r, "shooterPlayerId");
        String gn = value(cols, r, "goalieNameForShot"), sn = value(cols, r, "shooterName");
        if (goalie <= 0
                || shooter <= 0
                || gn.isBlank()
                || sn.isBlank()
                || gn.equalsIgnoreCase("NA")
                || sn.equalsIgnoreCase("NA")) return null;
        int goal = integer(cols, r, "goal"), onGoal = integer(cols, r, "shotWasOnGoal");
        double xg = number(cols, r, "xGoal"),
                x = number(cols, r, "xCordAdjusted"),
                y = number(cols, r, "yCordAdjusted");
        double distance = number(cols, r, "shotDistance"),
                angle = Math.abs(number(cols, r, "shotAngleAdjusted"));
        if ((goal != 0 && goal != 1)
                || (onGoal != 0 && onGoal != 1)
                || xg < 0
                || xg > 1
                || x < 0
                || x > 100
                || Math.abs(y) > 42.5
                || distance < 0
                || distance > 220
                || angle > 180) return null;
        String type = value(cols, r, "shotType").toUpperCase(Locale.ROOT);
        if (type.isBlank() || type.length() > 25) type = "OTHER";
        String event = value(cols, r, "event");
        if (!Set.of("SHOT", "MISS", "GOAL").contains(event)) return null;
        int home = integer(cols, r, "homeSkatersOnIce"),
                away = integer(cols, r, "awaySkatersOnIce");
        String strength =
                value(cols, r, "team").equals("HOME") ? home + "v" + away : away + "v" + home;
        return new Shot(
                season,
                id,
                value(cols, r, "game_id"),
                goalie,
                gn,
                shooter,
                sn,
                value(cols, r, "teamCode"),
                type,
                event,
                goal,
                onGoal,
                xg,
                x,
                y,
                distance,
                angle,
                integer(cols, r, "period"),
                integer(cols, r, "time"),
                integer(cols, r, "shotRebound"),
                strength,
                integer(cols, r, "isPlayoffGame"));
    }

    private static void bind(PreparedStatement p, Shot s) throws SQLException {
        int k = 1;
        p.setInt(k++, s.season());
        p.setInt(k++, s.id());
        p.setString(k++, s.gameId());
        p.setInt(k++, s.goalieId());
        p.setString(k++, s.goalieName());
        p.setInt(k++, s.shooterId());
        p.setString(k++, s.shooterName());
        p.setString(k++, s.team());
        p.setString(k++, s.type());
        p.setString(k++, s.event());
        p.setInt(k++, s.goal());
        p.setInt(k++, s.onGoal());
        p.setDouble(k++, s.xg());
        p.setDouble(k++, s.x());
        p.setDouble(k++, s.y());
        p.setDouble(k++, s.distance());
        p.setDouble(k++, s.angle());
        p.setInt(k++, s.period());
        p.setInt(k++, s.time());
        p.setInt(k++, s.rebound());
        p.setString(k++, s.strength());
        p.setInt(k++, s.playoff());
        p.setInt(k++, s.distanceBin());
        p.setInt(k, s.angleBin());
    }
}
