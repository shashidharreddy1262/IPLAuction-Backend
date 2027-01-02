package com.ipl.backend_ipl_auction.fantasy;

import com.ipl.backend_ipl_auction.auth.GoogleLogin;
import com.ipl.backend_ipl_auction.persistence.entity.RoomWeek;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.NoSuchElementException;

@RestController
@RequestMapping("/api/rooms/{roomId}/schedule")
@RequiredArgsConstructor
public class RoomScheduleController {
    private final RoomSchedule calendar;
    private final SimpMessagingTemplate messaging;

    @GetMapping
    @CrossOrigin(origins = "*")
    public FixtureController.SeasonSchedule schedule(@PathVariable String roomId) {
        return calendar.read(roomId);
    }

    @PostMapping
    @CrossOrigin(origins = "${auction.frontend-origin:http://localhost:5173}", allowCredentials = "true")
    public ResponseEntity<?> save(@PathVariable String roomId, @RequestHeader("X-Auction-Session") String key,
                                  HttpSession session, @RequestBody RoomSchedule.Edit edit) {
        return update(roomId, key, session, subject -> calendar.save(roomId, subject, edit));
    }

    @PostMapping("/weeks")
    @CrossOrigin(origins = "${auction.frontend-origin:http://localhost:5173}", allowCredentials = "true")
    public ResponseEntity<?> saveWeeks(@PathVariable String roomId, @RequestHeader("X-Auction-Session") String key,
                                       HttpSession session, @RequestBody List<RoomWeek> weeks) {
        return update(roomId, key, session, subject -> calendar.saveWeeks(roomId, subject, weeks));
    }

    @PostMapping("/deadlines")
    @CrossOrigin(origins = "${auction.frontend-origin:http://localhost:5173}", allowCredentials = "true")
    public ResponseEntity<?> saveDeadlines(@PathVariable String roomId, @RequestHeader("X-Auction-Session") String key,
                                           HttpSession session, @RequestBody FixtureController.PickDeadlines deadlines) {
        return update(roomId, key, session, subject -> calendar.saveDeadlines(roomId, subject, deadlines));
    }

    private ResponseEntity<?> update(String roomId, String key, HttpSession session,
                                     Function<String, FixtureController.SeasonSchedule> save) {
        try {
            var account = GoogleLogin.require(session.getAttribute(GoogleLogin.ATTRIBUTE), key);
            var result = save.apply(account.subject());
            messaging.convertAndSend("/topic/room/" + roomId.toLowerCase(Locale.ROOT) + "/fixtures", "refresh");
            return ResponseEntity.ok(result);
        } catch (IllegalStateException expired) {
            return ResponseEntity.status(401).body(expired.getMessage());
        } catch (SecurityException denied) {
            return ResponseEntity.status(403).body(denied.getMessage());
        }
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<String> invalid(IllegalArgumentException failure) {
        return ResponseEntity.badRequest().body(failure.getMessage());
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<Void> missing() {
        return ResponseEntity.notFound().build();
    }
}
