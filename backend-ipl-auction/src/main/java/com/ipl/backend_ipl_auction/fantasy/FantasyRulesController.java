package com.ipl.backend_ipl_auction.fantasy;

import com.fasterxml.jackson.databind.JsonNode;
import com.ipl.backend_ipl_auction.auth.GoogleLogin;
import com.ipl.backend_ipl_auction.persistence.repository.RoomRepository;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/rooms/{roomId}/fantasy-rules")
@RequiredArgsConstructor
public class FantasyRulesController {
    private final RoomRepository rooms;
    private final FantasyRuleEngine engine;

    record Settings(List<FantasyRuleEngine.Rule> rules, Map<String, Integer> overrides) {}

    private ResponseEntity<Settings> settings(Map<String, Integer> overrides) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Settings(engine.definitions(), Map.copyOf(overrides)));
    }

    @GetMapping
    @CrossOrigin(origins = "*")
    @Transactional(readOnly = true)
    public ResponseEntity<Settings> read(@PathVariable String roomId) {
        var room = rooms.findByRoomCode(roomId.toLowerCase(Locale.ROOT)).orElseThrow();
        return settings(room.getFantasyRules());
    }

    @PostMapping
    @CrossOrigin(origins = "${auction.frontend-origin:http://localhost:5173}", allowCredentials = "true")
    @Transactional
    public ResponseEntity<Settings> save(@PathVariable String roomId, @RequestHeader("X-Auction-Session") String key,
                                         HttpSession session, @RequestBody JsonNode body) {
        var account = GoogleLogin.require(session.getAttribute(GoogleLogin.ATTRIBUTE), key);
        var room = rooms.lockByRoomCode(roomId.toLowerCase(Locale.ROOT)).orElseThrow();
        if (account.subject() == null || !account.subject().equals(room.getAuctioneerGoogleSubject())) {
            throw new SecurityException("Only this room’s auctioneer can change fantasy rules.");
        }
        if (!body.isObject()) throw new IllegalArgumentException("Send a set of rule values.");
        Map<String, Integer> overrides = new HashMap<>();
        body.fields().forEachRemaining(field -> {
            var value = field.getValue();
            if (!value.isIntegralNumber() || !value.canConvertToInt()) {
                throw new IllegalArgumentException("Rule values must be whole numbers.");
            }
            overrides.put(field.getKey(), value.intValue());
        });
        engine.rates(overrides);
        engine.definitions().forEach(rule -> overrides.remove(rule.key(), rule.defaultValue()));
        room.getFantasyRules().clear();
        room.getFantasyRules().putAll(overrides);
        return settings(overrides);
    }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<String> expired(IllegalStateException error) {
        return ResponseEntity.status(401).body(error.getMessage());
    }

    @ExceptionHandler(SecurityException.class)
    ResponseEntity<String> denied(SecurityException error) {
        return ResponseEntity.status(403).body(error.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<String> invalid(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(error.getMessage());
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<Void> missing() {
        return ResponseEntity.notFound().build();
    }
}
