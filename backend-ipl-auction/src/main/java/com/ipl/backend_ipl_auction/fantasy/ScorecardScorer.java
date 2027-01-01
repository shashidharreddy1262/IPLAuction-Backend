package com.ipl.backend_ipl_auction.fantasy;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.*;

import static com.ipl.backend_ipl_auction.fantasy.FantasyRuleEngine.*;

/** One pass over one match. Rates and role lookups belong to the room, never the shared report. */
final class ScorecardScorer {
    private final Map<String, Integer> rates;
    private final Map<String, String> roles;
    private final Map<String, Line> lines = new LinkedHashMap<>();

    ScorecardScorer(Map<String, Integer> rates, Map<String, String> roles) {
        this.rates = rates;
        this.roles = roles;
    }

    List<PlayerScore> score(JsonNode innings, JsonNode data) {
        if (!innings.isArray() || innings.isEmpty()) throw new IllegalArgumentException("Missing scorecard");
        if (data != null) {
            for (String key : List.of("startingXI", "playingXI", "playing11")) {
                addStarters(data.path(key));
            }
        }
        for (var inning : innings) {
            if (!inning.path("batting").isArray() || !inning.path("bowling").isArray()) {
                throw new IllegalArgumentException("Missing batting or bowling");
            }
            var catching = inning.path("catching");
            for (var row : inning.path("batting")) {
                batting(row);
                if (!catching.isArray() || catching.isEmpty()) dismissalFielder(row);
            }
            for (var row : inning.path("bowling")) bowling(row);
            if (catching.isArray()) for (var row : catching) fielding(row);
        }
        if (lines.isEmpty()) throw new IllegalArgumentException("No player data");
        return lines.values().stream().map(Line::finish).toList();
    }

    private void addStarters(JsonNode lineup) {
        if (lineup.isArray()) {
            lineup.forEach(this::addStarters);
        } else if (lineup.isObject()) {
            if (lineup.hasNonNull("id")) line(lineup).starter();
            else if (lineup.has("player")) addStarters(lineup.get("player"));
            else if (lineup.has("players")) addStarters(lineup.get("players"));
            else lineup.forEach(group -> { if (group.isArray()) addStarters(group); });
        }
    }

    private Line line(JsonNode player) {
        String id = player.path("id").asText("");
        if (id.isBlank()) throw new IllegalArgumentException("Missing player ID");
        Line line = lines.computeIfAbsent(id, key -> new Line(key, player.path("name").asText(key)));
        if (player.path("isPlayingXI").asBoolean() || player.path("startingXI").asBoolean()) line.starter();
        return line;
    }

    private void batting(JsonNode row) {
        var player = row.path("batsman");
        Line line = line(player);
        int runs = count(row, "r"), fours = count(row, "4s"), sixes = count(row, "6s");
        line.runs += runs;
        line.fours += fours;
        line.sixes += sixes;
        line.award("Runs", "run", runs);
        line.award("Fours", "boundary", fours);
        line.award("Sixes", "six", sixes);
        if (runs >= 100) line.award("Century", "hundred", 1, runs + " runs");
        else if (runs >= 50) line.award("Fifty", "fifty", 1, runs + " runs");

        String role = roles.getOrDefault(line.id, player.path("role").asText(row.path("role").asText("")));
        String dismissal = normalized(row.path("dismissal").asText(""));
        if (runs == 0 && duckEligible(role) && !dismissal.isEmpty()
                && !Set.of("notout", "batting", "retiredhurt", "retirednotout", "didnotbat", "absenthurt", "dnb").contains(dismissal)) {
            line.award("Duck", "duck", 1, "Out for zero · " + role);
        }
        int balls = optional(row, "b");
        if (balls >= rates.get("minBalls")) {
            double rate = 100.0 * runs / balls;
            Rule tier = rate < 60 ? SR_LOW : rate < 80 ? SR_SLOW : rate < 130 ? SR_NORMAL
                    : rate < 170 ? SR_FAST : SR_HIGH;
            line.award("Strike rate", tier.key(), 1, String.format(Locale.ROOT,
                    "%d off %d balls · %.2f · %s", runs, balls, rate, tier.label()));
        }
    }

