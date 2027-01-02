package com.ipl.backend_ipl_auction.fantasy;

import com.ipl.backend_ipl_auction.auction.model.League;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ipl.backend_ipl_auction.auction.dto.TeamResultDto;
import com.ipl.backend_ipl_auction.auction.model.Player;
import com.ipl.backend_ipl_auction.auction.model.Role;
import com.ipl.backend_ipl_auction.auction.service.*;
import com.ipl.backend_ipl_auction.auction.service.PlayerManagementService.Change;
import com.ipl.backend_ipl_auction.fantasy.FixtureController.PickDeadlines;
import com.ipl.backend_ipl_auction.fantasy.WeeklyPickService.Selection;
import com.ipl.backend_ipl_auction.persistence.entity.PlayerEntity;
import com.ipl.backend_ipl_auction.persistence.entity.RoomWeek;
import com.ipl.backend_ipl_auction.persistence.entity.TeamPlayerEntity;
import com.ipl.backend_ipl_auction.persistence.entity.TradeOfferEntity;
import com.ipl.backend_ipl_auction.auction.model.PlayerStatus;
import com.ipl.backend_ipl_auction.persistence.repository.*;
import com.ipl.backend_ipl_auction.rest.RoomRestController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.ipl.backend_ipl_auction.auction.RoomAccounts.*;
import static com.ipl.backend_ipl_auction.auction.service.PlayerManagementService.Action.*;
import static org.assertj.core.api.Assertions.*;

