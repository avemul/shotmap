package shotmap;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;

/** Owns the SQLite schema and the parameterized queries used by the dashboard. */
public class ShotDatabase {
    private final String url;

    public ShotDatabase(Path file) throws Exception {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Class.forName("org.sqlite.JDBC");
        url = "jdbc:sqlite:" + file.toAbsolutePath();
        try (Connection conn = connect();
                Statement st = conn.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute(
                    """
CREATE TABLE IF NOT EXISTS shots(
  season INTEGER NOT NULL, id INTEGER NOT NULL, game_id TEXT NOT NULL,
  goalie_id INTEGER NOT NULL, goalie_name TEXT NOT NULL,
  shooter_id INTEGER NOT NULL, shooter_name TEXT NOT NULL, team TEXT NOT NULL,
  type TEXT NOT NULL, event TEXT NOT NULL, goal INTEGER NOT NULL,
  on_goal INTEGER NOT NULL, xg REAL NOT NULL, x REAL NOT NULL, y REAL NOT NULL,
  distance REAL NOT NULL, angle REAL NOT NULL, period INTEGER NOT NULL,
  time INTEGER NOT NULL, rebound INTEGER NOT NULL, strength TEXT NOT NULL,
  playoff INTEGER NOT NULL, distance_bin INTEGER NOT NULL, angle_bin INTEGER NOT NULL,
  PRIMARY KEY(season,id)
)""");
            st.execute("CREATE INDEX IF NOT EXISTS shots_goalie ON shots(season,goalie_id,type)");
            st.execute("CREATE INDEX IF NOT EXISTS shots_shooter ON shots(season,shooter_id,type)");
            st.execute(
                    "CREATE INDEX IF NOT EXISTS shots_bins ON"
                        + " shots(season,type,distance_bin,angle_bin)");
            st.execute(
                    """
                    CREATE TABLE IF NOT EXISTS imports(
                      season INTEGER PRIMARY KEY, imported_at TEXT NOT NULL,
                      rows_read INTEGER NOT NULL, included INTEGER NOT NULL, source TEXT NOT NULL
                    )""");
        }
    }

    public Connection connect() throws SQLException {
        Connection c = DriverManager.getConnection(url);
        try (Statement st = c.createStatement()) {
            st.execute("PRAGMA busy_timeout=10000");
        }
        return c;
    }

    public record ImportInfo(
            int season, String importedAt, int rowsRead, int included, String source) {}

    public record PlayerInfo(int id, String name, int attempts) {}

    public record Stats(
            int attempts,
            int shotsOnGoal,
            int goals,
            double expectedGoals,
            double gsax,
            double goalsPerAttempt,
            double expectedGoalsPerAttempt) {}

    public record Profile(List<Shot> shots, Stats stats) {}

    public record Totals(int attempts, int goals, double expectedGoals) {}

    public List<ImportInfo> imports() throws SQLException {
        List<ImportInfo> result = new ArrayList<>();
        try (Connection c = connect();
                Statement st = c.createStatement();
                ResultSet r = st.executeQuery("SELECT * FROM imports ORDER BY season DESC")) {
            while (r.next())
                result.add(
                        new ImportInfo(
                                r.getInt("season"),
                                r.getString("imported_at"),
                                r.getInt("rows_read"),
                                r.getInt("included"),
                                r.getString("source")));
        }
        return result;
    }

    public ImportInfo imported(int season) throws SQLException {
        for (ImportInfo row : imports()) if (row.season() == season) return row;
        return null;
    }

