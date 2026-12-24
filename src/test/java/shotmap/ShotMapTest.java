package shotmap;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import java.util.List;

class ShotMapTest {
    @Test
    void csvHandlesQuotes() {
        assertEquals(List.of("A", "B,C", "D\"E", ""), Csv.parse("A,\"B,C\",\"D\"\"E\","));
        assertThrows(IllegalArgumentException.class, () -> Csv.parse("A,\"B"));
    }

    @Test
    void binsHaveConsistentBoundaries() {
        assertEquals(0, Shot.distanceBin(9.99));
        assertEquals(1, Shot.distanceBin(10));
        assertEquals(2, Shot.distanceBin(25));
        assertEquals(3, Shot.distanceBin(45));
        assertEquals(0, Shot.angleBin(-24));
        assertEquals(1, Shot.angleBin(25));
        assertEquals(2, Shot.angleBin(-50));
    }

    @Test
    void metricsAreComputedFromAttempts() {
        Shot one =
                new Shot(
                        2025, 1, "1", 1, "G", 2, "S", "SEA", "WRIST", "GOAL", 1, 1, 0.2, 80, 5, 12,
                        20, 1, 120, 0, "5v5", 0);
        Shot two =
                new Shot(
                        2025, 2, "1", 1, "G", 2, "S", "SEA", "WRIST", "MISS", 0, 0, 0.1, 80, 5, 12,
                        20, 1, 140, 0, "5v5", 0);
        var stats = ShotDatabase.statistics(List.of(one, two));
        assertEquals(2, stats.attempts());
        assertEquals(1, stats.shotsOnGoal());
        assertEquals(1, stats.goals());
        assertEquals(0.3, stats.expectedGoals(), 1e-10);
        assertEquals(-0.7, stats.gsax(), 1e-10);
        assertEquals(0.5, stats.goalsPerAttempt(), 1e-10);
        assertEquals(0, ShotDatabase.statistics(List.of()).attempts());
    }

    @Test
    void matchupModelShrinksAndClamps() {
        var totals = new ShotDatabase.Totals(10, 5, 2.5);
        assertEquals(0.05, ShotModel.adjustment(totals), 1e-10);
        assertEquals(0.2, ShotModel.combine(0.1, 0.04, 0.06), 1e-10);
        assertEquals(1, ShotModel.combine(0.9, 0.2, 0.1), 1e-10);
        assertEquals(0, ShotModel.combine(0.1, -0.2, -0.1), 1e-10);
    }
}
