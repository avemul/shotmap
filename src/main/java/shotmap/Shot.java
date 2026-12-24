package shotmap;

/** One unblocked MoneyPuck shot attempt against an identified goalie. */
public record Shot(
        int season,
        int id,
        String gameId,
        int goalieId,
        String goalieName,
        int shooterId,
        String shooterName,
        String team,
        String type,
        String event,
        int goal,
        int onGoal,
        double xg,
        double x,
        double y,
        double distance,
        double angle,
        int period,
        int time,
        int rebound,
        String strength,
        int playoff) {
    public int distanceBin() {
        return distanceBin(distance);
    }

    public int angleBin() {
        return angleBin(angle);
    }

    public static int distanceBin(double distance) {
        if (distance < 10) return 0;
        if (distance < 25) return 1;
        if (distance < 45) return 2;
        return 3;
    }

    public static int angleBin(double angle) {
        double a = Math.abs(angle);
        if (a < 25) return 0;
        if (a < 50) return 1;
        return 2;
    }
}
