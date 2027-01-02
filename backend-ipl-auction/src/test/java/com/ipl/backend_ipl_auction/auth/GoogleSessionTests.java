package com.ipl.backend_ipl_auction.auth;

import com.ipl.backend_ipl_auction.auction.service.AuctionRoomService;
import com.ipl.backend_ipl_auction.auction.dto.JoinRoomMessage;
import com.ipl.backend_ipl_auction.websocket.AuctionWebSocketController;
import com.ipl.backend_ipl_auction.persistence.repository.RoomRepository;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpAttributes;
import org.springframework.messaging.simp.SimpAttributesContextHolder;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.HashMap;

import static com.ipl.backend_ipl_auction.auction.RoomAccounts.roomRequest;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class GoogleSessionTests {
    @Test
    void roomCreationRequiresTheSignedInBrowserSession() {
        var auction = mock(AuctionRoomService.class);
        var controller = new GoogleAuthController(mock(GoogleIdentity.class), mock(RoomRepository.class), auction);
        var session = new MockHttpServletRequest().getSession();
        var body = roomRequest("Host");
        var account = new GoogleAccount("host", "host@example.invalid");
        var login = new GoogleLogin(account);
        assertThat(controller.create(login.key(), body, session).getStatusCode().value()).isEqualTo(401);
        session.setAttribute(GoogleLogin.ATTRIBUTE, login);
        assertThat(controller.create("other", body, session).getStatusCode().value()).isEqualTo(401);
        verifyNoInteractions(auction);
        when(auction.createRoom(body, account)).thenReturn(new AuctionRoomService.CreatedRoom("12345678"));
        assertThat(controller.create(login.key(), body, session).getBody()).isEqualTo("12345678");
    }

    @Test
    void liveAndResultsJoinsWithoutGoogleAreRejectedBeforeClaimingASeat() {
        var auction = mock(AuctionRoomService.class);
        var controller = new AuctionWebSocketController(auction, null, null, null, null);
        var attributes = new SimpAttributes("socket", new HashMap<>());
        SimpAttributesContextHolder.setAttributes(attributes);
        try {
            var join = new JoinRoomMessage();
            join.setDisplayName("Bunty");
            assertThatThrownBy(() -> controller.joinRoom("room", "socket", join)).hasMessageContaining("Google session");
            attributes.setAttribute(GoogleLogin.ATTRIBUTE, new GoogleLogin(new GoogleAccount("sub", "user@example.invalid")));
            join.setResults(true);
            join.setSessionKey("wrong");
            assertThatThrownBy(() -> controller.joinRoom("room", "socket", join)).hasMessageContaining("Google session");
            verifyNoInteractions(auction);
        } finally {
            SimpAttributesContextHolder.resetAttributes();
        }
    }

    @Test
    void sessionBindsLoginToBrowserAndLogoutRevokesSocketAccess() {
        var identity = mock(GoogleIdentity.class);
        when(identity.clientId()).thenReturn("client");
        var controller = new GoogleAuthController(identity, mock(RoomRepository.class), mock(AuctionRoomService.class));
        var request = new MockHttpServletRequest();
        var challenge = controller.session(request).getBody();
        assertThat(challenge.nonce()).isNotBlank();
        var session = request.getSession();
        var before = session.getId();
        var account = new GoogleAccount("subject", "team@example.invalid");
        when(identity.verify("credential", challenge.nonce())).thenReturn(account);
        var body = new GoogleAuthController.Credential("credential");
        var missing = controller.signIn(new MockHttpServletRequest(), body);
        assertThat(missing.getStatusCode().value()).isEqualTo(401);
        assertThat(missing.getBody()).isEqualTo("SESSION_MISSING");
        when(identity.verify("invalid", challenge.nonce())).thenThrow(new IllegalArgumentException());
        var rejected = controller.signIn(request, new GoogleAuthController.Credential("invalid"));
        assertThat(rejected.getStatusCode().value()).isEqualTo(401);
        assertThat(rejected.getBody()).isNull();
        assertThat(controller.signIn(request, body).getStatusCode().value()).isEqualTo(200);
        assertThat(session.getId()).isNotEqualTo(before);
        var profile = controller.session(request).getBody();
        assertThat(profile.nonce()).isNull();
        var login = session.getAttribute(GoogleLogin.ATTRIBUTE);
        assertThatThrownBy(() -> GoogleLogin.require(login, "unrelated")).isInstanceOf(IllegalStateException.class);
        assertThat(GoogleLogin.require(login, profile.sessionKey())).isEqualTo(account);
        assertThat(controller.logout("wrong", session).getStatusCode().value()).isEqualTo(401);
        assertThat(controller.logout(profile.sessionKey(), session).getStatusCode().value()).isEqualTo(204);
        assertThatThrownBy(() -> GoogleLogin.require(login, profile.sessionKey())).isInstanceOf(IllegalStateException.class);
    }
}
