package com.ipl.backend_ipl_auction.auth;

import com.ipl.backend_ipl_auction.auction.dto.CreateRoomRequest;
import com.ipl.backend_ipl_auction.auction.model.League;
import com.ipl.backend_ipl_auction.auction.service.AuctionRoomService;
import com.ipl.backend_ipl_auction.persistence.repository.RoomRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/auth")
@CrossOrigin(origins = "${auction.frontend-origin:http://localhost:5173}", allowCredentials = "true")
@RequiredArgsConstructor
public class GoogleAuthController {
    private static final String NONCE = "google.nonce";
    private final GoogleIdentity identity;
    private final RoomRepository rooms;
    private final AuctionRoomService auction;

    public record Membership(String roomCode, String role, String displayName, String status, League league) {}
    public record Profile(String clientId, String nonce, String email, String sessionKey, List<Membership> rooms) {}
    public record Credential(String credential) {
        @Override public String toString() { return "Credential[redacted]"; }
    }

    @GetMapping("/session")
    public ResponseEntity<Profile> session(HttpServletRequest request) {
        if (identity.clientId().isBlank()) return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        HttpSession session = request.getSession();
        var login = (GoogleLogin) session.getAttribute(GoogleLogin.ATTRIBUTE);
        Profile profile;
        if (login == null) {
            synchronized (session) {
                if (session.getAttribute(NONCE) == null) session.setAttribute(NONCE, UUID.randomUUID().toString());
                profile = new Profile(identity.clientId(), (String) session.getAttribute(NONCE), null, null, List.of());
            }
        } else {
            var account = GoogleLogin.require(login, login.key());
            var memberships = rooms.findAccountRooms(account.subject()).stream()
                    .filter(m -> account.subject().equals(m.getSubject()))
                    .map(m -> new Membership(m.getRoomCode(), m.getRole(), m.getDisplayName(), m.getStatus(),
                            m.getLeague() == null ? League.IPL : m.getLeague())).toList();
            profile = new Profile(identity.clientId(), null, account.email(), login.key(), memberships);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(profile);
    }

    @PostMapping("/google")
    public ResponseEntity<?> signIn(HttpServletRequest request, @RequestBody Credential body) {
        var session = request.getSession(false);
        if (session == null) return ResponseEntity.status(401).body("SESSION_MISSING");
        synchronized (session) {
            String nonce = (String) session.getAttribute(NONCE);
            GoogleAccount account;
            try {
                account = identity.verify(body.credential(), nonce);
            } catch (IllegalArgumentException denied) {
                return ResponseEntity.status(401).build();
            }
            request.changeSessionId();
            session.removeAttribute(NONCE);
            session.setAttribute(GoogleLogin.ATTRIBUTE, new GoogleLogin(account));
        }
        return session(request);
    }

    @PostMapping("/rooms")
    public ResponseEntity<String> create(@RequestHeader("X-Auction-Session") String key,
                                         @RequestBody CreateRoomRequest body, HttpSession session) {
        GoogleAccount account;
        try {
            account = GoogleLogin.require(session.getAttribute(GoogleLogin.ATTRIBUTE), key);
        } catch (IllegalStateException denied) {
            return ResponseEntity.status(401).body(denied.getMessage());
        }
        try {
            var room = auction.createRoom(body, account);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(room.roomId());
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().body(invalid.getMessage());
        }
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@RequestHeader("X-Auction-Session") String key, HttpSession session) {
        try {
            GoogleLogin.require(session.getAttribute(GoogleLogin.ATTRIBUTE), key);
        } catch (IllegalStateException denied) {
            return ResponseEntity.status(401).build();
        }
        session.invalidate();
        return ResponseEntity.noContent().build();
    }
}
