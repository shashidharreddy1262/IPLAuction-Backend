package com.ipl.backend_ipl_auction.fantasy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ipl.backend_ipl_auction.auction.dto.TeamResultDto;
import com.ipl.backend_ipl_auction.auction.model.Player;
import com.ipl.backend_ipl_auction.auction.model.Role;
import com.ipl.backend_ipl_auction.auction.service.*;
import com.ipl.backend_ipl_auction.auction.service.PlayerManagementService.Change;
import com.ipl.backend_ipl_auction.fantasy.WeeklyPickService.Selection;
import com.ipl.backend_ipl_auction.persistence.entity.TradeOfferEntity;
import com.ipl.backend_ipl_auction.persistence.repository.*;
import com.ipl.backend_ipl_auction.rest.RoomRestController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.ipl.backend_ipl_auction.auction.service.PlayerManagementService.Action.*;
import static org.assertj.core.api.Assertions.*;

@DataJpaTest(showSql = false, properties = {
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect", "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Import({AuctionRoomService.class, TradeService.class, SquadHistory.class, RoomRestController.class,
        LeaderboardService.class, PlayerManagementService.class, WeeklyPickService.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class AuctionSeasonTests {
    @Autowired AuctionRoomService rooms;
    @Autowired TradeService trades;
    @Autowired RoomRestController results;
    @Autowired PlayerManagementService manager;
    @Autowired LeaderboardService leaderboard;
    @Autowired WeeklyPickService picks;
    @Autowired PlayerRepository catalog;
    @Autowired RoomRepository roomRepository;
    @Autowired RoomStateRepository states;
    @Autowired TeamRepository teams;
    @Autowired TeamPlayerRepository purchases;
    @Autowired BidRepository bids;
    @Autowired WeeklyPickRepository selections;
    @Autowired TransactionTemplate transactions;

    private String room;
    private Long bunty;
    private Long shunis;

    private Player player(String id, String name) {
        return Player.builder().id(id).name(name).role("Batter").basePriceCr(1).setNumber(4).build();
    }

    @BeforeEach
    void setUp() {
        var created = rooms.createRoom(null);
        room = created.roomId();
        rooms.registerTeam(room, "host", "Host", Role.AUCTIONEER, created.code());
        bunty = rooms.registerTeam(room, "a", "Bunty", Role.PARTICIPANT, null).teamId();
        shunis = rooms.registerTeam(room, "b", "Shunis", Role.PARTICIPANT, null).teamId();
        for (var p : List.of(player("v", "Virat"), player("r", "Rajat"), player("t", "Travis"), player("j", "Joe"))) {
            manager.change(room, "host", new Change(ADD, null, null, null, p));
        }
    }

    private void endAuction() {
        rooms.startAuction(room, "host");
        for (String id : List.of("v", "r", "t")) {
            rooms.selectNextPlayer(room, "host", id);
            assertThat(rooms.placeBid(room, "a", bunty, id, 1).accepted()).isTrue();
            if (id.equals("t")) {
                assertThat(rooms.placeBid(room, "b", shunis, id, 2).accepted()).isTrue();
                assertThat(rooms.placeBid(room, "a", bunty, id, 3).accepted()).isTrue();
                assertThat(rooms.placeBid(room, "b", shunis, id, 4).accepted()).isTrue();
                assertThat(rooms.placeBid(room, "a", bunty, id, 200).accepted()).isFalse();
            }
            rooms.markPlayerSold(room, "host");
        }
        rooms.endAuction(room, "host");
    }

    @Test
    void onlyHostCanChangeThisRoomsPoolAndChangesSurviveRestart() {
        var edit = new Change(EDIT, null, "v", null, player("ignored", "Kohli").toBuilder().setNumber(7).build());
        assertThatThrownBy(() -> manager.change(room, "b", edit)).hasMessageContaining("auctioneer");
        manager.change(room, "host", edit);
        assertThatThrownBy(() -> manager.change(room, "host", new Change(ADD, null, null, null, player("v", "Dup"))))
                .hasMessageContaining("already exists");
        manager.change(room, "host", new Change(REMOVE, null, "j", null, null));
        manager.change(room, "host", new Change(REPLACE, null, "t", null, player("s", "Steve")));
        var restarted = new AuctionRoomService(catalog, roomRepository, states, teams, purchases, bids, transactions);
        var players = restarted.requireRoom(room).getAvailablePlayers();
        assertThat(players).extracting(Player::getId).contains("v", "s").doesNotContain("j", "t");
        assertThat(players).filteredOn(p -> p.getId().equals("v")).singleElement().satisfies(p -> {
            assertThat(p.getSetNumber()).isEqualTo(7);
            assertThat(p.getName()).isEqualTo("Kohli");
        });
        assertThat(rooms.requireRoom(rooms.createRoom(null).roomId()).getAvailablePlayers())
                .extracting(Player::getId).doesNotContain("v", "s");
        rooms.startAuction(room, "host");
        assertThatThrownBy(() -> manager.change(room, "host", edit)).hasMessageContaining("before");
    }

    private TeamResultDto result() {
        return results.getRoomResults(room.toUpperCase()).getBody().getTeams().stream()
                .filter(t -> t.getId().equals(bunty)).findFirst().orElseThrow();
    }

    @Test
    void countsFortyDistinctPlayersAndNamesAllFifteenMisses() {
        for (int i = 0; i < 40; i++) {
            manager.change(room, "host", new Change(ADD, null, null, null, player("x" + i, "Player " + i)));
        }
        rooms.startAuction(room, "host");
        for (int i = 0; i < 40; i++) {
            String id = "x" + i;
            rooms.selectNextPlayer(room, "host", id);
            assertThat(rooms.placeBid(room, "a", bunty, id, 1).accepted()).isTrue();
            if (i < 15) assertThat(rooms.placeBid(room, "b", shunis, id, 2).accepted()).isTrue();
            rooms.markPlayerSold(room, "host");
        }
        rooms.endAuction(room, "host");
        var summary = result();
        assertThat(summary.getPlayersBidFor()).isEqualTo(40);
        assertThat(summary.getPlayersBought()).isEqualTo(25);
        assertThat(summary.getPlayersMissed()).isEqualTo(15);
        assertThat(summary.getMissedPlayers()).extracting(TeamResultDto.MissedPlayer::name)
                .containsExactlyElementsOf(java.util.stream.IntStream.range(0, 15).mapToObj(i -> "Player " + i).toList());
    }

    @Test
    void aNewInjuryReplacementKeepsTheWinningBidAndDoesNotInheritCaptaincy() {
        endAuction();
        var week = picks.schedule(room, "a", null).currentWeek();
        picks.schedule(room, "a", new Selection(week, "v", "r"));
        manager.change(room, "host", new Change(REPLACE, bunty, "v", null, player("j2", "Ajay")));
        assertThat(result().getPlayersBought()).isEqualTo(2);
        assertThat(result().getPlayersMissed()).isEqualTo(1);
        assertThat(purchases.findByTeamIdAndPlayerId(bunty, "j2").orElseThrow().getPrice()).isEqualTo(1);
        assertThat(purchases.findByTeamIdAndPlayerId(bunty, "v")).isEmpty();
        assertThatThrownBy(() -> picks.schedule(room, "a", new Selection(week, "v", "r")))
                .hasMessageContaining("own squad");
        picks.schedule(room, "a", new Selection(week, "j2", "r"));
        assertThat(picks.schedule(room, "a", null).selections()).containsExactly(new Selection(week, "j2", "r"));
    }

    @Test
    void tradedAndReplacedPlayersDoNotRewriteDistinctBidsOrOldMatchOwners() {
        endAuction();
        var swap = trades.propose(room, "a", new TradeService.Proposal(shunis, "v", "t"));
        trades.decide(room, "b", new TradeService.Decision(swap, TradeService.Action.ACCEPT));
        trades.propose(room, "b", new TradeService.Proposal(bunty, "v", "t"));
        var replace = new Change(REPLACE, bunty, "t", "j", null);
        assertThatThrownBy(() -> manager.change(room, "a", replace)).hasMessageContaining("auctioneer");
        assertThatThrownBy(() -> manager.change(room, "host", new Change(REPLACE, bunty, "t", "v", null)))
                .hasMessageContaining("unavailable");
        manager.change(room, "host", replace);
        assertThat(trades.list(room, "a").getFirst().getStatus()).isEqualTo(TradeOfferEntity.Status.EXPIRED);
        assertThat(result().getPlayersBidFor()).isEqualTo(3);
        assertThat(result().getPlayersBought()).isEqualTo(2);
        assertThat(result().getPlayersMissed()).isOne();
        assertThat(result().getMissedPlayers()).containsExactly(new TeamResultDto.MissedPlayer("t", "Travis", 3));
        assertThat(result().getPurseRemainingCr()).isEqualTo(118);
        assertThat(purchases.findByTeamIdAndPlayerId(bunty, "j").orElseThrow().getPrice()).isEqualTo(4);
        assertThat(points(Instant.EPOCH, 100)).isEqualTo(300);
        assertThat(points(Instant.now().plusSeconds(10), 100)).isEqualTo(110);
    }

    private double points(Instant kickoff, int rajat) {
        var scores = List.of(new FantasyRuleEngine.PlayerScore("external", "Virat", 200, 0, 0, 0, 200),
                new FantasyRuleEngine.PlayerScore("r", "Rajat", rajat, 0, 0, 0, rajat),
                new FantasyRuleEngine.PlayerScore("j", "Joe", 10, 0, 0, 0, 10));
        var report = new MatchSyncScheduler.Report(UUID.randomUUID(), "Match", false, true, scores, kickoff);
        return leaderboard.rank(report, room, Map.of("external", "v")).stream()
                .filter(entry -> entry.teamId().equals(bunty)).findFirst().orElseThrow().points();
    }

    @Test
    void appliesOnlyTheLastValidPairAtMatchStartAndKeepsHalfPoints() {
        assertThatThrownBy(() -> picks.schedule(room, "a", null)).hasMessageContaining("after");
        endAuction();
        String week = picks.schedule(room, "a", null).currentWeek();
        var selection = new Selection(week, "v", "r");
        assertThatThrownBy(() -> picks.schedule(room, "host", selection)).hasMessageContaining("participant");
        assertThatThrownBy(() -> picks.schedule(room, "b", selection)).hasMessageContaining("own squad");
        assertThatThrownBy(() -> picks.schedule(room, "a", new Selection(week, "v", "v"))).hasMessageContaining("different");
        var past = LocalDate.parse(week).minusWeeks(1).toString();
        assertThatThrownBy(() -> picks.schedule(room, "a", new Selection(past, "v", "r"))).hasMessageContaining("Monday");
        picks.schedule(room, "a", selection);
        assertThat(picks.schedule(room, "b", null).selections()).isEmpty();
        picks.schedule(room, "a", new Selection(week, "r", "v"));
        var rows = selections.findByTeamIdOrderByIdDesc(bunty);
        Instant first = LocalDate.parse(week).atStartOfDay(WeeklyPickService.INDIA).toInstant();
        rows.getLast().setEffectiveAt(first.plusSeconds(1));
        rows.getFirst().setEffectiveAt(first.plusSeconds(3));
        selections.saveAll(rows);
        assertThat(points(first, 100)).isEqualTo(300);
        assertThat(points(first.plusSeconds(2), 100)).isEqualTo(550);
        assertThat(points(first.plusSeconds(2), 101)).isEqualTo(551.5);
        assertThat(points(first.plusSeconds(4), 100)).isEqualTo(500);
        assertThat(points(first.plusSeconds(7 * 86400), 100)).isEqualTo(300);
    }

    @Test
    void gmtMatchTimeDeterminesIndianWeekRegardlessOfProcessingTime() throws Exception {
        String json = """
                {"processedAt":"2026-03-31T18:00:00Z","data":{"dateTimeGMT":"2026-03-29T18:30:00",
                "id":"5a984dfc-39ac-4833-9d0b-5b080533c12e"}}
                """;
        var report = MatchSyncScheduler.Report.from(new ObjectMapper().readTree(json), false, List.of());
        assertThat(WeeklyPickService.weekOf(report.kickoff())).isEqualTo("2026-03-30");
        assertThat(WeeklyPickService.weekOf(report.kickoff().minusSeconds(1))).isEqualTo("2026-03-23");
    }
}
