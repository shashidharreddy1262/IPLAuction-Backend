package com.ipl.backend_ipl_auction.fantasy;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@ConfigurationProperties("fantasy.points")
public record FantasyRuleEngine(int run, int boundary, int wicket) {
    public record PlayerScore(String id, String name, int runs, int fours, int sixes,
                              int wickets, int points) {}

    public List<PlayerScore> score(JsonNode innings) {
        if (!innings.isArray() || innings.isEmpty()) {
            throw new IllegalArgumentException("Missing scorecard");
        }
        Map<String, PlayerScore> players = new LinkedHashMap<>();
        for (JsonNode inning : innings) {
            for (JsonNode row : rows(inning, "batting")) {
                add(players, row.path("batsman"), count(row, "r"), count(row, "4s"), count(row, "6s"), 0);
            }
            for (JsonNode row : rows(inning, "bowling")) {
                add(players, row.path("bowler"), 0, 0, 0, count(row, "w"));
            }
        }
        if (players.isEmpty()) {
            throw new IllegalArgumentException("No player data");
        }
        return List.copyOf(players.values());
    }

    private JsonNode rows(JsonNode inning, String field) {
        JsonNode rows = inning.path(field);
        if (!rows.isArray()) {
            throw new IllegalArgumentException("Missing " + field);
        }
        return rows;
    }

    private int count(JsonNode row, String field) {
        int value = Integer.parseInt(row.path(field).asText());
        if (value < 0) {
            throw new IllegalArgumentException("Negative statistic");
        }
        return value;
    }

    private void add(Map<String, PlayerScore> players, JsonNode player,
                     int runs, int fours, int sixes, int wickets) {
        String id = player.path("id").asText("");
        if (id.isBlank()) {
            throw new IllegalArgumentException("Missing player ID");
        }
        int points = runs * run + (fours + sixes) * boundary + wickets * wicket;
        players.merge(id, new PlayerScore(id, player.path("name").asText(), runs, fours, sixes, wickets, points),
                (a, b) -> new PlayerScore(id, a.name(), a.runs() + b.runs(), a.fours() + b.fours(),
                        a.sixes() + b.sixes(), a.wickets() + b.wickets(), a.points() + b.points()));
    }
}
