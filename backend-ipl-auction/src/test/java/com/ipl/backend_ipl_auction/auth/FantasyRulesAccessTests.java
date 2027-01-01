package com.ipl.backend_ipl_auction.auth;

import com.ipl.backend_ipl_auction.fantasy.FantasyRuleEngine;
import com.ipl.backend_ipl_auction.fantasy.FantasyRulesController;
import com.ipl.backend_ipl_auction.persistence.entity.RoomEntity;
import com.ipl.backend_ipl_auction.persistence.repository.RoomRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Optional;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class FantasyRulesAccessTests {
    @Test
    void publicCanReadButOnlyThisAuctioneerCanChangeOrResetRules() throws Exception {
        var rooms = mock(RoomRepository.class);
        var room = new RoomEntity();
        room.setAuctioneerGoogleSubject("host");
        when(rooms.lockByRoomCode("abc")).thenReturn(Optional.of(room));
        when(rooms.findByRoomCode("abc")).thenReturn(Optional.of(room));
        var mvc = MockMvcBuilders.standaloneSetup(
                new FantasyRulesController(rooms, new FantasyRuleEngine(1, 2, 25))).build();
        var path = "/api/rooms/ABC/fantasy-rules";
        var guest = new GoogleLogin(new GoogleAccount("other", "other@example.invalid"));
        var host = new GoogleLogin(new GoogleAccount("host", "host@example.invalid"));
        mvc.perform(post(path).header("X-Auction-Session", "expired")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(path).sessionAttr(GoogleLogin.ATTRIBUTE, guest).header("X-Auction-Session", guest.key())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"run\":5}"))
                .andExpect(status().isForbidden());
        mvc.perform(post(path).sessionAttr(GoogleLogin.ATTRIBUTE, host).header("X-Auction-Session", host.key())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"run\":2,\"duck\":-2}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.overrides.duck").doesNotExist());
        for (String invalid : new String[]{"{\"minBalls\":0}", "{\"wicket\":1.5}", "{\"unknown\":5}"}) {
            mvc.perform(post(path).sessionAttr(GoogleLogin.ATTRIBUTE, host).header("X-Auction-Session", host.key())
                            .contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.overrides.run").value(2))
                .andExpect(jsonPath("$.rules[0].defaultValue").value(4));
        mvc.perform(post(path).sessionAttr(GoogleLogin.ATTRIBUTE, host).header("X-Auction-Session", host.key())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.overrides").isEmpty());
    }
}
