package com.ipl.backend_ipl_auction.auction;

import com.ipl.backend_ipl_auction.auction.model.PlayerStatus;
import com.ipl.backend_ipl_auction.auction.model.Role;
import com.ipl.backend_ipl_auction.auction.service.AuctionRoomService;
import com.ipl.backend_ipl_auction.auction.service.PlayerManagementService;
import com.ipl.backend_ipl_auction.auction.service.TradeService;
import com.ipl.backend_ipl_auction.auction.service.TradeService.*;
import com.ipl.backend_ipl_auction.auction.service.TradeWindows;
import com.ipl.backend_ipl_auction.auction.service.SquadHistory;
import com.ipl.backend_ipl_auction.fantasy.WeeklyPickService;
import com.ipl.backend_ipl_auction.fantasy.RoomSchedule;
import com.ipl.backend_ipl_auction.persistence.entity.PlayerEntity;
import com.ipl.backend_ipl_auction.persistence.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static com.ipl.backend_ipl_auction.auction.RoomAccounts.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static com.ipl.backend_ipl_auction.persistence.entity.TradeOfferEntity.Status.*;
import static org.assertj.core.api.Assertions.*;

@DataJpaTest(showSql = false, properties = {
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect", "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Sql(scripts = "/db/ipl-2027-dummy-fixtures.sql", executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS)
@DirtiesContext
class TradeServiceTests {
    @Autowired IplFixtureRepository fixtures;
    private final Clock clock = mock(Clock.class);
    private AuctionRoomService.JoinResult third;
    @Autowired ReplacementRepository replacements;
    @Autowired BidRepository bids;
    @Autowired WeeklyPickRepository picks;
    @Autowired BoosterPlayRepository boosters;
    @Autowired PlayerRepository players;
    @Autowired RoomRepository rooms;
    @Autowired RoomStateRepository states;
    @Autowired TeamRepository teams;
    @Autowired TeamPlayerRepository purchases;
    @Autowired TradeOfferRepository offers;
    @Autowired TradeWindowNoticeRepository notices;
    @Autowired PlatformTransactionManager manager;
    private AuctionRoomService auction;
    private TradeService trades;
    private String room;
    private AuctionRoomService.JoinResult bunty;
    private AuctionRoomService.JoinResult shunis;
    private Proposal proposal;

    private void restart() {
        auction = new AuctionRoomService(players, rooms, states, teams, purchases, bids, new TransactionTemplate(manager));
        trades = new TradeService(auction, offers, purchases, new TransactionTemplate(manager),
                new TradeWindows(fixtures, rooms, notices, 2027, clock), event -> {});
    }

    private AuctionRoomService.CreatedRoom createLegacyRoom() {
        var created = create(auction, "Host");
        var legacy = rooms.findByRoomCode(created.roomId()).orElseThrow();
        legacy.setTradeSetupPending(null);
        rooms.save(legacy);
        return created;
    }

    @Test
    void onlyTheAuctioneerCanScheduleAfterClosingAndTheScheduleSurvivesRestart() {
        var start = LocalDateTime.parse("2027-03-15T17:30");
        var end = start.plusDays(1);
        var schedule = new TradeWindows.Schedule(start, end, end.plusDays(1), end.plusDays(2));
        var created = create(auction, "Auctioneer").roomId();
        join(auction, created, "owner", "Auctioneer", Role.AUCTIONEER);
        var team = join(auction, created, "participant", "Team", Role.PARTICIPANT);
        auction.startAuction(created, "owner", new AuctionRoomService.SquadLimits(1, 3));
        assertThatThrownBy(() -> trades.scheduleTrading(created, "owner", schedule)).hasMessageContaining("auction ends");
        auction.selectNextPlayer(created, "owner", "head");
        assertThat(auction.placeBid(created, "participant", team.teamId(), "head", 2).accepted()).isTrue();
        auction.markPlayerSold(created, "owner");
        auction.endAuction(created, "owner");
        assertThatThrownBy(() -> trades.scheduleTrading(created, "participant", schedule))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> trades.propose(created, "participant", proposal)).hasMessageContaining("closed");
        assertThatThrownBy(() -> trades.scheduleTrading(created, "owner",
                new TradeWindows.Schedule(null, end, null, null))).hasMessageContaining("opening and closing");
        assertThatThrownBy(() -> trades.scheduleTrading(created, "owner",
                new TradeWindows.Schedule(start, start, null, null))).hasMessageContaining("close after");
        assertThatThrownBy(() -> trades.scheduleTrading(created, "owner",
                new TradeWindows.Schedule(start.minusDays(1), start, null, null))).hasMessageContaining("future");
        assertThatThrownBy(() -> trades.scheduleTrading(created, "owner",
                new TradeWindows.Schedule(start, end, end, null))).hasMessageContaining("second");
        assertThatThrownBy(() -> trades.scheduleTrading(created, "owner",
                new TradeWindows.Schedule(start, end, start.plusHours(1), end.plusDays(1)))).hasMessageContaining("overlap");
        assertThat(trades.list(created, "owner").window().phase()).isEqualTo(TradeWindows.Phase.AWAITING_SETUP);
        trades.scheduleTrading(created, "owner", schedule);
        assertThatThrownBy(() -> trades.scheduleTrading(created, "owner", schedule)).hasMessageContaining("already");
        restart();
        results(auction, created, "phone", "Team", Role.PARTICIPANT);
        var window = trades.list(created, "phone").window();
        assertThat(window.phase()).isEqualTo(TradeWindows.Phase.FIRST_WINDOW);
        assertThat(window.intervals()).hasSize(2);
        assertThat(window.opensAt()).isEqualTo("2027-03-15T12:00:00Z");
        assertThat(window.intervals().getLast().closesAt()).isEqualTo("2027-03-18T12:00:00Z");
    }

    @Test
    void auctioneerCanAppendAnAdjacentWindowWithoutChangingTheActiveWindow() {
        auction.endAuction(room, "host");
        var entity = rooms.findByRoomCode(room).orElseThrow();
        entity.setTradeSetupPending(true);
        rooms.save(entity);
        var start = LocalDateTime.parse("2027-03-15T17:30");
        var end = start.plusDays(1);
        trades.scheduleTrading(room, "host", new TradeWindows.Schedule(start, end, null, null));
        var first = trades.list(room, "a").window().intervals().getFirst();
        var second = new TradeWindows.Schedule(null, null, end, end.plusDays(1));
        assertThatThrownBy(() -> trades.scheduleTrading(room, "a", second))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> trades.scheduleTrading(room, "host",
                new TradeWindows.Schedule(start, end, end, end.plusDays(1)))).hasMessageContaining("already");
        assertThatThrownBy(() -> trades.scheduleTrading(room, "host",
                new TradeWindows.Schedule(null, null, end.minusMinutes(1), end.plusDays(1))))
                .hasMessageContaining("overlap");
        trades.scheduleTrading(room, "host", second);
        var window = trades.list(room, "a").window();
        assertThat(window.phase()).isEqualTo(TradeWindows.Phase.FIRST_WINDOW);
        assertThat(window.intervals()).hasSize(2);
        assertThat(window.intervals().getFirst()).isEqualTo(first);
        assertThat(window.intervals().getLast().opensAt()).isEqualTo(first.closesAt());
        var more = new TradeWindows.Schedule(List.of(
                new TradeWindows.Dates(end.plusDays(1), end.plusDays(2)),
                new TradeWindows.Dates(end.plusDays(3), end.plusDays(4))));
        assertThatThrownBy(() -> trades.scheduleTrading(room, "a", more)).isInstanceOf(IllegalStateException.class);
        trades.scheduleTrading(room, "host", more);
        assertThatThrownBy(() -> trades.scheduleTrading(room, "host", more)).hasMessageContaining("overlap");
        restart();
        results(auction, room, "phone", "Bunty", Role.PARTICIPANT);
        var intervals = trades.list(room, "phone").window().intervals();
        assertThat(intervals).hasSize(4).startsWith(first, window.intervals().getLast());
        when(clock.instant()).thenReturn(intervals.get(2).opensAt());
        assertThat(trades.list(room, "phone").window().phase()).isEqualTo(TradeWindows.Phase.OPEN);
        trades.propose(room, "phone", proposal);
        when(clock.instant()).thenReturn(intervals.get(2).closesAt());
        var gap = trades.list(room, "phone").window();
        assertThat(gap.phase()).isEqualTo(TradeWindows.Phase.SCHEDULED);
        assertThat(gap.opensAt()).isEqualTo(intervals.getLast().opensAt());
        assertThatThrownBy(() -> trades.propose(room, "phone", proposal)).hasMessageContaining("closed");
        when(clock.instant()).thenReturn(intervals.getLast().closesAt());
        assertThat(trades.list(room, "phone").window().phase()).isEqualTo(TradeWindows.Phase.CLOSED);
    }

    @Test
    void validatesTheEntireScheduleBeforePublishingOrQueuingNotices() {
        auction.endAuction(room, "host");
        var entity = rooms.findByRoomCode(room).orElseThrow();
        entity.setTradeSetupPending(true);
        rooms.save(entity);
        var start = LocalDateTime.parse("2027-03-15T17:30");
        var first = new TradeWindows.Dates(start, start.plusDays(1));
        var second = new TradeWindows.Dates(start.plusDays(1), start.plusDays(2));
        var overlap = new TradeWindows.Dates(start.plusHours(47), start.plusDays(3));
        long before = notices.count();
        assertThatThrownBy(() -> trades.scheduleTrading(room, "host", new TradeWindows.Schedule(List.of())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> trades.scheduleTrading(room, "host",
                new TradeWindows.Schedule(List.of(first, second, overlap)))).hasMessageContaining("overlap");
        assertThat(notices.count()).isEqualTo(before);
        assertThat(trades.list(room, "a").window().intervals()).isEmpty();
        var third = new TradeWindows.Dates(start.plusDays(2), start.plusDays(3));
        trades.scheduleTrading(room, "host", new TradeWindows.Schedule(List.of(first, second, third)));
        assertThat(trades.list(room, "a").window().intervals()).hasSize(3);
        assertThat(notices.count()).isEqualTo(before + 9);
    }

    @Test
    void appendsAfterTwoOldWindowsWithoutReissuingTheirEmails() {
        auction.endAuction(room, "host");
        var entity = rooms.findByRoomCode(room).orElseThrow();
        var now = clock.instant();
        entity.setTradeOpensAt(now.minusSeconds(240));
        entity.setTradeClosesAt(now.minusSeconds(180));
        entity.setSecondTradeOpensAt(now.minusSeconds(120));
        entity.setSecondTradeClosesAt(now.minusSeconds(60));
        rooms.save(entity);
        var old = trades.list(room, "a").window();
        assertThat(old.phase()).isEqualTo(TradeWindows.Phase.CLOSED);
        long before = notices.count();
        var start = LocalDateTime.parse("2027-03-15T17:30");
        trades.scheduleTrading(room, "host", new TradeWindows.Schedule(List.of(
                new TradeWindows.Dates(start, start.plusDays(1)))));
        var current = trades.list(room, "a").window();
        assertThat(current.intervals()).hasSize(3);
        assertThat(current.intervals().subList(0, 2)).isEqualTo(old.intervals());
        assertThat(current.phase()).isEqualTo(TradeWindows.Phase.OPEN);
        assertThat(notices.count()).isEqualTo(before + 3);
    }

    @Test
    void existingRoomCanAddASecondWindowAfterTheFirstCloses() {
        auction.endAuction(room, "host");
        var entity = rooms.findByRoomCode(room).orElseThrow();
        entity.setTradeOpensAt(Instant.parse("2027-03-01T08:00:00Z"));
        entity.setTradeClosesAt(Instant.parse("2027-03-10T18:00:00Z"));
        rooms.save(entity);
        var start = LocalDateTime.parse("2027-03-15T17:30");
        assertThatThrownBy(() -> trades.scheduleTrading(room, "host",
                new TradeWindows.Schedule(null, null, start.minusDays(1), start))).hasMessageContaining("future");
        trades.scheduleTrading(room, "host", new TradeWindows.Schedule(null, null, start, start.plusDays(1)));
        restart();
        results(auction, room, "phone", "Bunty", Role.PARTICIPANT);
        var window = trades.list(room, "phone").window();
        assertThat(window.phase()).isEqualTo(TradeWindows.Phase.SECOND_WINDOW);
        assertThat(window.intervals()).hasSize(2);
        assertThat(window.intervals().getFirst().closesAt()).isEqualTo("2027-03-10T18:00:00Z");
    }

    @Test
    void firstWindowAloneDoesNotReopenOnTheLegacyMidseasonSchedule() {
        auction.endAuction(room, "host");
        var entity = rooms.findByRoomCode(room).orElseThrow();
        entity.setTradeOpensAt(Instant.parse("2027-03-01T08:00:00Z"));
        entity.setTradeClosesAt(Instant.parse("2027-03-10T18:00:00Z"));
        rooms.save(entity);
        assertThat(trades.list(room, "a").window().phase()).isEqualTo(TradeWindows.Phase.CLOSED);
        when(clock.instant()).thenReturn(Instant.parse("2027-04-25T13:45:00Z"));
        assertThatThrownBy(() -> trades.openMidseason(room, "host")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> trades.propose(room, "a", proposal)).hasMessageContaining("closed");
    }

    @Test
    void customWindowsOverrideFixturesAndUseExclusiveDeadlines() {
        auction.endAuction(room, "host");
        var entity = rooms.findByRoomCode(room).orElseThrow();
        var opens = Instant.parse("2027-03-16T12:00:00Z");
        entity.setTradeOpensAt(opens);
        entity.setTradeClosesAt(opens.plusSeconds(60));
        entity.setSecondTradeOpensAt(opens.plusSeconds(120));
        entity.setSecondTradeClosesAt(opens.plusSeconds(180));
        rooms.save(entity);
        assertThat(trades.list(room, "a").window().opensAt()).isEqualTo(opens);
        assertThatThrownBy(() -> trades.propose(room, "a", proposal)).hasMessageContaining("closed");
        when(clock.instant()).thenReturn(opens);
        assertThat(trades.list(room, "a").window().phase()).isEqualTo(TradeWindows.Phase.FIRST_WINDOW);
        trades.propose(room, "a", proposal);
        when(clock.instant()).thenReturn(opens.plusSeconds(60));
        assertThat(trades.list(room, "a").window().phase()).isEqualTo(TradeWindows.Phase.SCHEDULED);
        assertThatThrownBy(() -> trades.propose(room, "a", proposal)).hasMessageContaining("closed");
        when(clock.instant()).thenReturn(opens.plusSeconds(120));
        assertThat(trades.list(room, "a").window().phase()).isEqualTo(TradeWindows.Phase.SECOND_WINDOW);
        trades.propose(room, "a", proposal);
        when(clock.instant()).thenReturn(opens.plusSeconds(180));
        assertThat(trades.list(room, "a").window().phase()).isEqualTo(TradeWindows.Phase.CLOSED);
        assertThatThrownBy(() -> trades.propose(room, "a", proposal)).hasMessageContaining("closed");
    }

    @BeforeEach
    void setup() {
        when(clock.instant()).thenReturn(Instant.parse("2027-03-15T12:00:00Z"));
        restart();
        addPlayer("extra", 1);
        addPlayer("head", 2);
        addPlayer("rao", 0.5);
        addPlayer("henry", 1);
        var created = createLegacyRoom();
        room = created.roomId();
        join(auction, room, "host", "Host", Role.AUCTIONEER);
        bunty = join(auction, room, "a", "Bunty", Role.PARTICIPANT);
        shunis = join(auction, room, "b", "Shunis", Role.PARTICIPANT);
        third = join(auction, room, "c", "Third", Role.PARTICIPANT);
        auction.startAuction(room, "host", new AuctionRoomService.SquadLimits(1, 3));
        buy("a", bunty.teamId(), "head", 2);
        buy("b", shunis.teamId(), "rao", 0.5);
        buy("c", third.teamId(), "henry", 1);
        proposal = new Proposal(shunis.teamId(), List.of("head"), List.of("rao"));
    }

    private void addPlayer(String id, double price) {
        var player = new PlayerEntity();
        player.setId(id);
        player.setName(id);
        player.setBasePriceCr(price);
        player.setFranchise("RCB");
        player.setStatus(PlayerStatus.AVAILABLE);
        players.save(player);
    }

    private void buy(String session, Long team, String id, double price) {
        auction.selectNextPlayer(room, "host", id);
        assertThat(auction.placeBid(room, session, team, id, price).accepted()).isTrue();
        auction.markPlayerSold(room, "host");
    }

    @Test
    void endedRoomRejoinsForPicksAndTradesAfterItsCatalogHasChanged() {
        buy("a", bunty.teamId(), "extra", 1);
        auction.endAuction(room, "host");
        var roomId = rooms.findByRoomCode(room).orElseThrow().getId();
        var snapshot = states.findByRoom_Id(roomId).orElseThrow();
        // Legacy rooms could end with a player still on the block.
        snapshot.setCurrentPlayerId("retired-current");
        snapshot.setCurrentBid(3.0);
        snapshot.setHighestBidderTeamId(bunty.teamId());
        snapshot.setAvailablePlayerIdsJson("retired-available");
        snapshot.setUnsoldPlayerIdsJson("retired-unsold");
        states.save(snapshot);
        players.deleteById("head");
        restart();

        assertThatThrownBy(() -> auction.claimSeat(room, "bad", "Bunty", Role.PARTICIPANT, null, true, account("Other")))
                .hasMessageContaining("Google account");
        var joined = results(auction, room, "phone", "Bunty", Role.PARTICIPANT);
        assertThat(joined.teamId()).isEqualTo(bunty.teamId());
        var state = auction.requireRoom(room);
        assertThat(state.getAvailablePlayers()).isEmpty();
        assertThat(state.getUnsoldPlayers()).isEmpty();
        assertThat(state.getCurrentPlayer()).isNull();
        assertThat(state.getCurrentBid()).isZero();
        assertThat(state.getHighestBidderTeamId()).isNull();
        var team = state.getTeams().get(bunty.teamId());
        assertThat(team.getPurseRemaining()).isEqualTo(117);
        assertThat(team.getPlayers()).extracting("id").containsExactlyInAnyOrder("head", "extra");
        var weekly = new WeeklyPickService(auction, picks, boosters, replacements, new TransactionTemplate(manager),
                new RoomSchedule(rooms, fixtures, boosters, picks, 2027, clock));
        var week = "2027-03-22";
        var selection = new WeeklyPickService.Selection(week, "head", "extra");
        assertThat(weekly.schedule(room, "phone", selection).selections()).containsExactly(selection);
        var id = trades.propose(room, "phone", proposal);
        assertThat(trades.list(room, "phone").offers()).extracting(Offer::id).containsExactly(id);
        assertThat(states.findByRoom_Id(roomId).orElseThrow().getAvailablePlayerIdsJson()).isEqualTo("retired-available");
    }

    @Test
    void replacingOnePlayerPreservesMissingPoolIdsForCatalogRecovery() {
        auction.endAuction(room, "host");
        var roomId = rooms.findByRoomCode(room).orElseThrow().getId();
        var snapshot = states.findByRoom_Id(roomId).orElseThrow();
        snapshot.setAvailablePlayerIdsJson("retired,extra");
        snapshot.setReauctionPlayerIds("extra");
        snapshot.setUnsoldPlayerIdsJson("absent");
        states.save(snapshot);
        restart();

        results(auction, room, "host2", "Host", Role.AUCTIONEER);
        var managerService = new PlayerManagementService(auction, purchases, replacements, trades,
                new TransactionTemplate(manager));
        managerService.change(room, "host2", new PlayerManagementService.Change(
                PlayerManagementService.Action.REPLACE, bunty.teamId(), "head", "extra", null));
        var saved = states.findByRoom_Id(roomId).orElseThrow();
        assertThat(saved.getAvailablePlayerIdsJson()).isEqualTo("retired");
        assertThat(saved.getReauctionPlayerIds()).isEmpty();
        assertThat(saved.getUnsoldPlayerIdsJson()).isEqualTo("absent");

        addPlayer("retired", 1);
        addPlayer("absent", 1);
        restart();
        var restored = auction.requireRoom(room);
        assertThat(restored.getAvailablePlayers()).extracting("id").containsExactly("retired");
        assertThat(restored.getUnsoldPlayers()).extracting("id").containsExactly("absent");
        assertThat(restored.getTeams().get(bunty.teamId()).getPlayers()).extracting("id").containsExactly("extra");
    }

    @Test
    void onlyRecipientCanAcceptAndOwnershipSurvivesRestart() {
        assertThatThrownBy(() -> trades.propose(room, "a", proposal)).hasMessageContaining("after");
        auction.endAuction(room, "host");
        long id = trades.propose(room, "a", proposal);
        assertThat(trades.list(room, "c").offers()).isEmpty();
        assertThatThrownBy(() -> trades.propose(room, "a", proposal)).hasMessageContaining("pending");
        assertThatThrownBy(() -> trades.propose(room, "host", proposal)).hasMessageContaining("participant");
        assertThatThrownBy(() -> trades.propose(room, "c", proposal)).hasMessageContaining("squads");
        var accept = new Decision(id, Action.ACCEPT);
        assertThatThrownBy(() -> trades.decide(room, "a", accept)).hasMessageContaining("cannot");
        assertThatThrownBy(() -> trades.decide(room, "c", accept)).hasMessageContaining("cannot");
        long conflict = trades.propose(room, "c", new Proposal(bunty.teamId(), List.of("henry"), List.of("head")));
        assertThat(purchases.findByTeamIdAndPlayerId(bunty.teamId(), "head")).isPresent();

        restart();
        results(auction, room, "b2", "Shunis", Role.PARTICIPANT);
        assertThat(trades.list(room, "b2").offers()).extracting(Offer::status).containsExactly(PENDING);
        trades.decide(room, "b2", accept);
        results(auction, room, "c2", "Third", Role.PARTICIPANT);
        trades.decide(room, "c2", new Decision(id, Action.APPROVE));
        assertThatThrownBy(() -> trades.decide(room, "b2", accept)).hasMessageContaining("closed");
        assertThat(offers.findById(conflict).orElseThrow().getStatus()).isEqualTo(EXPIRED);
        assertThat(offers.findById(id).orElseThrow().getStatus()).isEqualTo(ACCEPTED);
        assertThat(auction.requireRoom(room).getTeams().get(bunty.teamId()).getPlayers().getFirst().getId()).isEqualTo("rao");
        restart();
        var squads = auction.requireRoom(room).getTeams();
        assertThat(squads.get(bunty.teamId()).getPurseRemaining()).isEqualTo(118);
        assertThat(squads.get(shunis.teamId()).getPurseRemaining()).isEqualTo(119.5);
        assertThat(squads.get(bunty.teamId()).getPlayers().getFirst().getSoldPriceCr()).isEqualTo(0.5);
        assertThat(squads.get(shunis.teamId()).getPlayers().getFirst().getId()).isEqualTo("head");
        assertThat(purchases.findByTeamIdAndPlayerId(shunis.teamId(), "head").orElseThrow().getOriginalTeamId())
                .isEqualTo(bunty.teamId());
    }

    @Test
    void declineAndWithdrawalPreserveSquads() {
        auction.endAuction(room, "host");
        long id = trades.propose(room, "a", proposal);
        assertThatThrownBy(() -> trades.decide(room, "b", new Decision(id, Action.WITHDRAW))).hasMessageContaining("cannot");
        trades.decide(room, "b", new Decision(id, Action.DECLINE));
        long retry = trades.propose(room, "a", proposal);
        trades.decide(room, "a", new Decision(retry, Action.WITHDRAW));
        assertThat(trades.list(room, "a").offers()).extracting(Offer::status).containsExactly(WITHDRAWN, DECLINED);
        assertThat(purchases.findByTeamIdAndPlayerId(bunty.teamId(), "head")).isPresent();
        assertThat(purchases.findByTeamIdAndPlayerId(shunis.teamId(), "rao")).isPresent();
    }

    @Test
    void oneForTwoWaitsForConsentAndRestoresEveryPurchaseAfterRestart() {
        buy("b", shunis.teamId(), "extra", 1);
        auction.endAuction(room, "host");
        var multiple = new Proposal(shunis.teamId(), List.of("head"), List.of("rao", "extra"));
        assertThatThrownBy(() -> trades.propose(room, "a",
                new Proposal(shunis.teamId(), List.of("head", "head"), List.of("rao"))))
                .hasMessageContaining("distinct");
        long id = trades.propose(room, "a", multiple);
        assertThatThrownBy(() -> trades.decide(room, "c", new Decision(id, Action.APPROVE)))
                .hasMessageContaining("cannot");
        trades.decide(room, "b", new Decision(id, Action.ACCEPT));
        assertThatThrownBy(() -> trades.decide(room, "b", new Decision(id, Action.APPROVE)))
                .hasMessageContaining("other teams");
        assertThatThrownBy(() -> trades.decide(room, "host", new Decision(id, Action.APPROVE)))
                .hasMessageContaining("participant");
        assertThat(trades.list(room, "c").offers().getFirst().voting()).isTrue();
        assertThat(purchases.findByTeamIdAndPlayerId(bunty.teamId(), "head")).isPresent();
        trades.decide(room, "c", new Decision(id, Action.APPROVE));
        restart();
        var squads = auction.requireRoom(room).getTeams();
        assertThat(squads.get(bunty.teamId()).getPlayers()).extracting("id").containsExactlyInAnyOrder("rao", "extra");
        assertThat(squads.get(shunis.teamId()).getPlayers()).extracting("id").containsExactly("head");
        assertThat(squads.get(bunty.teamId()).getPurseRemaining()).isEqualTo(118);
        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            var history = new SquadHistory(offers, replacements);
            var old = history.at(rooms.findByRoomCode(room).orElseThrow(), clock.instant().minusSeconds(1));
            assertThat(old.get(bunty.teamId())).containsExactly("head");
            assertThat(old.get(shunis.teamId())).containsExactlyInAnyOrder("rao", "extra");
        });
    }

    @Test
    void cutoffIsSixPmIstAndOnlyHostCanConfirmMidseasonBeforeMatch36() {
        auction.endAuction(room, "host");
        when(clock.instant()).thenReturn(Instant.parse("2027-03-27T12:29:59Z"));
        var id = trades.propose(room, "a", proposal);
        when(clock.instant()).thenReturn(Instant.parse("2027-03-27T12:30:00Z"));
        assertThatThrownBy(() -> trades.decide(room, "b", new Decision(id, Action.ACCEPT))).hasMessageContaining("closed");
        assertThat(offers.findById(id).orElseThrow().getStatus()).isEqualTo(EXPIRED);
        assertThatThrownBy(() -> trades.propose(room, "a", proposal)).hasMessageContaining("closed");
        assertThatThrownBy(() -> trades.openMidseason(room, "host")).hasMessageContaining("match 35");

        when(clock.instant()).thenReturn(Instant.parse("2027-04-25T13:45:00Z"));
        assertThatThrownBy(() -> trades.propose(room, "a", proposal)).hasMessageContaining("closed");
        assertThatThrownBy(() -> trades.openMidseason(room, "a")).hasMessageContaining("auctioneer");
        trades.openMidseason(room, "host");
        assertThatThrownBy(() -> trades.openMidseason(room, "host")).hasMessageContaining("once");
        restart();
        results(auction, room, "a", "Bunty", Role.PARTICIPANT);
        results(auction, room, "b", "Shunis", Role.PARTICIPANT);
        long accepted = trades.propose(room, "a", proposal);
        trades.decide(room, "b", new Decision(accepted, Action.ACCEPT));
        when(clock.instant()).thenReturn(Instant.parse("2027-04-25T14:00:00Z"));
        assertThatThrownBy(() -> trades.propose(room, "a", proposal)).hasMessageContaining("closed");
        when(clock.instant()).thenReturn(Instant.parse("2027-04-25T19:44:59Z"));
        restart();
        trades.settleExpired();
        assertThat(offers.findById(accepted).orElseThrow().getStatus()).isEqualTo(PENDING);
        when(clock.instant()).thenReturn(Instant.parse("2027-04-25T19:45:00Z"));
        trades.settleExpired();
        trades.settleExpired();
        var done = offers.findById(accepted).orElseThrow();
        assertThat(done.getStatus()).isEqualTo(ACCEPTED);
        assertThat(done.getAutomaticApprovals()).isOne();
        assertThat(purchases.findByTeamIdAndPlayerId(bunty.teamId(), "rao")).isPresent();
    }

    @Test
    void squadLimitsProtectStartBidsCompletionAndUnevenTrades() {
        for (int i = 0; i < 7; i++) addPlayer("limit" + i, 1);
        var created = createLegacyRoom();
        room = created.roomId();
        join(auction, room, "host", "Host", Role.AUCTIONEER);
        var a = join(auction, room, "a", "Bunty", Role.PARTICIPANT).teamId();
        var b = join(auction, room, "b", "Shunis", Role.PARTICIPANT).teamId();
        var initial = auction.toDto(auction.requireRoom(room));
        assertThat(initial.getMinPlayersPerTeam()).isEqualTo(20);
        assertThat(initial.getMaxPlayersPerTeam()).isEqualTo(25);
        var limits = new AuctionRoomService.SquadLimits(2, 3);
        assertThatThrownBy(() -> auction.startAuction(room, "a", limits)).hasMessageContaining("auctioneer");
        assertThatThrownBy(() -> auction.startAuction(room, "host", new AuctionRoomService.SquadLimits(4, 3)))
                .hasMessageContaining("minimum");
        assertThatThrownBy(() -> auction.startAuction(room, "host", new AuctionRoomService.SquadLimits(500, 501)))
                .hasMessageContaining("Too few");
        auction.startAuction(room, "host", limits);
        buy("a", a, "limit0", 1);
        buy("a", a, "limit1", 1);
        buy("b", b, "limit2", 1);
        assertThatThrownBy(() -> auction.endAuction(room, "host")).hasMessageContaining("Shunis");
        buy("b", b, "limit3", 1);
        buy("b", b, "limit4", 1);
        auction.selectNextPlayer(room, "host", "limit5");
        assertThat(auction.placeBid(room, "b", b, "limit5", 1).reason()).contains("full");
        assertThatThrownBy(() -> auction.endAuction(room, "host")).hasMessageContaining("current player");
        auction.markPlayerUnsold(room, "host");
        auction.endAuction(room, "host");
        var invalid = new Proposal(b, List.of("limit0", "limit1"), List.of("limit2"));
        assertThatThrownBy(() -> trades.propose(room, "a", invalid)).hasMessageContaining("squad size");
        var valid = new Proposal(b, List.of("limit0"), List.of("limit2", "limit3"));
        var id = trades.propose(room, "a", valid);
        trades.decide(room, "b", new Decision(id, Action.ACCEPT));
        assertThat(auction.requireRoom(room).getTeams().get(a).getPlayers()).hasSize(3);
        assertThat(auction.requireRoom(room).getTeams().get(b).getPlayers()).hasSize(2);
    }

    @Test
    void noAutomaticOwnerConsentAndNoTradingWithoutFixtures() {
        auction.endAuction(room, "host");
        long id = trades.propose(room, "a", proposal);
        when(clock.instant()).thenReturn(Instant.parse("2027-03-16T18:00:00Z"));
        trades.settleExpired();
        assertThat(offers.findById(id).orElseThrow().getStatus()).isEqualTo(PENDING);
        var missing = new TradeService(auction, offers, purchases, new TransactionTemplate(manager),
                new TradeWindows(fixtures, rooms, notices, 2099, clock), event -> {});
        assertThatThrownBy(() -> missing.propose(room, "a", proposal)).hasMessageContaining("closed");
        assertThatThrownBy(() -> missing.decide(room, "b", new Decision(id, Action.ACCEPT)))
                .hasMessageContaining("closed");
    }

    private long fullRoomVote() {
        for (int i = 0; i < 10; i++) addPlayer("vote" + i, 1);
        var created = createLegacyRoom();
        room = created.roomId();
        join(auction, room, "host", "Host", Role.AUCTIONEER);
        var ids = new ArrayList<Long>();
        for (int i = 0; i < 10; i++) {
            ids.add(join(auction, room, "s" + i, "Team" + i, Role.PARTICIPANT).teamId());
        }
        auction.startAuction(room, "host", new AuctionRoomService.SquadLimits(1, 1));
        for (int i = 0; i < 10; i++) buy("s" + i, ids.get(i), "vote" + i, 1);
        auction.endAuction(room, "host");
        var proposal = new Proposal(ids.get(1), List.of("vote0"), List.of("vote1"));
        long id = trades.propose(room, "s0", proposal);
        trades.decide(room, "s1", new Decision(id, Action.ACCEPT));
        return id;
    }

    @Test
    void tenTeamsNeedFiveDistinctYesVotesEvenWithOfflineTeams() {
        long id = fullRoomVote();
        auction.disconnect(room, "s9");
        var board = trades.list(room, "s2");
        assertThat(board.eligible()).isEqualTo(8);
        assertThat(board.required()).isEqualTo(5);
        var approve = new Decision(id, Action.APPROVE);
        assertThatThrownBy(() -> trades.decide(room, "s0", approve)).hasMessageContaining("other teams");
        for (int i = 2; i < 6; i++) trades.decide(room, "s" + i, approve);
        assertThat(offers.findById(id).orElseThrow().getStatus()).isEqualTo(PENDING);
        assertThatThrownBy(() -> trades.decide(room, "s2", approve)).hasMessageContaining("already");
        trades.decide(room, "s6", approve);
        assertThat(offers.findById(id).orElseThrow().getStatus()).isEqualTo(ACCEPTED);
    }

    @Test
    void fourRejectionsBlockAMajorityAndThreeDoNot() {
        long id = fullRoomVote();
        for (int i = 2; i < 6; i++) trades.decide(room, "s" + i, new Decision(id, Action.REJECT));
        assertThat(offers.findById(id).orElseThrow().getStatus()).isEqualTo(DECLINED);
        long next = fullRoomVote();
        for (int i = 2; i < 5; i++) trades.decide(room, "s" + i, new Decision(next, Action.REJECT));
        when(clock.instant()).thenReturn(Instant.parse("2027-03-15T18:00:00Z"));
        restart();
        trades.settleExpired();
        var result = offers.findById(next).orElseThrow();
        assertThat(result.getStatus()).isEqualTo(ACCEPTED);
        assertThat(result.getAutomaticApprovals()).isEqualTo(5);
    }
}
