package shotmap;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Executors;

public class ShotMapServer {
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();
    private final ShotDatabase db;
    private final ShotModel model;
    private final RefreshService refresh;
    private final boolean offline;

    public ShotMapServer(ShotDatabase db, boolean offline) {
        this.db = db;
        this.model = new ShotModel(db);
        this.offline = offline;
        this.refresh = new RefreshService(db, new DataImporter(db));
    }

    public static void main(String[] args) throws Exception {
        Path directory = Path.of(System.getenv().getOrDefault("SHOTMAP_DATA_DIR", "data"));
        ShotDatabase db = new ShotDatabase(directory.resolve("shotmap.sqlite"));
        if (args.length > 0 && args[0].equals("import")) {
            if (args.length != 3)
                throw new IllegalArgumentException(
                        "Usage: java -jar shotmap.jar import YEAR PATH_TO_ZIP_OR_CSV");
            int year = Integer.parseInt(args[1]);
            if (year < 2007 || year > 2100) throw new IllegalArgumentException("Invalid season");
            new DataImporter(db)
                    .importFile(year, Path.of(args[2]), "MoneyPuck (manual import)", 1000);
            return;
        }
        boolean offline = System.getenv().getOrDefault("SHOTMAP_OFFLINE", "0").equals("1");
        ShotMapServer app = new ShotMapServer(db, offline);
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8000"));
        String host = System.getenv().getOrDefault("HOST", "127.0.0.1");
        HttpServer server = HttpServer.create(new InetSocketAddress(host, port), 0);
        server.createContext("/", app::handle);
        server.setExecutor(Executors.newFixedThreadPool(6));
        if (!offline) app.refresh.start();
        Runtime.getRuntime()
                .addShutdownHook(
                        new Thread(
                                () -> {
                                    app.refresh.stop();
                                    server.stop(0);
                                }));
        server.start();
        System.out.println("ShotMap (Java) running at http://" + host + ":" + port);
        System.out.println(
                "First launch downloads MoneyPuck archives in the background. Ctrl+C to stop.");
    }

    private void handle(HttpExchange x) throws IOException {
        try {
            if (!x.getRequestMethod().equals("GET")) {
                json(x, 405, Map.of("error", "Only GET is supported"));
                return;
            }
            String path = x.getRequestURI().getPath();
            if (path.startsWith("/api/")) route(x, path, parameters(x));
            else {
                String file =
                        switch (path) {
                            case "/" -> "index.html";
                            case "/style.css" -> "style.css";
                            case "/app.js" -> "app.js";
                            default -> null;
                        };
                if (file == null) {
                    json(x, 404, Map.of("error", "Not found"));
                    return;
                }
                String type =
                        file.endsWith(".html")
                                ? "text/html; charset=utf-8"
                                : file.endsWith(".css")
                                        ? "text/css; charset=utf-8"
                                        : "text/javascript; charset=utf-8";
                try (InputStream in = getClass().getResourceAsStream("/static/" + file)) {
                    if (in == null) {
                        json(x, 404, Map.of("error", "Not found"));
                        return;
                    }
                    respond(x, 200, type, in.readAllBytes());
                }
            }
        } catch (IllegalArgumentException e) {
            json(x, 400, Map.of("error", e.getMessage()));
        } catch (Exception e) {
            System.err.println(e);
            json(x, 500, Map.of("error", "Request could not be completed."));
        } finally {
            x.close();
        }
    }

    private void route(HttpExchange x, String path, Map<String, String> q) throws Exception {
        if (path.equals("/api/health")) {
            json(x, 200, Map.of("status", "ok", "backend", "Java", "database", "SQLite"));
            return;
        }
        if (path.equals("/api/status")) {
            json(
                    x,
                    200,
                    Map.of(
                            "state",
                            offline ? "offline" : refresh.state(),
                            "message",
                            offline ? "Offline mode; using imported seasons." : refresh.message(),
                            "seasons",
                            db.imports(),
                            "source",
                            "MoneyPuck.com",
                            "sourceUrl",
                            DataImporter.DATA_PAGE));
            return;
        }
        int season = integer(q, "season", 2007, 2100);
        if (db.imported(season) == null) {
            json(x, 404, Map.of("error", "Season not imported yet"));
            return;
        }
        if (path.equals("/api/catalog")) {
            json(
                    x,
                    200,
                    Map.of(
                            "goalies",
                            db.players(season, true),
                            "shooters",
                            db.players(season, false),
                            "types",
                            db.types(season)));
            return;
        }
        String type = q.getOrDefault("type", "ALL").toUpperCase(Locale.ROOT);
        if (!type.equals("ALL") && !db.types(season).contains(type))
            throw new IllegalArgumentException("Unknown shot type");
        int goalie = integer(q, "goalie", 1, Integer.MAX_VALUE);
        switch (path) {
            case "/api/scouting" -> json(x, 200, db.profile(season, goalie, true, type));
            case "/api/matchup" -> {
                int shooter = integer(q, "shooter", 1, Integer.MAX_VALUE);
                json(
                        x,
                        200,
                        Map.of(
                                "goalie",
                                db.profile(season, goalie, true, type),
                                "shooter",
                                db.profile(season, shooter, false, type),
                                "headToHead",
                                db.headToHead(season, goalie, shooter, type)));
            }
            case "/api/simulate" -> {
                int shooter = integer(q, "shooter", 1, Integer.MAX_VALUE);
                double distance = decimal(q, "distance", 0, 130),
                        angle = decimal(q, "angle", 0, 90);
                json(x, 200, model.estimate(season, shooter, goalie, type, distance, angle));
            }
            default -> json(x, 404, Map.of("error", "Not found"));
        }
    }

    private static int integer(Map<String, String> q, String key, int min, int max) {
        try {
            int n = Integer.parseInt(q.getOrDefault(key, ""));
            if (n < min || n > max) throw new NumberFormatException();
            return n;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid " + key);
        }
    }

    private static double decimal(Map<String, String> q, String key, double min, double max) {
        try {
            double n = Double.parseDouble(q.getOrDefault(key, ""));
            if (!Double.isFinite(n) || n < min || n > max) throw new NumberFormatException();
            return n;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid " + key);
        }
    }

    private static Map<String, String> parameters(HttpExchange x) {
        Map<String, String> result = new HashMap<>();
        String raw = x.getRequestURI().getRawQuery();
        if (raw == null) return result;
        for (String part : raw.split("&")) {
            String[] p = part.split("=", 2);
            result.put(
                    URLDecoder.decode(p[0], StandardCharsets.UTF_8),
                    p.length == 2 ? URLDecoder.decode(p[1], StandardCharsets.UTF_8) : "");
        }
        return result;
    }

    private static void json(HttpExchange x, int code, Object value) throws IOException {
        respond(
                x,
                code,
                "application/json; charset=utf-8",
                JSON.toJson(value).getBytes(StandardCharsets.UTF_8));
    }

    private static void respond(HttpExchange x, int code, String type, byte[] body)
            throws IOException {
        x.getResponseHeaders().set("Content-Type", type);
        x.getResponseHeaders().set("Cache-Control", "no-cache");
        x.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        x.sendResponseHeaders(code, body.length);
        try (OutputStream out = x.getResponseBody()) {
            out.write(body);
        }
    }
}
