package shotmap;

/**
 * A transparent exploratory scoring estimate, not a trained or calibrated model. Shrink each
 * player's goals-minus-expected residual toward zero using 40 prior attempts.
 */
public class ShotModel {
    private static final double PRIOR_ATTEMPTS = 40.0;
    private final ShotDatabase database;

    public ShotModel(ShotDatabase database) {
        this.database = database;
    }

    public record Estimate(
            Double estimatedProbability,
            Double baselineProbability,
            int leagueAttempts,
            int shooterAttempts,
            int goalieAttempts,
            Double shooterAdjustment,
            Double goalieAdjustment,
            String explanation) {}

    public static double adjustment(ShotDatabase.Totals t) {
        return (t.goals() - t.expectedGoals()) / (t.attempts() + PRIOR_ATTEMPTS);
    }

    public static double combine(double baseline, double shooter, double goalie) {
        return Math.max(0, Math.min(1, baseline + shooter + goalie));
    }

    public Estimate estimate(
            int season, int shooterId, int goalieId, String type, double distance, double angle)
            throws java.sql.SQLException {
        int d = Shot.distanceBin(distance), a = Shot.angleBin(angle);
        ShotDatabase.Totals league = database.bucket(season, 0, false, type, d, a);
        ShotDatabase.Totals shooter = database.bucket(season, shooterId, false, type, d, a);
        ShotDatabase.Totals goalie = database.bucket(season, goalieId, true, type, d, a);
        if (league.attempts() < 30 || shooter.attempts() < 5 || goalie.attempts() < 5) {
            return new Estimate(
                    null,
                    null,
                    league.attempts(),
                    shooter.attempts(),
                    goalie.attempts(),
                    null,
                    null,
                    "Not enough comparable shots. Broaden the shot type or choose a different"
                        + " distance or angle.");
        }
        double baseline = league.expectedGoals() / league.attempts();
        double sa = adjustment(shooter), ga = adjustment(goalie);
        return new Estimate(
                combine(baseline, sa, ga),
                baseline,
                league.attempts(),
                shooter.attempts(),
                goalie.attempts(),
                sa,
                ga,
                "Exploratory estimate: league mean MoneyPuck xG plus smoothed shooter and goalie"
                    + " outcomes relative to xG. Not calibrated or a guaranteed prediction.");
    }
}
