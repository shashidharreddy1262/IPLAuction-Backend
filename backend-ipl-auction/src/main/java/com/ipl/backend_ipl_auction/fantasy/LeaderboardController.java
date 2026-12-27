package com.ipl.backend_ipl_auction.fantasy;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.file.Files;
import java.time.DateTimeException;
import java.util.*;

@RestController
@RequiredArgsConstructor
public class LeaderboardController {
    private final MatchSyncScheduler.Settings settings;
    private final LeaderboardEmail.Options options;
    private final LeaderboardService leaderboard;
    private final ObjectMapper mapper;

    record Board(String roomId, UUID matchId, String matchName, String processedAt, boolean sample,
                 boolean provisional, List<LeaderboardService.Entry> leaderboard) {}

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
        } catch (NoSuchElementException missingRoom) {
            return error(404, "ROOM_NOT_FOUND");
        } catch (IOException | DateTimeException invalidReport) {
            return error(503, "REPORT_INVALID");
        }
    }

    private ResponseEntity<?> error(int status, String code) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(Map.of("error", code));
    }
}
