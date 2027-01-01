package com.ipl.backend_ipl_auction.fantasy;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.file.Files;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.*;

@RestController
@RequiredArgsConstructor
public class LeaderboardController {
    private final MatchSyncScheduler.Settings settings;
    private final LeaderboardEmail.Options options;
    private final LeaderboardService leaderboard;
    private final ObjectMapper mapper;
    private final RoomSchedule calendar;

    record Board(String roomId, UUID matchId, String matchName, String processedAt, boolean sample,
                 boolean provisional, List<LeaderboardService.Entry> leaderboard) {}

    record SeasonBoard(String roomId, int season, LocalDate firstWeek, boolean sample, boolean provisional,
                       int matchCount, List<LeaderboardService.Entry> leaderboard) {}

    @CrossOrigin(origins = "*")
    @GetMapping("/api/rooms/{roomId}/leaderboard/season")
    public ResponseEntity<?> season(@PathVariable String roomId) {
        if (!settings.sampleFile().isBlank()) return read(roomId);
        if (!Files.isDirectory(settings.outputDir())) return error(503, "REPORT_NOT_READY");
        var reports = new LinkedHashMap<UUID, MatchSyncScheduler.Report>();
        try (var files = Files.newDirectoryStream(settings.outputDir(), "*.json")) {
            for (var file : files) {
                String name = file.getFileName().toString();
                if (!name.matches("[0-9a-fA-F-]{36}[.]json") || !Files.isRegularFile(file)) continue;
                var saved = mapper.readTree(file.toFile());
                if (saved == null || !"cricketdata".equals(saved.path("source").asText())) continue;
                if (!saved.path("players").isArray() || !saved.path("provisional").isBoolean()
                        || !name.equalsIgnoreCase(saved.at("/data/id").asText() + ".json")) {
                    return error(503, "REPORT_INVALID");
                }
                var scores = mapper.treeToValue(saved.get("players"), FantasyRuleEngine.PlayerScore[].class);
                var report = MatchSyncScheduler.Report.from(saved, false, List.of(scores));
                if (report.kickoff().atZone(WeeklyPickService.INDIA).getYear() == calendar.season()) {
                    reports.put(report.matchId(), report);
                }
            }
            if (reports.isEmpty()) return error(503, "REPORT_NOT_READY");
            var entries = leaderboard.season(List.copyOf(reports.values()), roomId,
                    options.playerIds() == null ? Map.of() : options.playerIds());
            if (entries.isEmpty()) return error(409, "ROOM_NOT_READY");
            var weeks = entries.getFirst().weeks();
            var matches = weeks.stream().flatMap(week -> week.matches().stream()).toList();
            LocalDate firstWeek = calendar.firstWeek(roomId);
            if (firstWeek == null || weeks.getFirst().weekStart().isBefore(firstWeek)) firstWeek = weeks.getFirst().weekStart();
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new SeasonBoard(roomId,
                    calendar.season(), firstWeek, false, matches.stream().anyMatch(LeaderboardService.Match::provisional),
                    matches.size(), entries));
        } catch (LeaderboardService.DifferentLeague noReportForLeague) {
            return error(503, "REPORT_NOT_READY");
        } catch (NoSuchElementException missingRoom) {
            return error(404, "ROOM_NOT_FOUND");
        } catch (IOException | DateTimeException | IllegalArgumentException invalidReport) {
            return error(503, "REPORT_INVALID");
        }
    }

    @CrossOrigin(origins = "*")
    @GetMapping("/api/rooms/{roomId}/leaderboard")
    public ResponseEntity<?> room(@PathVariable String roomId) {
        if (roomId.isBlank()) {
            return error(404, "ROOM_NOT_FOUND");
        }
        return read(roomId);
    }

    @GetMapping("/api/fantasy/leaderboard/demo")
    public ResponseEntity<?> demo() {
        if (settings.sampleFile().isBlank()) {
            return error(404, "DEMO_DISABLED");
        }
        return read("");
    }

    private ResponseEntity<?> read(String roomId) {
        boolean sample = !settings.sampleFile().isBlank();
        var file = settings.reportPath(sample);
        if (!Files.isRegularFile(file)) {
            return error(503, "REPORT_NOT_READY");
        }
        try (var input = Files.newInputStream(file)) {
            var saved = mapper.readTree(input);
            if (saved == null || !saved.path("players").isArray() || !saved.path("provisional").isBoolean()
                    || !settings.matchId().toString().equals(saved.at("/data/id").asText())) {
                return error(503, "REPORT_INVALID");
            }
            var players = mapper.treeToValue(saved.get("players"), FantasyRuleEngine.PlayerScore[].class);
            var report = MatchSyncScheduler.Report.from(saved, sample, List.of(players));
            var entries = leaderboard.rank(report, roomId,
                    options.playerIds() == null ? Map.of() : options.playerIds());
            if (entries.isEmpty()) {
                return error(409, "ROOM_NOT_READY");
            }
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                    new Board(roomId.isEmpty() ? null : roomId, report.matchId(), report.name(),
                            saved.path("processedAt").asText(), sample, !report.ended(), entries));
        } catch (LeaderboardService.DifferentLeague noReportForLeague) {
            return error(503, "REPORT_NOT_READY");
        } catch (NoSuchElementException missingRoom) {
            return error(404, "ROOM_NOT_FOUND");
        } catch (IOException | DateTimeException | IllegalArgumentException invalidReport) {
            return error(503, "REPORT_INVALID");
        }
    }

    private ResponseEntity<?> error(int status, String code) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(Map.of("error", code));
    }
}
