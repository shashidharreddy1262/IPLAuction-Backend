package com.ipl.backend_ipl_auction.fantasy;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Compare raw, pre-captaincy points without changing room scoring. */
record ProviderPoints(String id, String name, int localPoints, BigDecimal providerPoints) {
    static List<ProviderPoints> compare(List<FantasyRuleEngine.PlayerScore> scores, JsonNode response) {
        if (response == null || !"success".equals(response.path("status").asText())) {
            throw new IllegalStateException("CricketData points unavailable");
        }
        // The totals already include all innings. Adding innings again would double count them.
        var totals = response.at("/data/totals");
        if (!totals.isArray() || totals.isEmpty()) throw new IllegalArgumentException("Missing points totals");
        Map<String, ProviderPoints> rows = new LinkedHashMap<>();
        for (var player : scores) {
            rows.put(player.id(), new ProviderPoints(player.id(), player.name(), player.points(), null));
        }
        for (var total : totals) {
            String id = total.path("id").asText("");
            var local = rows.get(id);
            if (id.isBlank() || !total.path("points").isNumber() || (local != null && local.providerPoints() != null)) {
                throw new IllegalArgumentException("Invalid points total");
            }
            // A player may have contributed only through catches, which earn no points in our rules.
            rows.put(id, new ProviderPoints(id, local == null ? total.path("name").asText() : local.name(),
                    local == null ? 0 : local.localPoints(), total.get("points").decimalValue()));
        }
        return List.copyOf(rows.values());
    }
}