    private void bowling(JsonNode row) {
        Line line = line(row.path("bowler"));
        int wickets = count(row, "w");
        line.wickets += wickets;
        line.award("Wickets", "wicket", wickets);
        line.award("Maidens", "maiden", optional(row, "m"));
        if (wickets >= 3) {
            line.award("Wicket haul", wickets >= 5 ? "five" : wickets == 4 ? "four" : "three", 1, wickets + " wickets");
        }
        if (row.hasNonNull("o") && row.hasNonNull("r")) {
            // Overs use cricket notation. 1.5 means eleven legal deliveries.
            int tenths = new BigDecimal(row.get("o").asText()).movePointRight(1).intValueExact();
            if (tenths < 0 || tenths % 10 > 5) throw new IllegalArgumentException("Invalid overs");
            int balls = tenths / 10 * 6 + tenths % 10;
            if (balls >= 6 * rates.get("minOvers")) {
                double rate = 6.0 * count(row, "r") / balls;
                Rule tier = rate < 6 ? ECO_LOW : rate < 7 ? ECO_TIGHT : rate < 10 ? ECO_NORMAL
                        : rate < 12 ? ECO_HIGH : ECO_COSTLY;
                line.award("Economy", tier.key(), 1, String.format(Locale.ROOT,
                        "%s runs in %s overs · %.2f · %s", row.get("r").asText(), row.get("o").asText(), rate, tier.label()));
            }
        }
    }

    private void fielding(JsonNode row) {
        if (!row.path("catcher").hasNonNull("id")) return;
        Line line = line(row.path("catcher"));
        line.award("Catches", "catch", optional(row, "catch") + optional(row, "cb"));
        line.award("Stumpings", "stumping", optional(row, "stumped"));
        int direct = optional(row, "runoutDirect"), assists = optional(row, "runoutAssist");
        line.award("Direct run-outs", "direct", direct);
        line.award("Shared run-outs", "assist", assists);
        line.award("Unclassified run-outs", "unclassified", Math.max(0, optional(row, "runout") - direct - assists));
    }

    private void dismissalFielder(JsonNode row) {
        if (!row.path("catcher").hasNonNull("id")) return;
        switch (normalized(row.path("dismissal").asText(""))) {
            case "catch", "caught" -> line(row.get("catcher")).award("Catches", "catch", 1);
            case "stumping", "stumped" -> line(row.get("catcher")).award("Stumpings", "stumping", 1);
            case "runout" -> line(row.get("catcher")).award("Unclassified run-outs", "unclassified", 1);
        }
    }

    private static String normalized(String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
    }

    private static boolean duckEligible(String role) {
        return switch (normalized(role)) {
            case "batter", "batsman", "wicketkeeper", "keeper", "wk", "wicketkeeperbatsman",
                    "wicketkeeperbatter", "allrounder", "battingallrounder", "bowlingallrounder" -> true;
            default -> false;
        };
    }

    private static int optional(JsonNode row, String key) {
        return row.hasNonNull(key) ? count(row, key) : 0;
    }

    private static int count(JsonNode row, String key) {
        int value = Integer.parseInt(row.path(key).asText());
        if (value < 0) throw new IllegalArgumentException("Negative statistic");
        return value;
    }

    private final class Line {
        final String id;
        final String name;
        final Map<String, Integer> breakdown = new LinkedHashMap<>();
        final List<Contribution> contributions = new ArrayList<>();
        int runs, fours, sixes, wickets;
        boolean started;

        Line(String id, String name) {
            this.id = id;
            this.name = name;
        }

        void starter() {
            if (!started) award("Starting XI", "startingXI", 1, "Named in the starting XI");
            started = true;
        }

        void award(String label, String rule, int units) {
            if (units > 0) award(label, rule, units, units + " × " + rates.get(rule));
        }

        void award(String label, String rule, int units, String calculation) {
            int points = units * rates.get(rule);
            contributions.add(new Contribution(label, calculation, points));
            if (points != 0) breakdown.merge(label, points, Integer::sum);
        }

        PlayerScore finish() {
            int points = breakdown.values().stream().mapToInt(Integer::intValue).sum();
            return new PlayerScore(id, name, runs, fours, sixes, wickets, points, breakdown, List.copyOf(contributions));
        }
    }
}
