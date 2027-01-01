package com.ipl.backend_ipl_auction.fantasy;

import com.ipl.backend_ipl_auction.auction.model.League;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class MatchSyncSchedulerTests {
    private static final UUID ID = UUID.fromString("5a984dfc-39ac-4833-9d0b-5b080533c12e");
    private static final Path SAMPLE = Path.of("src/test/resources/aus-nz-sample.json");
    private final ObjectMapper mapper = new ObjectMapper();
    @TempDir Path output;

    @Test
    void scheduledSampleProducesProvisionalScores() {
        new ApplicationContextRunner()
                .withUserConfiguration(MatchSyncScheduler.class)
                .withBean(ObjectMapper.class, () -> mapper)
                .withPropertyValues("fantasy.cron=* * * * * *", "fantasy.zone=Asia/Kolkata",
                        "fantasy.sample-file=" + SAMPLE, "fantasy.output-dir=" + output,
                        "fantasy.match-id=" + ID, "fantasy.points.run=1",
                        "fantasy.points.boundary=2", "fantasy.points.wicket=25")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    Path file = output.resolve(ID + "-sample.json");
                    await().atMost(Duration.ofSeconds(5)).until(() -> Files.exists(file));
                    var result = mapper.readTree(file.toFile());
                    assertThat(result.get("provisional").asBoolean()).isTrue();
                    assertThat(result.at("/players/0/points").intValue()).isEqualTo(58);
                    assertThat(result.at("/players/1/points").intValue()).isEqualTo(25);
                });
    }

    @Test
    void liveRequestDiscardsCredentialsAndPreservesReportOnError() throws Exception {
        var job = new MatchSyncScheduler(new MatchSyncScheduler.Settings(ID, "test-key", "", output, false, League.IPL),
                new FantasyRuleEngine(1, 2, 25), mapper, event -> {});
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var body = Files.readString(SAMPLE).replaceFirst("\\{", "{\"apikey\":\"test-key\",");
        server.expect(requestTo(SCORECARD))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        var client = builder.build();
        Path file = job.sync(client);
        server.verify();
        String original = Files.readString(file);
        assertThat(original).doesNotContain("test-key");
        server.reset();
        server.expect(requestTo(SCORECARD))
                .andRespond(withSuccess("{\"status\":\"failure\"}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> job.sync(client))
                .isInstanceOf(IllegalStateException.class);
        assertThat(Files.readString(file)).isEqualTo(original);
    }

    private static final String SCORECARD = "https://api.cricapi.com/v1/match_scorecard?apikey=test-key&id=" + ID;
    private static final String POINTS = "https://api.cricapi.com/v1/match_points?apikey=test-key&id=" + ID + "&ruleset=0";

    @Test
    void comparesByIdAndPreservesLocalPointsIncludingWhenProviderIsMissingPlayers() throws Exception {
        var job = new MatchSyncScheduler(new MatchSyncScheduler.Settings(ID, "test-key", "", output, true, League.IPL),
                new FantasyRuleEngine(1, 2, 25), mapper, event -> {});
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(SCORECARD)).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(Files.readString(SAMPLE), MediaType.APPLICATION_JSON));
        server.expect(requestTo(POINTS)).andExpect(method(HttpMethod.POST)).andRespond(withSuccess("""
                {"status":"success","apikey":"test-key","data":{"innings":[{"points":999}],"totals":[
                {"id":"catcher","name":"Fielder","points":16},
                {"id":"d6720897-e81d-4703-bf33-d2b60c973d30","name":"Head","points":-2.5}]}}
                """, MediaType.APPLICATION_JSON));
        var saved = mapper.readTree(job.sync(builder.build()).toFile());
        server.verify();
        assertThat(saved.toString()).doesNotContain("test-key");
        assertThat(saved.at("/players/0/points").intValue()).isEqualTo(58);
        assertThat(saved.at("/pointsComparison/0/providerPoints").doubleValue()).isEqualTo(-2.5);
        assertThat(saved.at("/pointsComparison/1/providerPoints").isNull()).isTrue();
        assertThat(saved.at("/pointsComparison/2/localPoints").intValue()).isZero();
        assertThat(saved.at("/pointsComparison/2/providerPoints").intValue()).isEqualTo(16);
    }

    @Test
    void optionalPointsFailureAndLowQuotaKeepTheScorecard() throws Exception {
        var job = new MatchSyncScheduler(new MatchSyncScheduler.Settings(ID, "test-key", "", output, true, League.IPL),
                new FantasyRuleEngine(1, 2, 25), mapper, event -> {});
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var limited = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(SAMPLE.toFile());
        limited.putObject("info").put("hitsToday", 91).put("hitsLimit", 100).put("hitsUsed", 10);
        server.expect(requestTo(SCORECARD)).andRespond(withSuccess(Files.readString(SAMPLE), MediaType.APPLICATION_JSON));
        server.expect(requestTo(POINTS)).andRespond(withSuccess("{\"status\":\"failure\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(SCORECARD)).andRespond(withSuccess(limited.toString(), MediaType.APPLICATION_JSON));
        var client = builder.build();
        for (int i = 0; i < 2; i++) {
            var saved = mapper.readTree(job.sync(client).toFile());
            assertThat(saved.has("pointsComparison")).isFalse();
            assertThat(saved.at("/players/0/points").intValue()).isEqualTo(58);
        }
        server.verify();
    }

    @Test
    void sampleNeverCallsEitherEndpointEvenWithComparisonEnabled() throws Exception {
        var job = new MatchSyncScheduler(new MatchSyncScheduler.Settings(ID, "test-key", SAMPLE.toString(), output, true, League.IPL),
                new FantasyRuleEngine(1, 2, 25), mapper, event -> {});
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        assertThat(job.sync(builder.build())).isRegularFile();
        server.verify();
    }

    @Test
    void combinesInningsAndCountsOnlyBowlingWickets() throws Exception {
        var innings = mapper.readTree("""
                [{"batting":[{"batsman":{"id":"a"},"r":10,"4s":1,"6s":1}],"bowling":[]},
                 {"batting":[],"bowling":[{"bowler":{"id":"a"},"w":2,"r":20}]}]
                """);
        assertThat(new FantasyRuleEngine(1, 2, 25).score(innings).getFirst().points()).isEqualTo(66);
    }
}
