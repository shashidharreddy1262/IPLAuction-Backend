package com.ipl.backend_ipl_auction.fantasy;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@ConfigurationProperties("fantasy.points")
public record FantasyRuleEngine(int run, int boundary, int wicket) {
    public record Contribution(String label, String calculation, int points) {}

    public record PlayerScore(String id, String name, int runs, int fours, int sixes,
                              int wickets, int points, Map<String, Integer> breakdown,
                              List<Contribution> contributions) {
        public PlayerScore(String id, String name, int runs, int fours, int sixes, int wickets, int points) {
            this(id, name, runs, fours, sixes, wickets, points, Map.of(), List.of());
        }
    }

    public record Rule(String key, String group, String label, int defaultValue, String unit, int min, int max) {
        Rule(String key, String group, String label, int value) {
            this(key, group, label, value, "pts", -100, 100);
        }
    }

    static final Rule SR_LOW = new Rule("srLow", "Strike rate", "Below 60", -4);
    static final Rule SR_SLOW = new Rule("srSlow", "Strike rate", "60 to below 80", -2);
    static final Rule SR_NORMAL = new Rule("srNormal", "Strike rate", "80 to below 130", 0);
    static final Rule SR_FAST = new Rule("srFast", "Strike rate", "130 to below 170", 2);
    static final Rule SR_HIGH = new Rule("srHigh", "Strike rate", "170 or higher", 4);
    static final Rule ECO_LOW = new Rule("ecoLow", "Economy rate", "Below 6", 4);
    static final Rule ECO_TIGHT = new Rule("ecoTight", "Economy rate", "6 to below 7", 2);
    static final Rule ECO_NORMAL = new Rule("ecoNormal", "Economy rate", "7 to below 10", 0);
    static final Rule ECO_HIGH = new Rule("ecoHigh", "Economy rate", "10 to below 12", -2);
    static final Rule ECO_COSTLY = new Rule("ecoCostly", "Economy rate", "12 or higher", -4);

    // The editor and the scorer use the same definitions and bounds.
    public List<Rule> definitions() {
        return List.of(
                new Rule("startingXI", "Lineup & batting", "Named in the starting XI", 4),
                new Rule("run", "Lineup & batting", "Each run", run),
                new Rule("duck", "Lineup & batting", "Out for zero · batters, keepers and all-rounders", -2),
                new Rule("boundary", "Boundaries & milestones", "Four · extra points", boundary),
                new Rule("six", "Boundaries & milestones", "Six · extra points", 4),
                new Rule("fifty", "Boundaries & milestones", "50–99 runs in an innings", 8),
                new Rule("hundred", "Boundaries & milestones", "100+ runs in an innings", 16),
                new Rule("minBalls", "Strike rate", "Minimum balls faced", 10, "balls", 1, 120),
                SR_LOW, SR_SLOW, SR_NORMAL, SR_FAST, SR_HIGH,
                new Rule("wicket", "Bowling", "Each bowling wicket · excludes run-outs", wicket),
                new Rule("maiden", "Bowling", "Each maiden over", 8),
                new Rule("three", "Bowling", "3 wickets in an innings", 4),
                new Rule("four", "Bowling", "4 wickets in an innings", 8),
                new Rule("five", "Bowling", "5+ wickets in an innings", 16),
                new Rule("minOvers", "Economy rate", "Minimum overs bowled", 2, "overs", 1, 20),
                ECO_LOW, ECO_TIGHT, ECO_NORMAL, ECO_HIGH, ECO_COSTLY,
                new Rule("catch", "Fielding", "Each catch", 8),
                new Rule("stumping", "Fielding", "Each stumping", 12),
                new Rule("direct", "Fielding", "Direct run-out", 12),
                new Rule("assist", "Fielding", "Shared run-out · per credited fielder", 6),
                new Rule("unclassified", "Fielding", "Run-out with no direct or assist detail", 0)
        );
    }

    public Map<String, Integer> rates(Map<String, Integer> overrides) {
        Map<String, Integer> rates = new LinkedHashMap<>();
        for (Rule rule : definitions()) {
            Integer value = overrides.getOrDefault(rule.key(), rule.defaultValue());
            if (value == null || value < rule.min() || value > rule.max()) {
                throw new IllegalArgumentException(rule.label() + " must be between " + rule.min() + " and " + rule.max() + ".");
            }
            rates.put(rule.key(), value);
        }
        if (!rates.keySet().containsAll(overrides.keySet())) throw new IllegalArgumentException("Unknown fantasy rule.");
        return Map.copyOf(rates);
    }

    public List<PlayerScore> score(JsonNode innings) {
        return new ScorecardScorer(rates(Map.of()), Map.of()).score(innings, null);
    }
}
