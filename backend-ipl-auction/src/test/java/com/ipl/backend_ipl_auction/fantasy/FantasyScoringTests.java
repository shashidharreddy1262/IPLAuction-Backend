package com.ipl.backend_ipl_auction.fantasy;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class FantasyScoringTests {
    private final FantasyRuleEngine engine = new FantasyRuleEngine(1, 2, 25);
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void itemizesBasePointsAndTheActualStrikeRateUsingRoomValues() throws Exception {
        var data = mapper.readTree("""
                {"startingXI":[{"id":"gill","name":"Shubman Gill"}],"scorecard":[{
                  "batting":[{"batsman":{"id":"gill"},"r":40,"b":22,"4s":0,"6s":0}],"bowling":[]}]}
                """);
        var player = new ScorecardScorer(engine.rates(Map.of()), Map.of())
                .score(data.get("scorecard"), data).getFirst();
        assertThat(player.points()).isEqualTo(48);
        assertThat(player.contributions()).extracting(FantasyRuleEngine.Contribution::points)
                .containsExactly(4, 40, 4);
        assertThat(player.contributions().getLast().calculation()).contains("40 off 22 balls", "181.82", "170 or higher");
        var custom = new ScorecardScorer(engine.rates(Map.of("run", 2, "srHigh", 7)), Map.of())
                .score(data.get("scorecard"), data).getFirst();
        assertThat(custom.contributions().get(1).calculation()).isEqualTo("40 × 2");
        assertThat(custom.contributions().stream().mapToInt(FantasyRuleEngine.Contribution::points).sum())
                .isEqualTo(custom.points()).isEqualTo(91);
    }

    @Test
    void usesOnlyExplicitLineupsAndEligibleDismissalsForDucks() throws Exception {
        var data = mapper.readTree("""
                {"startingXI":[{"id":"a"},{"id":"b"},{"id":"a"}],"scorecard":[{
                 "batting":[
                   {"batsman":{"id":"a"},"r":0,"4s":0,"6s":0,"dismissal":"run out"},
                   {"batsman":{"id":"b"},"r":0,"4s":0,"6s":0,"dismissal":"bowled"},
                   {"batsman":{"id":"c"},"r":0,"4s":0,"6s":0,"dismissal":"not out"},
                   {"batsman":{"id":"d"},"r":0,"4s":0,"6s":0,"dismissal":"catch"},
                   {"batsman":{"id":"e"},"r":0,"4s":0,"6s":0}],
                 "bowling":[]}]}
                """);
        var roles = Map.of("a", "Batter", "b", "Bowler", "c", "Wicket Keeper", "d", "All-Rounder", "e", "Batsman");
        var scores = new ScorecardScorer(engine.rates(Map.of()), roles).score(data.get("scorecard"), data);
        assertThat(scores).extracting(FantasyRuleEngine.PlayerScore::points).containsExactly(2, 4, 0, -2, 0);
    }

    @Test
    void appliesOnlyOneMilestoneAndHaulAndRespectsLegalBallThresholds() throws Exception {
        var innings = mapper.readTree("""
                [{"batting":[
                  {"batsman":{"id":"a"},"r":100,"b":50,"4s":10,"6s":4},
                  {"batsman":{"id":"b"},"r":18,"b":9,"4s":0,"6s":0}],
                  "bowling":[{"bowler":{"id":"c"},"o":2,"m":1,"r":5,"w":5},
                             {"bowler":{"id":"d"},"o":1.5,"m":0,"r":0,"w":0}],
                  "catching":[{"catcher":{"id":"e"},"catch":1,"stumped":1,"runout":3,"runoutDirect":1,"runoutAssist":1}]
                }]
                """);
        var scores = engine.score(innings);
        assertThat(scores).extracting(FantasyRuleEngine.PlayerScore::points).containsExactly(156, 18, 153, 0, 38);
        var custom = engine.rates(Map.of("six", 2, "minBalls", 9, "minOvers", 1, "unclassified", 6));
        assertThat(new ScorecardScorer(custom, Map.of()).score(innings, null))
                .extracting(FantasyRuleEngine.PlayerScore::points).containsExactly(148, 22, 153, 4, 44);
    }
}
