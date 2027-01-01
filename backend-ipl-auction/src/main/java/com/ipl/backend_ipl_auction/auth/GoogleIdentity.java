package com.ipl.backend_ipl_auction.auth;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Locale;

@Component
public class GoogleIdentity {
    private final String clientId;
    private final JwtDecoder decoder;

    @Autowired
    public GoogleIdentity(@Value("${auction.google-client-id:}") String clientId) {
        this(clientId.trim(), NimbusJwtDecoder.withJwkSetUri("https://www.googleapis.com/oauth2/v3/certs").build());
    }

    GoogleIdentity(String clientId, JwtDecoder decoder) {
        this.clientId = clientId;
        this.decoder = decoder;
    }

    String clientId() { return clientId; }

    GoogleAccount verify(String token, String nonce) {
        if (clientId.isBlank() || nonce == null || token == null || token.length() > 8192) throw invalid();
        try {
            var jwt = decoder.decode(token);
            var issuer = jwt.getClaimAsString("iss");
            var email = jwt.getClaimAsString("email");
            if (!("https://accounts.google.com".equals(issuer) || "accounts.google.com".equals(issuer))
                    || !List.of(clientId).equals(jwt.getAudience())
                    || (jwt.hasClaim("azp") && !clientId.equals(jwt.getClaimAsString("azp")))
                    || jwt.getExpiresAt() == null || !jwt.getExpiresAt().isAfter(Instant.now())
                    || !nonce.equals(jwt.getClaimAsString("nonce"))
                    || !Boolean.TRUE.equals(jwt.getClaims().get("email_verified"))
                    || email == null || email.isBlank() || email.length() > 254
                    || jwt.getSubject() == null || jwt.getSubject().isBlank() || jwt.getSubject().length() > 255) {
                throw invalid();
            }
            return new GoogleAccount(jwt.getSubject(), email.toLowerCase(Locale.ROOT));
        } catch (JwtException | IllegalArgumentException rejected) {
            throw invalid();
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Google sign-in failed. Try signing in again.");
    }
}
