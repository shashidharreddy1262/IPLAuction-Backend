package com.ipl.backend_ipl_auction.auth;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;

import static org.assertj.core.api.Assertions.*;

class GoogleIdentityTests {
    @Test
    void verifiesSignatureAudienceIssuerNonceLifetimeAndEmail() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        var verifier = new GoogleIdentity("client", NimbusJwtDecoder.withPublicKey((RSAPublicKey) pair.getPublic()).build());
        var signer = new RSASSASigner(pair.getPrivate());
        var claims = new JWTClaimsSet.Builder().issuer("https://accounts.google.com")
                .audience("client").subject("subject").expirationTime(Date.from(Instant.now().plusSeconds(600)))
                .claim("nonce", "challenge").claim("email_verified", true).claim("email", "One@example.invalid").build();
        var token = sign(claims, signer);
        assertThat(verifier.verify(token, "challenge")).isEqualTo(new GoogleAccount("subject", "one@example.invalid"));
        assertThatThrownBy(() -> verifier.verify(token, "wrong")).isInstanceOf(IllegalArgumentException.class);
        var unrelated = sign(claims, new RSASSASigner(generator.generateKeyPair().getPrivate()));
        assertThatThrownBy(() -> verifier.verify(unrelated, "challenge")).isInstanceOf(IllegalArgumentException.class);
        for (var invalid : java.util.List.of(new JWTClaimsSet.Builder(claims).issuer("https://example.invalid"),
                new JWTClaimsSet.Builder(claims).audience("another-client"),
                new JWTClaimsSet.Builder(claims).expirationTime(new Date(0)),
                new JWTClaimsSet.Builder(claims).claim("email_verified", false))) {
            String bad = sign(invalid.build(), signer);
            assertThatThrownBy(() -> verifier.verify(bad, "challenge")).isInstanceOf(IllegalArgumentException.class);
        }
    }

    private String sign(JWTClaimsSet claims, RSASSASigner signer) throws Exception {
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
        jwt.sign(signer);
        return jwt.serialize();
    }
}
