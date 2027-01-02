package com.ipl.backend_ipl_auction.auction;

import com.ipl.backend_ipl_auction.auction.model.AuctionStatus;
import com.ipl.backend_ipl_auction.auth.GoogleAccount;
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

import static com.ipl.backend_ipl_auction.auction.RoomAccounts.*;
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
    void participantTargetSurvivesRestartAndCountsEachTeamOnlyOnce() {
        for (int i = 1; i <= 2; i++) {
            var player = new PlayerEntity();
            player.setId("registration-" + i);
            player.setName("Registration player " + i);
            player.setStatus(PlayerStatus.AVAILABLE);
            player.setBasePriceCr(1);
            players.save(player);
        }
        var request = roomRequest("Host");
        request.setParticipantCount(2);
        request.setMinPlayersPerTeam(1);
        var service = restart();
        var room = service.createRoom(request, account("Host")).roomId();
        join(service, room, "host", "Host", Role.AUCTIONEER);
        var first = join(service, room, "one", "Bunty", Role.PARTICIPANT);
        assertThatThrownBy(() -> service.startAuction(room, "host"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("1/2");
        assertThat(service.requireRoom(room).getAuctionStatus()).isEqualTo(AuctionStatus.NOT_STARTED);

        var restored = restart();
        join(restored, room, "host2", "Host", Role.AUCTIONEER);
        var lobby = restored.toDto(restored.requireRoom(room));
        assertThat(lobby.getParticipantCount()).isEqualTo(2);
        assertThat(lobby.getTeams()).hasSize(1);
        assertThatThrownBy(() -> restored.startAuction(room, "host2")).hasMessageContaining("1/2");
        join(restored, room, "two", "Shunis", Role.PARTICIPANT);
        assertThatThrownBy(() -> join(restored, room, "extra", "Extra", Role.PARTICIPANT))
                .hasMessageContaining("full");
        assertThat(join(restored, room, "returning", "Bunty", Role.PARTICIPANT).teamId()).isEqualTo(first.teamId());
        assertThat(restored.requireRoom(room).getTeams()).hasSize(2);
        restored.startAuction(room, "host2");
        assertThat(restored.requireRoom(room).getAuctionStatus()).isEqualTo(AuctionStatus.RUNNING);
    }

    @Test
    void participantTargetMustBeWithinRoomCapacity() {
        var service = restart();
        var request = roomRequest("Host");
        for (int count : List.of(0, 11)) {
            request.setParticipantCount(count);
            assertThatThrownBy(() -> service.createRoom(request, account("Host")))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("participants");
        }
    }

    @Test
    void googleSeatsAreUniquePerRoomAcrossRolesAndRejoinWithoutCodes() {
        var service = restart();
        var account = new GoogleAccount("google-1", "bunty@example.invalid");
        var other = new GoogleAccount("google-2", "other@example.invalid");
        var request = roomRequest("Host");
        var room = service.createRoom(request, account).roomId();
        service.claimSeat(room, "host", "Host", Role.AUCTIONEER, null, false, account);
        assertThatThrownBy(() -> service.claimSeat(room, "a", "A", Role.PARTICIPANT, null, false, account))
                .hasMessageContaining("already has a seat");
        var second = service.createRoom(request, other).roomId();
        var seat = service.claimSeat(second, "s", "Bunty", Role.PARTICIPANT, account.email(), false, account);
        assertThatThrownBy(() -> service.claimSeat(second, "duplicate", "Other team", Role.PARTICIPANT,
                null, false, account)).hasMessageContaining("already has a seat");
        var impostor = new GoogleAccount("unrelated", account.email());
        assertThatThrownBy(() -> service.claimSeat(second, "duplicate", "Other team", Role.PARTICIPANT,
                null, false, impostor)).hasMessageContaining("already has a seat");
        assertThatThrownBy(() -> service.claimSeat(second, "again", "Bunty", Role.PARTICIPANT,
                null, false, account)).isInstanceOf(AuctionRoomService.SeatOccupiedException.class);
        var next = restart();
        assertThatThrownBy(() -> next.claimSeat(second, "fake", "Bunty", Role.PARTICIPANT, null, false, impostor))
                .hasMessageContaining("Google account");
        assertThat(next.claimSeat(second, "phone", "Bunty", Role.PARTICIPANT, null, false, account).teamId())
                .isEqualTo(seat.teamId());
        next.claimSeat(second, "h2", "Host", Role.AUCTIONEER, null, false, other);
        var memberships = rooms.findAccountRooms(account.subject());
        assertThat(memberships).extracting(RoomRepository.Membership::getRole)
                .containsExactlyInAnyOrder("AUCTIONEER", "PARTICIPANT");
        assertThat(memberships).extracting(RoomRepository.Membership::getRoomCode).containsExactlyInAnyOrder(room, second);
    }

    @Test
    void anonymousAndUnlinkedSeatsCannotClaimOwnership() {
        var service = restart();
        var request = roomRequest("Host");
        assertThatThrownBy(() -> service.createRoom(request, null)).hasMessageContaining("Sign in");
        var room = create(service, "Host").roomId();
        assertThatThrownBy(() -> service.claimSeat(room, "a", "Bunty", Role.PARTICIPANT, null, false, null))
                .hasMessageContaining("Sign in");
        var seat = join(service, room, "b", "Bunty", Role.PARTICIPANT);
        var previous = teams.findById(seat.teamId()).orElseThrow();
        previous.setGoogleSubject(null);
        teams.save(previous);
        assertThatThrownBy(() -> join(restart(), room, "new", "Bunty", Role.PARTICIPANT))
                .hasMessageContaining("Google account");
    }

    @Test
    void creationLeavesTradingClosedForPostAuctionSetup() {
        var room = rooms.findByRoomCode(create(restart(), "Host").roomId()).orElseThrow();
        assertThat(room.getTradeSetupPending()).isTrue();
        assertThat(room.getTradeOpensAt()).isNull();
        assertThat(room.getTradeClosesAt()).isNull();
    }

    @Test
    void failedSnapshotUpdateLeavesTheLeaderAndBidHistoryUnchanged() {
        var player = new PlayerEntity();
        player.setId("failed-write");
        player.setName("Test player");
        player.setStatus(PlayerStatus.AVAILABLE);
        player.setBasePriceCr(2);
        players.save(player);
        var request = roomRequest("Host");
        request.setMinPlayersPerTeam(1);
        var service = restart();
        String room = service.createRoom(request, account("Host")).roomId();
        join(service, room, "owner", "Host", Role.AUCTIONEER);
        var seat = join(service, room, "team", "Bunty", Role.PARTICIPANT);
        service.startAuction(room, "owner");
        service.selectNextPlayer(room, "owner", "failed-write");
        var saved = states.findByRoom_Id(rooms.findByRoomCode(room).orElseThrow().getId()).orElseThrow();
        states.deleteById(saved.getId());

        assertThatThrownBy(() -> service.placeBid(room, "team", seat.teamId(), "failed-write", 2))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("snapshot");
        assertThat(service.requireRoom(room).getHighestBidderTeamId()).isNull();
        assertThat(bids.findByRoomCodeOrderByIdAsc(room)).isEmpty();
    }

    @Test
    void closingHostTabKeepsSettingsAndLiveBidAndEndingClosesOnlyTheAuction() {
        var player = new PlayerEntity();
        player.setId("open-lot");
        player.setName("Opening player");
        player.setStatus(PlayerStatus.AVAILABLE);
        player.setBasePriceCr(2);
        players.save(player);
        var request = roomRequest("Host");
        request.setMinPlayersPerTeam(1);
        request.setMaxPlayersPerTeam(8);
        request.setBudgetCrPerTeam(42.0);
        request.setAuctioneerEmail("host@example.invalid");
        var dayOne = restart();
        var created = dayOne.createRoom(request, account("Host"));
        String room = created.roomId();
        join(dayOne, room, "owner", "Host", Role.AUCTIONEER);
        var seat = dayOne.claimSeat(room, "team", "Bunty", Role.PARTICIPANT, "bunty@example.invalid", false, account("Bunty"));
        dayOne.startAuction(room, "owner");
        dayOne.selectNextPlayer(room, "owner", "open-lot");
        assertThat(dayOne.placeBid(room, "team", seat.teamId(), "open-lot", 2).accepted()).isTrue();
        dayOne.disconnect(room, "owner");
        dayOne.disconnect(room, "team");
        var next = restart();
        var state = next.requireRoom(room);
        assertThat(state.getAuctionStatus()).isEqualTo(AuctionStatus.RUNNING);
        assertThat(state.getMinPlayersPerTeam()).isOne();
        assertThat(state.getMaxPlayersPerTeam()).isEqualTo(8);
        assertThat(state.getCurrentPlayer().getId()).isEqualTo("open-lot");
        assertThat(state.getCurrentBid()).isEqualTo(2);
        assertThat(state.getHighestBidderTeamId()).isEqualTo(seat.teamId());
        assertThatThrownBy(() -> results(next, room, "other", "Bunty", Role.PARTICIPANT))
                .hasMessageContaining("until the auction ends");
        assertThatThrownBy(() -> next.claimSeat(room, "other", "Host", Role.AUCTIONEER, null, false, account("Bunty")))
                .hasMessageContaining("Google account");
        assertThatThrownBy(() -> next.claimSeat(room, "other", "Bunty", Role.PARTICIPANT, null, false, account("Other")))
                .hasMessageContaining("Google account");
        join(next, room, "owner2", "Host", Role.AUCTIONEER);
        join(next, room, "team2", "Bunty", Role.PARTICIPANT);
        assertThat(teams.findById(seat.teamId()).orElseThrow().getLeaderboardEmail()).isEqualTo("bunty@example.invalid");
        assertThat(rooms.findLeaderboardSubscriptions()).noneMatch(s -> s.getRoomCode().equals(room));
        next.markPlayerSold(room, "owner2");
        next.endAuction(room, "owner2");
        var finished = restart();
        assertThatThrownBy(() -> join(finished, room, "host3", "Host", Role.AUCTIONEER))
                .isInstanceOf(AuctionRoomService.AuctionEndedException.class);
        assertThatThrownBy(() -> join(finished, room, "team3", "Bunty", Role.PARTICIPANT))
                .isInstanceOf(AuctionRoomService.AuctionEndedException.class);
        results(finished, room, "team3", "Bunty", Role.PARTICIPANT);
        assertThat(finished.requireRoom(room).getTeams().get(seat.teamId()).getPurseRemaining()).isEqualTo(40);
        assertThat(rooms.findLeaderboardSubscriptions()).filteredOn(s -> s.getRoomCode().equals(room))
                .singleElement().satisfies(s -> {
                    assertThat(s.getAuctioneerEmail()).isEqualTo("host@example.invalid");
                    assertThat(s.getTeamEmail()).isEqualTo("bunty@example.invalid");
                });
    }

    @Test
    void invalidInputsDoNotCreateRoomsOrTeamsAndEmailsAreOptional() {
        var service = restart();
        var request = roomRequest("Host");
        request.setMinPlayersPerTeam(26);
        assertThatThrownBy(() -> service.createRoom(request, account("Host"))).hasMessageContaining("minimum");
        request.setMinPlayersPerTeam(20);
        request.setAuctioneerEmail("bad");
        assertThatThrownBy(() -> service.createRoom(request, account("Host"))).hasMessageContaining("email");
        request.setAuctioneerEmail(" ");
        var room = service.createRoom(request, account("Host")).roomId();
        assertThatThrownBy(() -> service.claimSeat(room, "a", "Bunty", Role.PARTICIPANT,
                "a@example.invalid,b@example.invalid", false, account("Bunty"))).hasMessageContaining("email");
        var seat = join(service, room, "a", "Bunty", Role.PARTICIPANT);
        assertThat(teams.findById(seat.teamId()).orElseThrow().getLeaderboardEmail()).isNull();
        assertThat(rooms.findByRoomCode(room).orElseThrow().getAuctioneerEmail()).isNull();
    }

    @Test
    void restoredSquadKeepsFranchisesForLegacyAndNewPurchases() {
        var franchises = Map.of("bumrah", "MI", "sooryavanshi", "RR", "archer", "RR");
        franchises.forEach((id, franchise) -> {
            var player = new PlayerEntity();
            player.setId(id);
            player.setName(id);
            player.setFranchise(franchise);
            player.setBasePriceCr(2);
            player.setStatus(PlayerStatus.AVAILABLE);
            players.save(player);
        });
        var auction = restart();
        String room = create(auction, "Host").roomId();
        join(auction, room, "host", "Host", Role.AUCTIONEER);
        var team = join(auction, room, "team", "Bunty", Role.PARTICIPANT).teamId();
        auction.startAuction(room, "host", new AuctionRoomService.SquadLimits(1, 3));
        for (String id : franchises.keySet()) {
            auction.selectNextPlayer(room, "host", id);
            assertThat(auction.placeBid(room, "team", team, id, 2).accepted()).isTrue();
            auction.markPlayerSold(room, "host");
        }
        auction.endAuction(room, "host");
        var legacy = purchases.findByTeamIdAndPlayerId(team, "bumrah").orElseThrow();
        assertThat(legacy.getPlayerFranchise()).isEqualTo("MI");
        legacy.setPlayerFranchise(null);
        purchases.save(legacy);
        players.deleteById("archer");
        var restored = restart();
        var squad = restored.toDto(restored.requireRoom(room)).getTeams().getFirst().getPlayers();
        assertThat(squad).hasSize(3).allSatisfy(p ->
                assertThat(p.getFranchise()).isEqualTo(franchises.get(p.getId())));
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
        var created = create(dayOne, "Host");
        String room = created.roomId();
        join(dayOne, room, "host", "Host", Role.AUCTIONEER);
        var seats = new ArrayList<AuctionRoomService.JoinResult>();
        for (int i = 0; i < 10; i++) {
            seats.add(join(dayOne, room, "s" + i, "Team " + i, Role.PARTICIPANT));
        }
        dayOne.startAuction(room, "host", new AuctionRoomService.SquadLimits(10, 12));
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
        assertThat(snapshot.getMinPlayersPerTeam()).isEqualTo(10);
        assertThat(snapshot.getMaxPlayersPerTeam()).isEqualTo(12);
        assertThat(snapshot.getCurrentBid()).isEqualTo(2);
        assertThat(snapshot.getHighestBidderTeamId()).isEqualTo(first.teamId());
        assertThat(snapshot.getAvailablePlayers()).anyMatch(p -> "reauction".equals(p.getSetId()));
        assertThat(snapshot.getTeams()).hasSize(10).allSatisfy(t -> {
            assertThat(t.getPlayers()).hasSize(10).allSatisfy(p -> assertThat(p.getBasePriceCr()).isEqualTo(2));
            assertThat(t.getPurseRemaining()).isEqualTo(100);
        });
        assertThatThrownBy(() -> next.claimSeat(room, "fake", "Host", Role.AUCTIONEER, null, false, account("Other")))
                .isInstanceOf(IllegalArgumentException.class);
        join(next, room, "host2", "Host", Role.AUCTIONEER);
        assertThatThrownBy(() -> join(next, room, "unknown", "Extra", Role.PARTICIPANT))
                .hasMessageContaining("full");
        assertThatThrownBy(() -> next.claimSeat(room, "fake", "Team 0", Role.PARTICIPANT, null, false, account("Team 1")))
                .isInstanceOf(IllegalArgumentException.class);
        for (int i = 0; i < 10; i++) {
            var seat = seats.get(i);
            var joined = join(next, room, "new" + i, " team " + i, Role.PARTICIPANT);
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
        assertThatThrownBy(() -> join(next, room, "duplicate", "TEAM 0", Role.PARTICIPANT))
                .isInstanceOf(AuctionRoomService.SeatOccupiedException.class);
        next.disconnect(room, "new0");
        join(next, room, "newer", "Team 0", Role.PARTICIPANT);
        assertThat(next.placeBid(room, "new0", first.teamId(), "p102", 2).accepted()).isFalse();
        assertThat(next.placeBid(room, "newer", first.teamId(), "p102", 2).accepted()).isTrue();
        next.disconnect(room, "new1");
        assertThat(next.placeBid(room, "new1", second, "p102", 3).accepted()).isFalse();
        join(next, room, "recovered", "Team 1", Role.PARTICIPANT);
        assertThat(next.placeBid(room, "recovered", second, "p102", 3).accepted()).isTrue();
        next.markPlayerSold(room, "host2");
        next.endAuction(room, "host2");
        assertThatThrownBy(() -> next.startAuction(room, "host2")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> next.resumeAuction(room, "host2")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void nineTeamRosterLocksOnStartAndRejectsDuplicateTabsUntilDisconnect() {
        for (int i = 0; i < 9; i++) {
            var player = new PlayerEntity();
            player.setId("roster" + i);
            player.setName("Player " + i);
            player.setStatus(PlayerStatus.AVAILABLE);
            players.save(player);
        }
        var service = restart();
        var created = create(service, "Owner");
        String room = created.roomId();
        join(service, room, "host", "Owner", Role.AUCTIONEER);
        assertThatThrownBy(() -> service.startAuction(room, "host")).hasMessageContaining("at least one team");
        assertThatThrownBy(() -> join(service, room, "x", "owner", Role.PARTICIPANT))
                .hasMessageContaining("auctioneer");
        assertThatThrownBy(() -> join(service, room, "host2", "Owner", Role.AUCTIONEER))
                .isInstanceOf(AuctionRoomService.SeatOccupiedException.class);

        var bunty = join(service, room, "tab1", "Bunty", Role.PARTICIPANT);
        for (int i = 1; i < 9; i++) {
            join(service, room, "team" + i, "Team " + i, Role.PARTICIPANT);
        }
        service.startAuction(room, "host", new AuctionRoomService.SquadLimits(1, 2));
        assertThatThrownBy(() -> join(service, room, "late", "New team", Role.PARTICIPANT))
                .hasMessageContaining("Registration closed");
        service.pauseAuction(room, "host");

        var tomorrow = restart();
        join(tomorrow, room, "owner", "Owner", Role.AUCTIONEER);
        assertThatThrownBy(() -> join(tomorrow, room, "late", "New team", Role.PARTICIPANT))
                .hasMessageContaining("Registration closed");
        join(tomorrow, room, "first", "Bunty", Role.PARTICIPANT);
        tomorrow.resumeAuction(room, "owner");
        assertThatThrownBy(() -> join(tomorrow, room, "other", " BUNTY ", Role.PARTICIPANT))
                .isInstanceOf(AuctionRoomService.SeatOccupiedException.class);
        tomorrow.disconnect(room, "other");
        assertThat(tomorrow.requireRoom(room).getTeamSessions()).containsEntry(bunty.teamId(), "first");
        assertThatThrownBy(() -> join(tomorrow, room, "late", "New team", Role.PARTICIPANT))
                .hasMessageContaining("Registration closed");
        tomorrow.disconnect(room, "first");
        assertThat(join(tomorrow, room, "new", "bunty", Role.PARTICIPANT).teamId())
                .isEqualTo(bunty.teamId());
        tomorrow.disconnect(room, "first");
        assertThat(tomorrow.requireRoom(room).getTeamSessions()).containsEntry(bunty.teamId(), "new");
        assertThat(teams.findByRoomId(rooms.findByRoomCode(room).orElseThrow().getId())).hasSize(9);
    }
}
