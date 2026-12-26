package com.ipl.backend_ipl_auction.auction;

import com.ipl.backend_ipl_auction.auction.model.AuctionStatus;
import com.ipl.backend_ipl_auction.auction.model.PlayerStatus;
import com.ipl.backend_ipl_auction.auction.model.Role;
import com.ipl.backend_ipl_auction.auction.service.AuctionRoomService;
import com.ipl.backend_ipl_auction.persistence.entity.PlayerEntity;
import com.ipl.backend_ipl_auction.persistence.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

import static org.assertj.core.api.Assertions.*;

@DataJpaTest(showSql = false, properties = {
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect", "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class AuctionResumeTests {
    @Autowired PlatformTransactionManager manager;
    @Autowired BidRepository bids;
    @Autowired PlayerRepository players;
    @Autowired RoomRepository rooms;
    @Autowired RoomStateRepository states;
    @Autowired TeamRepository teams;
    @Autowired TeamPlayerRepository purchases;

    private AuctionRoomService restart() {
        return new AuctionRoomService(players, rooms, states, teams, purchases, bids, new TransactionTemplate(manager));
    }

    @Test
    void fullRoomRestoresSquadsAndLiveBidThenContinuesWithNextPlayer() {
        for (int i = 0; i < 103; i++) {
            var p = new PlayerEntity();
            p.setName("Player " + i);
            p.setId("p" + i);
            p.setBasePriceCr(2);
            p.setStatus(PlayerStatus.AVAILABLE);
            players.save(p);
        }
        var dayOne = restart();
        var created = dayOne.createRoom(null);
        String room = created.roomId();
        dayOne.registerTeam(room, "host", "Host", Role.AUCTIONEER, created.code());
        var seats = new ArrayList<AuctionRoomService.JoinResult>();
        for (int i = 0; i < 10; i++) {
            seats.add(dayOne.registerTeam(room, "s" + i, "Team " + i, Role.PARTICIPANT, null));
        }
        dayOne.startAuction(room, "host");
        for (int i = 0; i < 100; i++) {
            int buyer = i % 10;
            dayOne.selectNextPlayer(room, "host", "p" + i);
            assertThat(dayOne.placeBid(room, "s" + buyer, seats.get(buyer).teamId(), "p" + i, 2).accepted()).isTrue();
            dayOne.markPlayerSold(room, "host");
        }
        dayOne.selectNextPlayer(room, "host", "p100");
        dayOne.markPlayerUnsold(room, "host");
        dayOne.addPlayerBackToPool(room, "host", "p100");
        dayOne.selectNextPlayer(room, "host", "p101");
        var first = seats.getFirst();
        dayOne.placeBid(room, "s0", first.teamId(), "p101", 2);
        assertThatThrownBy(() -> dayOne.pauseAuction(room, "s0")).isInstanceOf(IllegalStateException.class);
        dayOne.pauseAuction(room, "host");

        var next = restart();
        var snapshot = next.toDto(next.requireRoom(room));
        assertThat(next.requireRoom(room.toUpperCase(Locale.ROOT))).isSameAs(next.requireRoom(room));
        assertThat(snapshot.getAuctionStatus()).isEqualTo(AuctionStatus.PAUSED);
        assertThat(snapshot.getCurrentPlayer().getId()).isEqualTo("p101");
        assertThat(snapshot.getCurrentBid()).isEqualTo(2);
        assertThat(snapshot.getHighestBidderTeamId()).isEqualTo(first.teamId());
        assertThat(snapshot.getAvailablePlayers()).anyMatch(p -> "reauction".equals(p.getSetId()));
        assertThat(snapshot.getTeams()).hasSize(10).allSatisfy(t -> {
            assertThat(t.getPlayers()).hasSize(10);
            assertThat(t.getPurseRemaining()).isEqualTo(100);
        });
        assertThatThrownBy(() -> next.registerTeam(room, "fake", "Host", Role.AUCTIONEER, null))
                .isInstanceOf(IllegalArgumentException.class);
        next.registerTeam(room, "host2", "Host", Role.AUCTIONEER, created.code());
        assertThatThrownBy(() -> next.registerTeam(room, "unknown", "Extra", Role.PARTICIPANT, null))
                .hasMessageContaining("full");
        assertThatThrownBy(() -> next.registerTeam(room, "fake", "Team 0", Role.PARTICIPANT, seats.get(1).issuedCode()))
                .isInstanceOf(IllegalArgumentException.class);
        for (int i = 0; i < 10; i++) {
            var seat = seats.get(i);
            var joined = next.registerTeam(room, "new" + i, " team " + i, Role.PARTICIPANT, seat.issuedCode());
            assertThat(joined.teamId()).isEqualTo(seat.teamId());
        }
        Long second = seats.get(1).teamId();
        assertThatThrownBy(() -> next.markPlayerSold(room, "host2")).isInstanceOf(IllegalStateException.class);
        assertThat(next.placeBid(room, "new1", second, "p101", 3).accepted()).isFalse();
        next.resumeAuction(room, "host2");
        assertThat(next.placeBid(room, "new0", second, "p101", 3).accepted()).isFalse();
        assertThat(next.placeBid(room, "new1", second, "p101", 3).accepted()).isTrue();
        next.markPlayerSold(room, "host2");
        next.selectNextPlayer(room, "host2", "p102");
        assertThatThrownBy(() -> next.registerTeam(room, "duplicate", "TEAM 0", Role.PARTICIPANT, first.issuedCode()))
                .isInstanceOf(AuctionRoomService.SeatOccupiedException.class);
        next.disconnect(room, "new0");
        next.registerTeam(room, "newer", "Team 0", Role.PARTICIPANT, first.issuedCode());
        assertThat(next.placeBid(room, "new0", first.teamId(), "p102", 2).accepted()).isFalse();
        assertThat(next.placeBid(room, "newer", first.teamId(), "p102", 2).accepted()).isTrue();
        String replacement = next.resetTeamCode(room, "host2", second).code();
        assertThat(next.placeBid(room, "new1", second, "p102", 3).accepted()).isFalse();
        next.registerTeam(room, "recovered", "Team 1", Role.PARTICIPANT, replacement);
        assertThat(next.placeBid(room, "recovered", second, "p102", 3).accepted()).isTrue();
        next.markPlayerSold(room, "host2");
        next.endAuction(room, "host2");
        assertThatThrownBy(() -> next.startAuction(room, "host2")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> next.resumeAuction(room, "host2")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void nineTeamRosterLocksOnStartAndRejectsDuplicateTabsUntilDisconnect() {
        var service = restart();
        var created = service.createRoom(null);
        String room = created.roomId();
        service.registerTeam(room, "host", "Owner", Role.AUCTIONEER, created.code());
        assertThatThrownBy(() -> service.startAuction(room, "host")).hasMessageContaining("at least one team");
        assertThatThrownBy(() -> service.registerTeam(room, "x", "owner", Role.PARTICIPANT, null))
                .hasMessageContaining("auctioneer");
        assertThatThrownBy(() -> service.registerTeam(room, "host2", "Owner", Role.AUCTIONEER, created.code()))
                .isInstanceOf(AuctionRoomService.SeatOccupiedException.class);

        var bunty = service.registerTeam(room, "tab1", "Bunty", Role.PARTICIPANT, null);
        for (int i = 1; i < 9; i++) {
            service.registerTeam(room, "team" + i, "Team " + i, Role.PARTICIPANT, null);
        }
        service.startAuction(room, "host");
        assertThatThrownBy(() -> service.registerTeam(room, "late", "New team", Role.PARTICIPANT, null))
                .hasMessageContaining("Registration closed");
        service.pauseAuction(room, "host");

        var tomorrow = restart();
        tomorrow.registerTeam(room, "owner", "Owner", Role.AUCTIONEER, created.code());
        assertThatThrownBy(() -> tomorrow.registerTeam(room, "late", "New team", Role.PARTICIPANT, null))
                .hasMessageContaining("Registration closed");
        tomorrow.registerTeam(room, "first", "Bunty", Role.PARTICIPANT, bunty.issuedCode());
        tomorrow.resumeAuction(room, "owner");
        assertThatThrownBy(() -> tomorrow.registerTeam(room, "other", " BUNTY ", Role.PARTICIPANT, bunty.issuedCode()))
                .isInstanceOf(AuctionRoomService.SeatOccupiedException.class);
        tomorrow.disconnect(room, "other");
        assertThat(tomorrow.requireRoom(room).getTeamSessions()).containsEntry(bunty.teamId(), "first");
        assertThatThrownBy(() -> tomorrow.registerTeam(room, "late", "New team", Role.PARTICIPANT, null))
                .hasMessageContaining("Registration closed");
        tomorrow.disconnect(room, "first");
        assertThat(tomorrow.registerTeam(room, "new", "bunty", Role.PARTICIPANT, bunty.issuedCode()).teamId())
                .isEqualTo(bunty.teamId());
        tomorrow.disconnect(room, "first");
        assertThat(tomorrow.requireRoom(room).getTeamSessions()).containsEntry(bunty.teamId(), "new");
        assertThat(teams.findByRoomId(rooms.findByRoomCode(room).orElseThrow().getId())).hasSize(9);
    }
}
