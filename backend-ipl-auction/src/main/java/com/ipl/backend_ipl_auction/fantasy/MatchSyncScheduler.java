package com.ipl.backend_ipl_auction.fantasy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ipl.backend_ipl_auction.auction.model.League;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

@Component
@EnableScheduling
@EnableConfigurationProperties({MatchSyncScheduler.Settings.class, FantasyRuleEngine.class})
public class MatchSyncScheduler {
    @ConfigurationProperties("fantasy")
    record Settings(UUID matchId, String apiKey, String sampleFile, Path outputDir, boolean compareProviderPoints,
                    @DefaultValue("IPL") League league) {
        Path reportPath(boolean sample) {
            return outputDir.resolve(matchId + (sample ? "-sample.json" : ".json"));
        }
    }

    private static final Logger log = LoggerFactory.getLogger(MatchSyncScheduler.class);
    private final Settings settings;
    private final FantasyRuleEngine rules;
    private final ObjectMapper mapper;
    private final RestClient client;
    private final ApplicationEventPublisher events;

    record Report(UUID matchId, String name, boolean sample, boolean ended,
                  List<FantasyRuleEngine.PlayerScore> players, Instant kickoff, League league, boolean hasKickoff,
                  FantasyRuleEngine rules, JsonNode data) {
        Report(UUID matchId, String name, boolean sample, boolean ended,
               List<FantasyRuleEngine.PlayerScore> players, Instant kickoff, League league) {
            this(matchId, name, sample, ended, players, kickoff, league, true, null, null);
        }
        static Report from(JsonNode saved, boolean sample, List<FantasyRuleEngine.PlayerScore> players) {
            JsonNode data = saved.path("data");
            String gmt = data.path("dateTimeGMT").asText("");
            String date = data.path("date").asText("");
            Instant kickoff;
            if (!gmt.isBlank()) {
                kickoff = DateTimeFormatter.ISO_DATE_TIME.withZone(ZoneOffset.UTC).parse(gmt, Instant::from);
            } else if (!date.isBlank()) {
                // A date alone cannot establish a same-day deadline. Use the start of that day.
                kickoff = LocalDate.parse(date).atStartOfDay(WeeklyPickService.INDIA).toInstant();
            } else {
                kickoff = Instant.parse(saved.path("processedAt").asText());
            }
            var rates = saved.path("rules");
            var rules = rates.path("run").isInt() && rates.path("boundary").isInt() && rates.path("wicket").isInt()
                    ? new FantasyRuleEngine(rates.get("run").asInt(), rates.get("boundary").asInt(), rates.get("wicket").asInt())
                    : null;
            return new Report(UUID.fromString(data.get("id").asText()), data.path("name").asText(),
                    sample, !saved.path("provisional").asBoolean(), players, kickoff,
                    League.valueOf(saved.path("league").asText("IPL")), !gmt.isBlank(), rules, data);
        }
    }

    MatchSyncScheduler(Settings settings, FantasyRuleEngine rules, ObjectMapper mapper,
                       ApplicationEventPublisher events) {
        this.events = events;
        this.settings = settings;
        this.rules = rules;
        this.mapper = mapper;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(15000);
        client = RestClient.builder().requestFactory(factory).build();
    }

    @Scheduled(cron = "${fantasy.cron}", zone = "${fantasy.zone}")
    public void run() {
        try {
            Path file = sync(client);
            log.info("Saved fantasy report to {}", file);
        } catch (Exception e) {
            // HTTP exceptions can include the API key in the request URL.
            log.error("Fantasy sync failed for {} ({}). Previous report retained.",
                    settings.matchId(), e.getClass().getSimpleName());
        }
    }

    private JsonNode fetch(RestClient http, String endpoint, String query) {
        if (settings.apiKey().isBlank()) {
            throw new IllegalStateException("Missing CRICKET_API_KEY");
        }
        var response = http.post().uri("https://api.cricapi.com/v1/" + endpoint + "?apikey={key}&id={id}" + query,
                        settings.apiKey(), settings.matchId())
                .contentLength(0).retrieve().body(JsonNode.class);
        if (response != null && response.path("info").has("hitsToday")) {
            var info = response.get("info");
            log.info("CricketData {} used {} hits. Daily usage {}/{}", endpoint,
                    info.path("hitsUsed").asInt(), info.path("hitsToday").asInt(), info.path("hitsLimit").asInt());
        }
        return response;
    }

    private void addComparison(RestClient http, JsonNode info, List<FantasyRuleEngine.PlayerScore> scores,
                               ObjectNode report) {
        int limit = info.path("hitsLimit").asInt();
        int cost = info.path("hitsUsed").asInt();
        if (limit > 0 && limit - info.path("hitsToday").asInt() < cost) {
            log.warn("Skipping match_points because the remaining quota is below the scorecard cost");
            return;
        }
        try {
            var points = fetch(http, "match_points", "&ruleset=0");
            var comparison = ProviderPoints.compare(scores, points);
            report.put("providerRuleset", 0);
            report.set("pointsComparison", mapper.valueToTree(comparison));
        } catch (RuntimeException e) {
            // An optional comparison must never block the local leaderboard or expose the request URL.
            log.warn("CricketData points comparison unavailable for {} ({})",
                    settings.matchId(), e.getClass().getSimpleName());
        }
    }

    Path sync(RestClient http) throws IOException {
        boolean sample = !settings.sampleFile().isBlank();
        JsonNode response = sample
                ? mapper.readTree(Path.of(settings.sampleFile()).toFile())
                : fetch(http, "match_scorecard", "");
        if (response == null || !"success".equals(response.path("status").asText())) {
            if (response != null && response.path("reason").asText().contains("hits limit")) {
                log.warn("CricketData daily quota exceeded");
            }
            throw new IllegalStateException("CricketData request failed");
        }
        // Only persist match data. The provider echoes credentials in the envelope.
        JsonNode data = response.path("data");
        if (!settings.matchId().toString().equals(data.path("id").asText()) || !data.path("matchEnded").isBoolean()) {
            throw new IllegalArgumentException("Unexpected match or completion flag");
        }
        var defaults = rules.rates(java.util.Map.of());
        var scores = new ScorecardScorer(defaults, java.util.Map.of()).score(data.path("scorecard"), data);
        var report = mapper.createObjectNode()
                .put("source", sample ? "sample" : "cricketdata")
                .put("league", settings.league().name())
                .put("processedAt", Instant.now().toString())
                .put("provisional", !data.get("matchEnded").booleanValue());
        report.set("data", data);
        report.set("rules", mapper.valueToTree(defaults));
        report.set("players", mapper.valueToTree(scores));

        Report event = Report.from(report, sample, scores);
        if (!sample && settings.compareProviderPoints()) {
            addComparison(http, response.path("info"), scores, report);
        }
        Path dir = Files.createDirectories(settings.outputDir());
        Path target = settings.reportPath(sample);
        Path temp = Files.createTempFile(dir, "report-", ".tmp");
        try {
            mapper.writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), report);
            Files.move(temp, target, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
        events.publishEvent(event);
        return target;
    }
}