    public List<PlayerInfo> players(int season, boolean goalies) throws SQLException {
        String col = goalies ? "goalie" : "shooter";
        String query =
                "SELECT "
                        + col
                        + "_id, MAX("
                        + col
                        + "_name), COUNT(*) FROM shots "
                        + "WHERE season=? GROUP BY "
                        + col
                        + "_id ORDER BY COUNT(*) DESC, MAX("
                        + col
                        + "_name)";
        List<PlayerInfo> list = new ArrayList<>();
        try (Connection c = connect();
                PreparedStatement p = c.prepareStatement(query)) {
            p.setInt(1, season);
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) list.add(new PlayerInfo(r.getInt(1), r.getString(2), r.getInt(3)));
            }
        }
        return list;
    }

    public List<String> types(int season) throws SQLException {
        List<String> list = new ArrayList<>();
        try (Connection c = connect();
                PreparedStatement p =
                        c.prepareStatement(
                                "SELECT DISTINCT type FROM shots WHERE season=? ORDER BY type")) {
            p.setInt(1, season);
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) list.add(r.getString(1));
            }
        }
        return list;
    }

    public static Stats statistics(List<Shot> shots) {
        int goals = 0, onGoal = 0;
        double expected = 0;
        for (Shot s : shots) {
            goals += s.goal();
            onGoal += s.onGoal();
            expected += s.xg();
        }
        int n = shots.size();
        return new Stats(
                n,
                onGoal,
                goals,
                expected,
                expected - goals,
                n == 0 ? 0 : (double) goals / n,
                n == 0 ? 0 : expected / n);
    }

    private static Shot fromRow(ResultSet r) throws SQLException {
        return new Shot(
                r.getInt("season"),
                r.getInt("id"),
                r.getString("game_id"),
                r.getInt("goalie_id"),
                r.getString("goalie_name"),
                r.getInt("shooter_id"),
                r.getString("shooter_name"),
                r.getString("team"),
                r.getString("type"),
                r.getString("event"),
                r.getInt("goal"),
                r.getInt("on_goal"),
                r.getDouble("xg"),
                r.getDouble("x"),
                r.getDouble("y"),
                r.getDouble("distance"),
                r.getDouble("angle"),
                r.getInt("period"),
                r.getInt("time"),
                r.getInt("rebound"),
                r.getString("strength"),
                r.getInt("playoff"));
    }

    public Profile profile(int season, int id, boolean goalie, String type) throws SQLException {
        String query =
                "SELECT * FROM shots WHERE season=? AND "
                        + (goalie ? "goalie_id" : "shooter_id")
                        + "=?"
                        + (type.equals("ALL") ? "" : " AND type=?")
                        + " ORDER BY id";
        List<Shot> result = new ArrayList<>();
        try (Connection c = connect();
                PreparedStatement p = c.prepareStatement(query)) {
            p.setInt(1, season);
            p.setInt(2, id);
            if (!type.equals("ALL")) p.setString(3, type);
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) result.add(fromRow(r));
            }
        }
        return new Profile(result, statistics(result));
    }

    /** Totals for a comparable shot bucket. Zero player ID means the whole league. */
    public Totals bucket(
            int season, int playerId, boolean goalie, String type, int distanceBin, int angleBin)
            throws SQLException {
        String sql =
                "SELECT COUNT(*), COALESCE(SUM(goal),0), COALESCE(SUM(xg),0)"
                        + " FROM shots WHERE season=? AND distance_bin=? AND angle_bin=?"
                        + (type.equals("ALL") ? "" : " AND type=?")
                        + (playerId == 0
                                ? ""
                                : (" AND " + (goalie ? "goalie_id" : "shooter_id") + "=?"));
        try (Connection c = connect();
                PreparedStatement p = c.prepareStatement(sql)) {
            int i = 1;
            p.setInt(i++, season);
            p.setInt(i++, distanceBin);
            p.setInt(i++, angleBin);
            if (!type.equals("ALL")) p.setString(i++, type);
            if (playerId != 0) p.setInt(i, playerId);
            try (ResultSet r = p.executeQuery()) {
                r.next();
                return new Totals(r.getInt(1), r.getInt(2), r.getDouble(3));
            }
        }
    }

    public Totals headToHead(int season, int goalieId, int shooterId, String type)
            throws SQLException {
        String sql =
                "SELECT COUNT(*),COALESCE(SUM(goal),0),COALESCE(SUM(xg),0) FROM shots"
                        + " WHERE season=? AND goalie_id=? AND shooter_id=?"
                        + (type.equals("ALL") ? "" : " AND type=?");
        try (Connection c = connect();
                PreparedStatement p = c.prepareStatement(sql)) {
            p.setInt(1, season);
            p.setInt(2, goalieId);
            p.setInt(3, shooterId);
            if (!type.equals("ALL")) p.setString(4, type);
            try (ResultSet r = p.executeQuery()) {
                r.next();
                return new Totals(r.getInt(1), r.getInt(2), r.getDouble(3));
            }
        }
    }
}