@DataJpaTest(showSql = false, properties = {
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect", "spring.jpa.hibernate.ddl-auto=create-drop"
})
@org.springframework.boot.context.properties.EnableConfigurationProperties(FantasyRuleEngine.class)
@Import({AuctionRoomService.class, TradeService.class, SquadHistory.class, RoomRestController.class,
        LeaderboardService.class, PlayerManagementService.class, WeeklyPickService.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Sql(scripts = "/db/ipl-2027-dummy-fixtures.sql",
        executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS)
class AuctionSeasonTests {
    @TestConfiguration
    static class TestSeason {
        @Bean
        RoomSchedule calendar(RoomRepository rooms, IplFixtureRepository fixtures, BoosterPlayRepository boosters,
                              WeeklyPickRepository picks) {
            return new RoomSchedule(rooms, fixtures, boosters, picks, 2027,
                    Clock.fixed(Instant.parse("2027-03-29T12:59:59Z"), ZoneOffset.UTC));
        }

        @Bean
        TradeWindows tradeWindows(IplFixtureRepository fixtures, RoomRepository rooms, TradeWindowNoticeRepository notices) {
            var clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
            return new TradeWindows(fixtures, rooms, notices, 2027, clock);
        }
    }

    @Autowired AuctionRoomService rooms;
    @Autowired TradeService trades;
    @Autowired RoomRestController results;
    @Autowired PlayerManagementService manager;
    @Autowired LeaderboardService leaderboard;
    @Autowired WeeklyPickService picks;
    @Autowired RoomSchedule calendar;
    @Autowired PlayerRepository catalog;
    @Autowired RoomRepository roomRepository;
    @Autowired RoomStateRepository states;
    @Autowired TeamRepository teams;
    @Autowired TeamPlayerRepository purchases;
    @Autowired BidRepository bids;
    @Autowired WeeklyPickRepository selections;
    @Autowired IplFixtureRepository fixtures;
    @Autowired BoosterPlayRepository boosters;
    @Autowired ReplacementRepository replacements;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactions;

    private String room;
    private Long bunty;
    private Long shunis;

    private Player player(String id, String name) {
        var franchise = switch (id) {
            case "v", "j2" -> "RR";
            case "r" -> "KKR";
            case "t" -> "CSK";
            default -> null;
        };
        return Player.builder().id(id).name(name).role("Batter").basePriceCr(1).setNumber(4).franchise(franchise).build();
    }

    private WeeklyPickService picksAt(String instant) {
        var clock = Clock.fixed(Instant.parse(instant), ZoneOffset.UTC);
        var schedule = new RoomSchedule(roomRepository, fixtures, boosters, selections, 2027, clock);
        return new WeeklyPickService(rooms, selections, boosters, replacements, transactions, schedule);
    }

    @BeforeEach
    void setUp() {
        var created = create(rooms, "Host");
        room = created.roomId();
        join(rooms, room, "host", "Host", Role.AUCTIONEER);
        bunty = join(rooms, room, "a", "Bunty", Role.PARTICIPANT).teamId();
        shunis = join(rooms, room, "b", "Shunis", Role.PARTICIPANT).teamId();
        for (var p : List.of(player("v", "Virat"), player("r", "Rajat"), player("t", "Travis"), player("j", "Joe"))) {
            manager.change(room, "host", new Change(ADD, null, null, null, p));
        }
    }

    private void endAuction() {
        rooms.startAuction(room, "host", new AuctionRoomService.SquadLimits(1, 25));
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
        assertThat(rooms.requireRoom(create(rooms, "Host").roomId()).getAvailablePlayers())
                .extracting(Player::getId).doesNotContain("v", "s");
        rooms.startAuction(room, "host", new AuctionRoomService.SquadLimits(1, 25));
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
        rooms.startAuction(room, "host", new AuctionRoomService.SquadLimits(1, 25));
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
    void oldPurchasesWithoutBidHistoryUseCatalogBasePricesInResultsAndRestoredSquads() {
        var legacy = new PlayerEntity();
        legacy.setId("legacy-" + room);
        legacy.setName("Legacy bowler");
        legacy.setRole("Bowler");
        legacy.setBasePriceCr(0.75);
        legacy.setStatus(PlayerStatus.AVAILABLE);
        catalog.save(legacy);
        var purchase = new TeamPlayerEntity();
        purchase.setPlayerId(legacy.getId());
        purchase.setPlayerName(legacy.getName());
        purchase.setPlayerRole(legacy.getRole());
        purchase.setPrice(9.25);
        purchase.setTeam(teams.findById(bunty).orElseThrow());
        purchases.save(purchase);

        var player = result().getPlayers().getFirst();
        assertThat(player.getBasePriceCr()).isEqualTo(0.75);
        assertThat(player.getSoldPriceCr()).isEqualTo(9.25);
        assertThat(player.getRole()).isEqualTo("Bowler");
        var restarted = new AuctionRoomService(catalog, roomRepository, states, teams, purchases, bids, transactions);
        var restored = restarted.requireRoom(room).getTeams().get(bunty).getPlayers().getFirst();
        assertThat(restored.getBasePriceCr()).isEqualTo(0.75);
        assertThat(restored.getSoldPriceCr()).isEqualTo(9.25);
    }

    @Test
    void onlyTheLastLosingBidderIsRunnerUpAndAllBiddersKeepTheirHighestPrice() {
        var third = join(rooms, room, "c", "Third", Role.PARTICIPANT).teamId();
        rooms.startAuction(room, "host", new AuctionRoomService.SquadLimits(1, 25));
        rooms.selectNextPlayer(room, "host", "t");
        assertThat(rooms.placeBid(room, "a", bunty, "t", 1).accepted()).isTrue();
        assertThat(rooms.placeBid(room, "b", shunis, "t", 18).accepted()).isTrue();
        assertThat(rooms.placeBid(room, "a", bunty, "t", 18.1).accepted()).isTrue();
        assertThat(rooms.placeBid(room, "c", third, "t", 18.2).accepted()).isTrue();
        rooms.markPlayerSold(room, "host");
        for (String id : List.of("v", "r")) {
            rooms.selectNextPlayer(room, "host", id);
            boolean first = id.equals("v");
            assertThat(rooms.placeBid(room, first ? "a" : "b", first ? bunty : shunis, id, 1).accepted()).isTrue();
            rooms.markPlayerSold(room, "host");
        }
        rooms.endAuction(room, "host");
        var all = results.getRoomResults(room).getBody().getTeams();
        assertThat(result().getMissedPlayers()).containsExactly(
                new TeamResultDto.MissedPlayer("t", "Travis", 18.1, 18.2, true));
        assertThat(all.stream().filter(t -> t.getId().equals(shunis)).findFirst().orElseThrow().getMissedPlayers())
                .containsExactly(new TeamResultDto.MissedPlayer("t", "Travis", 18, 18.2, false));
        var winner = all.stream().filter(t -> t.getId().equals(third)).findFirst().orElseThrow();
        assertThat(winner.getMissedPlayers()).isEmpty();
        var sold = winner.getPlayers().getFirst();
        assertThat(sold.getBasePriceCr()).isEqualTo(1);
        assertThat(sold.getSoldPriceCr()).isEqualTo(18.2);
        assertThat(sold.getRole()).isEqualTo("Batter");
    }

    @Test
    void replacementOutsideTheCatalogSurvivesReloadWithFranchiseAndPrice() {
        endAuction();
        var incoming = player("", "Blessing Muzarabani").toBuilder().role("Bowler")
                .country("Zimbabwe").franchise("RCB").build();
        manager.change(room, "host", new Change(REPLACE, bunty, "v", null, incoming));
        var restarted = new AuctionRoomService(catalog, roomRepository, states, teams, purchases, bids, transactions);
        assertThat(restarted.requireRoom(room).getTeams().get(bunty).getPlayers())
                .filteredOn(p -> p.getName().equals("Blessing Muzarabani")).singleElement().satisfies(p -> {
                    assertThat(p.getId()).isNotBlank();
                    assertThat(p.getFranchise()).isEqualTo("RCB");
                    assertThat(p.getCountry()).isEqualTo("Zimbabwe");
                    assertThat(p.getSoldPriceCr()).isEqualTo(1.0);
                });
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
        var history = picks.schedule(room, "a", null).history();
        assertThat(history).hasSize(1);
        assertThat(history.getFirst().picks()).extracting(WeeklyPickService.PickChange::captain)
                .containsExactly("Ajay", "Virat");
        assertThat(picks.schedule(room, "b", null).history()).isEmpty();
    }

    @Test
    void tradedAndReplacedPlayersDoNotRewriteDistinctBidsOrOldMatchOwners() {
        endAuction();
        var start = LocalDateTime.parse("2026-01-01T05:30");
        trades.scheduleTrading(room, "host", new TradeWindows.Schedule(start, start.plusDays(1), null, null));
        var swap = trades.propose(room, "a", new TradeService.Proposal(shunis, List.of("v"), List.of("t")));
        trades.decide(room, "b", new TradeService.Decision(swap, TradeService.Action.ACCEPT));
        assertThat(result().getPlayers()).filteredOn(p -> p.getOriginalTeamId() != null)
                .singleElement().satisfies(player -> {
                    assertThat(player.getId()).isEqualTo("t");
                    assertThat(player.getOriginalTeamId()).isEqualTo(shunis);
                });
        trades.propose(room, "b", new TradeService.Proposal(bunty, List.of("v"), List.of("t")));
        var replace = new Change(REPLACE, bunty, "t", "j", null);
        assertThatThrownBy(() -> manager.change(room, "a", replace)).hasMessageContaining("auctioneer");
        assertThatThrownBy(() -> manager.change(room, "host", new Change(REPLACE, bunty, "t", "v", null)))
                .hasMessageContaining("unavailable");
        manager.change(room, "host", replace);
        assertThat(result().getPlayers()).allMatch(player -> player.getOriginalTeamId() == null);
        assertThat(trades.list(room, "a").offers().getFirst().status()).isEqualTo(TradeOfferEntity.Status.EXPIRED);
        assertThat(result().getPlayersBidFor()).isEqualTo(3);
        assertThat(result().getPlayersBought()).isEqualTo(2);
        assertThat(result().getPlayersMissed()).isOne();
        assertThat(result().getMissedPlayers()).containsExactly(new TeamResultDto.MissedPlayer("t", "Travis", 3, 4.0, true));
        assertThat(result().getPurseRemainingCr()).isEqualTo(118);
        assertThat(purchases.findByTeamIdAndPlayerId(bunty, "j").orElseThrow().getPrice()).isEqualTo(4);
        assertThat(points(Instant.EPOCH, 100)).isEqualTo(300);
        assertThat(points(Instant.now().plusSeconds(10), 100)).isEqualTo(110);
    }

    private double points(Instant kickoff, int rajat) {
        var scores = List.of(new FantasyRuleEngine.PlayerScore("external", "Virat", 200, 0, 0, 0, 200),
                new FantasyRuleEngine.PlayerScore("r", "Rajat", rajat, 0, 0, 0, rajat),
                new FantasyRuleEngine.PlayerScore("j", "Joe", 10, 0, 0, 0, 10));
        var report = new MatchSyncScheduler.Report(UUID.randomUUID(), "Match", false, true, scores, kickoff, League.IPL);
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
    void captainDeadlineUsesTheFirstFixtureAndDoesNotCloseLaterBoosters() {
        endAuction();
        var week = "2027-03-29";
        assertThat(calendar.read(room).deadlines()).isEqualTo(new PickDeadlines(60, 60));
        var saved = new Selection(week, "v", "r");
        picks.schedule(room, "a", saved); // 18:29:59 IST, one second before the deadline.
        var closed = picksAt("2027-03-29T13:00:00Z");
        assertThatThrownBy(() -> closed.schedule(room, "a", new Selection(week, "r", "v", Booster.DOUBLE_POWER, 3)))
                .hasMessageContaining("6:30 PM IST");
        assertThat(closed.schedule(room, "a", null).boosterWeeks()).isEmpty();
        assertThatThrownBy(() -> closed.schedule(room, "a", new Selection(week, null, null, Booster.DOUBLE_POWER, 2)))
                .hasMessageContaining("Season boosters").hasMessageContaining("6:30 PM IST");
        var later = picksAt("2027-03-30T12:59:59Z");
        assertThatThrownBy(() -> later.schedule(room, "a", new Selection(week, "r", "v")))
                .hasMessageContaining("29 Mar");
        var card = new Selection(week, null, null, Booster.DOUBLE_POWER, 3);
        var result = later.schedule(room, "a", card);
        assertThat(result.selections()).containsExactly(saved);
        assertThat(result.boosterMatches()).containsEntry(Booster.DOUBLE_POWER, 3);
        assertThat(picksAt("2027-03-30T13:01:00Z").schedule(room, "a", card).history())
                .isEqualTo(result.history());
    }

    @Test
    void customWeeksLockAtTheFirstMatchEvenWhenNeitherCaptainPlaysInIt() {
        endAuction();
        var opening = new Selection("2027-03-22", "v", "r");
        var early = picksAt("2027-03-28T12:59:59Z");
        // With default Monday weeks, only RCB and SRH play during the opening week.
        assertThatThrownBy(() -> early.schedule(room, "a", opening)).hasMessageContaining("playing this week");
        calendar.saveWeeks(room, "host", List.of(
                new RoomWeek(LocalDate.parse("2027-03-22"), LocalDate.parse("2027-04-02"), false),
                new RoomWeek(LocalDate.parse("2027-04-03"), LocalDate.parse("2027-04-09"), false),
                new RoomWeek(LocalDate.parse("2027-04-10"), LocalDate.parse("2027-05-24"), false),
                new RoomWeek(LocalDate.parse("2027-05-26"), LocalDate.parse("2027-05-31"), true)));
        assertThat(early.schedule(room, "a", opening).selections()).containsExactly(opening);
        assertThatThrownBy(() -> picks.schedule(room, "a", opening)).hasMessageContaining("28 Mar, 6:30 PM IST");
        var second = new Selection("2027-04-03", "r", "v");
        assertThat(picks.schedule(room, "a", second).selections()).containsExactly(opening, second);
        assertThatThrownBy(() -> picksAt("2027-04-03T13:00:00Z").schedule(room, "a", second))
                .hasMessageContaining("3 Apr, 6:30 PM IST");
    }

    @Test
    void onlyHostCanConfigureIndependentRoomDeadlinesAndPicksCanBeMadeBeforeTheSeason() {
        endAuction();
        var other = create(rooms, "Other").roomId();
        var settings = new PickDeadlines(90, 15);
        assertThatThrownBy(() -> calendar.saveDeadlines(room, "bunty", settings)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> calendar.saveDeadlines(room, "host", new PickDeadlines(-1, 0)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> calendar.saveDeadlines(room, "host", new PickDeadlines(0, null)))
                .isInstanceOf(IllegalArgumentException.class);
        calendar.saveDeadlines(room, "host", settings);
        assertThat(calendar.read(room).deadlines()).isEqualTo(settings);
        assertThat(calendar.read(other).deadlines()).isEqualTo(PickDeadlines.DEFAULT);
        var week = "2027-03-29";
        var pair = new Selection(week, "v", "r");
        picksAt("2027-01-01T00:00:00Z").schedule(room, "a", pair);
        assertThatThrownBy(() -> picksAt("2027-03-29T12:30:00Z").schedule(room, "a", new Selection(week, "r", "v")))
                .hasMessageContaining("6:00 PM IST");
        var card = new Selection(week, null, null, Booster.INDIAN_WARRIOR, 2);
        assertThatThrownBy(() -> picksAt("2027-03-29T13:45:00Z").schedule(room, "a", card))
                .hasMessageContaining("7:15 PM IST");
        var result = picksAt("2027-03-29T13:44:59Z").schedule(room, "a", card);
        assertThat(result.selections()).containsExactly(pair);
        assertThat(result.boosterMatches()).containsEntry(Booster.INDIAN_WARRIOR, 2);
    }

    @Test
    void noSquadPlayersInMatchCannotConsumeACardOrWriteThePairedPicks() {
        endAuction();
        var invalid = new Selection("2027-03-29", "v", "r", Booster.DOUBLE_POWER, 4);
        assertThatThrownBy(() -> picks.schedule(room, "a", invalid)).hasMessageContaining("no players");
        assertThat(picks.schedule(room, "a", null).history()).isEmpty();
        var valid = new Selection("2027-03-29", null, null, Booster.DOUBLE_POWER, 3);
        assertThat(picks.schedule(room, "a", valid).boosterMatches()).containsEntry(Booster.DOUBLE_POWER, 3);
    }

    @Test
    void matchBoostersStackOnlyAtTheChosenKickoffAndCannotBeReusedOrMoved() {
        manager.change(room, "host", new Change(EDIT, null, "v", null,
                player("v", "Virat").toBuilder().country("India").build()));
        manager.change(room, "host", new Change(EDIT, null, "r", null,
                player("r", "Overseas player").toBuilder().country("Australia").build()));
        endAuction();
        var monday = LocalDate.parse("2027-03-29");
        var kickoff = Instant.parse("2027-03-30T14:00:00Z");
        var first = monday.toString();
        var next = monday.plusWeeks(1).toString();
        var last = monday.plusWeeks(2).toString();
        var selection = new Selection(first, "v", "r", Booster.DOUBLE_POWER, 3);
        assertThatThrownBy(() -> picks.schedule(room, "a", new Selection(first, "v", "r", Booster.DOUBLE_POWER, null)))
                .hasMessageContaining("one match");
        assertThatThrownBy(() -> picksAt("2027-03-29T14:01:00Z").schedule(room, "a",
                new Selection(first, null, null, Booster.DOUBLE_POWER, 2)))
                .hasMessageContaining("already started");
        assertThatThrownBy(() -> picks.schedule(room, "a", new Selection(next, "v", "r", Booster.DOUBLE_POWER, 3)))
                .hasMessageContaining("selected week");
        assertThatThrownBy(() -> picks.schedule(room, "a", new Selection(first, "v", "r", Booster.DOUBLE_POWER, 999)))
                .hasMessageContaining("schedule");
        assertThat(picks.schedule(room, "a", null).selections()).isEmpty();
        picks.schedule(room, "a", selection);
        picks.schedule(room, "a", selection);
        assertThat(points(kickoff, 100)).isEqualTo(1100);
        assertThat(points(kickoff.plusSeconds(86400), 100)).isEqualTo(550);
        assertThat(points(kickoff.plusSeconds(7 * 86400), 100)).isEqualTo(300);
        assertThatThrownBy(() -> picks.schedule(room, "a", new Selection(next, "v", "r", Booster.DOUBLE_POWER, 12)))
                .hasMessageContaining("already assigned");
        assertThatThrownBy(() -> picks.schedule(room, "a", new Selection(first, "r", "v", Booster.DOUBLE_POWER, 4)))
                .hasMessageContaining("already assigned");
        assertThatThrownBy(() -> picks.schedule(room, "a", new Selection(first, "r", "v", Booster.INDIAN_WARRIOR, 4)))
                .hasMessageContaining("one special");
        assertThat(points(kickoff, 100)).isEqualTo(1100);
        picks.schedule(room, "a", new Selection(next, "v", "r", Booster.INDIAN_WARRIOR, 12));
        assertThat(points(kickoff.plusSeconds(7 * 86400), 100)).isEqualTo(950);
        picks.schedule(room, "a", new Selection(last, null, null, Booster.OVERSEAS_STARS, 21));
        var history = picks.schedule(room, "a", null).history();
        assertThat(history).extracting(WeeklyPickService.WeekHistory::weekStart).containsExactly(last, next, first);
        assertThat(history.getFirst().picks()).isEmpty();
        assertThat(history.getFirst().booster()).isEqualTo(Booster.OVERSEAS_STARS);
        assertThat(history.getFirst().matchNumber()).isEqualTo(21);
        assertThat(history.getFirst().matchStartsAt()).isEqualTo("2027-04-13T14:00:00Z");
        assertThat(history.getFirst().lockedAt()).isNotNull();
        assertThat(points(kickoff.plusSeconds(14 * 86400), 100)).isEqualTo(400);
        picks.schedule(room, "a", new Selection(last, "v", "r"));
        assertThat(points(kickoff.plusSeconds(14 * 86400), 100)).isEqualTo(700);
        assertThat(picks.schedule(room, "a", null).boosterWeeks()).hasSize(3);
        assertThat(picks.schedule(room, "b", null).boosterWeeks()).isEmpty();
        picks.schedule(room, "b", new Selection(first, null, null, Booster.DOUBLE_POWER, 3));
        assertThat(Booster.OVERSEAS_STARS.appliesTo(null)).isFalse();
    }

    @Test
    void customWeeksKeepStartedMatchesAndMoveFuturePicksAndBoostersTogether() {
        manager.change(room, "host", new Change(EDIT, null, "r", null,
                player("r", "Rajat").toBuilder().franchise("GT").build()));
        endAuction();
        picks.schedule(room, "a", new Selection("2027-04-05", "v", "r", Booster.DOUBLE_POWER, 13));
        var weeks = List.of(
                new RoomWeek(LocalDate.parse("2027-03-22"), LocalDate.parse("2027-03-28"), false),
                new RoomWeek(LocalDate.parse("2027-03-29"), LocalDate.parse("2027-04-02"), false),
                new RoomWeek(LocalDate.parse("2027-04-03"), LocalDate.parse("2027-04-09"), false),
                new RoomWeek(LocalDate.parse("2027-04-10"), LocalDate.parse("2027-05-15"), false),
                new RoomWeek(LocalDate.parse("2027-05-16"), LocalDate.parse("2027-05-24"), false),
                new RoomWeek(LocalDate.parse("2027-05-26"), LocalDate.parse("2027-05-31"), true));
        assertThatThrownBy(() -> calendar.saveWeeks(room, "bunty", weeks)).isInstanceOf(SecurityException.class);
        calendar.saveWeeks(room, "host", weeks);
        var saved = calendar.read(room);
        assertThat(saved.weeks()).containsExactlyElementsOf(weeks);
        assertThat(saved.matches().getLast().weekStart()).isEqualTo(LocalDate.parse("2027-05-26"));
        var schedule = picks.schedule(room, "a", null);
        assertThat(schedule.selections()).containsExactly(new Selection("2027-04-03", "v", "r"));
        assertThat(schedule.boosterWeeks()).containsEntry(Booster.DOUBLE_POWER, "2027-04-03");
        assertThatThrownBy(() -> picks.schedule(room, "a", new Selection("2027-04-05", "r", "v")))
                .hasMessageContaining("schedule");
        assertThat(points(Instant.parse("2027-04-04T10:00:00Z"), 100)).isEqualTo(550);
        picks.schedule(room, "a", new Selection("2027-05-16", "v", "r"));
        assertThat(points(Instant.parse("2027-05-24T14:00:00Z"), 100)).isEqualTo(550);
        assertThat(points(Instant.parse("2027-05-26T14:00:00Z"), 100)).isEqualTo(300);
        picks.schedule(room, "a", new Selection("2027-05-26", "r", "v"));
        assertThat(points(Instant.parse("2027-05-31T14:00:00Z"), 100)).isEqualTo(500);
    }

    @Test
    void invalidWeeksDoNotChangeTheCalendarOrMoveLockedCards() {
        endAuction();
        picks.schedule(room, "a", new Selection("2027-04-05", null, null, Booster.DOUBLE_POWER, 12));
        picks.schedule(room, "a", new Selection("2027-04-12", null, null, Booster.INDIAN_WARRIOR, 21));
        var first = new RoomWeek(LocalDate.parse("2027-03-22"), LocalDate.parse("2027-03-28"), false);
        var second = new RoomWeek(LocalDate.parse("2027-03-29"), LocalDate.parse("2027-04-04"), false);
        var merged = new RoomWeek(LocalDate.parse("2027-04-05"), LocalDate.parse("2027-05-24"), false);
        var playoffs = new RoomWeek(LocalDate.parse("2027-05-26"), LocalDate.parse("2027-05-31"), true);
        assertThatThrownBy(() -> calendar.saveWeeks(room, "host", List.of(first, first, playoffs)))
                .hasMessageContaining("overlapping");
        assertThatThrownBy(() -> calendar.saveWeeks(room, "host", List.of(first, second, merged)))
                .hasMessageContaining("playoff");
        assertThatThrownBy(() -> calendar.saveWeeks(room, "host", List.of(first, second, merged, playoffs)))
                .hasMessageContaining("two of a team's boosters");
        assertThat(calendar.read(room).weeks()).isEmpty();
        assertThat(picks.schedule(room, "a", null).boosterWeeks()).containsEntry(Booster.INDIAN_WARRIOR, "2027-04-12");
    }

    @Test
    void auctioneerEditsAreRoomScopedAndLockedCardsFollowTheRescheduledMatch() {
        manager.change(room, "host", new Change(EDIT, null, "v", null,
                player("v", "Virat").toBuilder().franchise("MI").build()));
        endAuction();
        var other = create(rooms, "Other").roomId();
        var added = new RoomSchedule.Edit(null, "Final", "RCB", "MI",
                LocalDateTime.parse("2027-06-01T19:30"), "Mumbai");
        assertThatThrownBy(() -> calendar.save(room, "bunty", added)).isInstanceOf(SecurityException.class);
        var result = calendar.save(room, "host", added);
        assertThat(result.matches()).hasSize(75);
        assertThat(result.matches().getLast().matchNumber()).isEqualTo(75);
        assertThat(calendar.read(other).matches()).hasSize(74);
        assertThatThrownBy(() -> calendar.save(room, "host", added)).hasMessageContaining("Another match");
        assertThatThrownBy(() -> calendar.save(room, "host", new RoomSchedule.Edit(1, "League", "MI", "CSK",
                added.startsAtIst().plusDays(1), "Chennai"))).hasMessageContaining("after kickoff");
        picks.schedule(room, "a", new Selection("2027-03-29", "v", "r", Booster.DOUBLE_POWER, 8));
        assertThat(points(Instant.parse("2027-04-04T10:00:00Z"), 100)).isEqualTo(1100);
        assertThat(points(Instant.parse("2027-04-04T14:00:00Z"), 100)).isEqualTo(550);
        calendar.save(room, "host", new RoomSchedule.Edit(8, "League", "MI", "CSK",
                LocalDateTime.parse("2027-04-06T15:30"), "Chennai"));
        assertThat(calendar.read(room).matches()).anyMatch(m -> m.matchNumber() == 8 && m.teamTwo().equals("CSK"));
        assertThat(calendar.read(other).matches()).anyMatch(m -> m.matchNumber() == 8 && m.teamTwo().equals("MI"));
        assertThat(points(Instant.parse("2027-04-04T10:00:00Z"), 100)).isEqualTo(550);
        assertThat(points(Instant.parse("2027-04-06T10:00:00Z"), 100)).isEqualTo(600);
        var saved = picks.schedule(room, "a", null);
        assertThat(saved.boosterWeeks()).containsEntry(Booster.DOUBLE_POWER, "2027-04-05");
        assertThat(saved.boosterMatches()).containsEntry(Booster.DOUBLE_POWER, 8);
    }

    @Test
    void legacyWeeklyCardNeedsAnExplicitMatchAndKeepsTheExistingCardRow() {
        endAuction();
        jdbc.update("insert into booster_plays(team_id, week_start, card, effective_at) values (?, ?, ?, ?)",
                bunty, LocalDate.parse("2027-03-29"), "DOUBLE_POWER", LocalDateTime.parse("2027-03-29T10:00"));
        var before = picks.schedule(room, "a", null);
        assertThat(before.boosterWeeks()).containsEntry(Booster.DOUBLE_POWER, "2027-03-29");
        assertThat(before.boosterMatches()).isEmpty();
        var kickoff = Instant.parse("2027-03-30T14:00:00Z");
        assertThat(points(kickoff, 100)).isEqualTo(300);
        picks.schedule(room, "a", new Selection("2027-03-29", null, null, Booster.DOUBLE_POWER, 3));
        assertThat(points(kickoff, 100)).isEqualTo(600);
        assertThat(points(kickoff.plusSeconds(86400), 100)).isEqualTo(300);
    }

    @Test
    void seasonRanksTeamsUsingTheSumOfPlayerBonusesAtEachMatch() {
        endAuction();
        picks.schedule(room, "a", new Selection("2027-03-29", "v", "r", Booster.DOUBLE_POWER, 3));
        var stats = List.of(new FantasyRuleEngine.PlayerScore("v", "Virat", 30, 5, 0, 0, 40),
                new FantasyRuleEngine.PlayerScore("r", "Rajat", 11, 0, 0, 0, 11));
        var first = new MatchSyncScheduler.Report(UUID.randomUUID(), "First", false, true, stats,
                Instant.parse("2027-03-30T14:00:00Z"), League.IPL);
        var second = new MatchSyncScheduler.Report(UUID.randomUUID(), "Second", false, true, stats,
                Instant.parse("2027-03-31T14:00:00Z"), League.IPL);
        var later = new MatchSyncScheduler.Report(UUID.randomUUID(), "Next week", false, true, stats,
                Instant.parse("2027-04-06T14:00:00Z"), League.IPL);
        var other = new MatchSyncScheduler.Report(UUID.randomUUID(), "Other league", false, true, stats,
                first.kickoff(), League.WPL);
        var leader = leaderboard.season(List.of(later, second, other, first), room, Map.of()).getFirst();
        assertThat(leader.teamId()).isEqualTo(bunty);
        assertThat(leader.points()).isEqualTo(340.5);
        assertThat(leader.weeks()).extracting(LeaderboardService.Week::points).containsExactly(289.5, 51.0);
        var matches = leader.weeks().getFirst().matches();
        assertThat(matches).extracting(LeaderboardService.Match::points).containsExactly(193.0, 96.5);
        var captain = matches.getFirst().players().getFirst();
        assertThat(captain.basePoints()).isEqualTo(40);
        assertThat(captain.captainBonus()).isEqualTo(40);
        assertThat(captain.boosterBonus()).isEqualTo(80);
        assertThat(captain.auctionPriceCr()).isEqualTo(1.0);
        var vice = matches.getFirst().players().getLast();
        assertThat(vice.viceCaptainBonus()).isEqualTo(5.5);
        assertThat(vice.boosterBonus()).isEqualTo(16.5);
        assertThat(vice.points()).isEqualTo(33);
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
