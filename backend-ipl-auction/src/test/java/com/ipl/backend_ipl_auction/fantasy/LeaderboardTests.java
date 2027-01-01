package com.ipl.backend_ipl_auction.fantasy;

import com.ipl.backend_ipl_auction.auction.model.League;
import com.ipl.backend_ipl_auction.persistence.entity.*;
import com.ipl.backend_ipl_auction.persistence.repository.*;
import com.ipl.backend_ipl_auction.auction.service.SquadHistory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.mail.MailProperties;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.nio.file.Path;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class LeaderboardTests {
    private final RoomRepository rooms = mock(RoomRepository.class);
    private final RoomStateRepository states = mock(RoomStateRepository.class);
    private final LeaderboardService service = new LeaderboardService(rooms, states,
            new SquadHistory(mock(TradeOfferRepository.class), mock(ReplacementRepository.class)), mock(WeeklyPickRepository.class),
            mock(BoosterPlayRepository.class), mock(PlayerRepository.class), new FantasyRuleEngine(1, 2, 25));
    private final UUID matchId = UUID.randomUUID();

    @Test
    void theSameScorecardIsScoredSeparatelyForEachRoom() throws Exception {
        var saved = new com.fasterxml.jackson.databind.ObjectMapper().readTree("""
                {"data":{"date":"2027-04-01","scorecard":[{
                  "batting":[{"batsman":{"id":"external","name":"Batter"},"r":0,"4s":0,"6s":0,"dismissal":"bowled"}],
                  "bowling":[]}]}}
                """);
        ((com.fasterxml.jackson.databind.node.ObjectNode) saved.get("data")).put("id", matchId.toString());
        var report = MatchSyncScheduler.Report.from(saved, false,
                List.of(new FantasyRuleEngine.PlayerScore("external", "Batter", 0, 0, 0, 0, 999)));
        var mapping = Map.of("external", "local");
        for (long id : List.of(1L, 2L)) {
            var room = new RoomEntity();
            room.setId(id);
            room.setRoomCode("room" + id);
            var team = new TeamEntity();
            team.setId(id);
            team.setName("Team");
            var player = new TeamPlayerEntity();
            player.setPlayerId("local");
            player.setPlayerRole("Wicket Keeper");
            team.getPlayers().add(player);
            room.getTeams().add(team);
            var state = new RoomStateEntity();
            state.setAuctionStatus("ENDED");
            when(rooms.findByRoomCode(room.getRoomCode())).thenReturn(Optional.of(room));
            when(states.findByRoom_Id(id)).thenReturn(Optional.of(state));
            if (id == 1) room.getFantasyRules().put("duck", -5);
        }
        assertThat(service.rank(report, "room1", mapping).getFirst().points()).isEqualTo(-5);
        assertThat(service.rank(report, "room2", mapping).getFirst().points()).isEqualTo(-2);
        assertThat(report.players().getFirst().points()).isEqualTo(999);
    }

    @Test
    void ranksPurchasedPlayersOnlyAfterAuctionEnds() {
        var room = new RoomEntity();
        room.setId(1L);
        for (String name : List.of("A", "<B>", "C")) {
            var team = new TeamEntity();
            team.setId(1L + room.getTeams().size());
            team.setName(name);
            room.getTeams().add(team);
        }
        for (String id : List.of("p1", "p2")) {
            var purchase = new TeamPlayerEntity();
            purchase.setPlayerId(id);
            room.getTeams().get(1).getPlayers().add(purchase);
        }
        var state = new RoomStateEntity();
        when(rooms.findByRoomCode("abc")).thenReturn(Optional.of(room));
        when(states.findByRoom_Id(1L)).thenReturn(Optional.of(state));
        var report = new MatchSyncScheduler.Report(matchId, "Test", false, true, List.of(
                new FantasyRuleEngine.PlayerScore("head", "Head", 48, 5, 0, 0, 58),
                new FantasyRuleEngine.PlayerScore("henry", "Henry", 0, 0, 0, 1, 25)), java.time.Instant.now(), League.IPL);
        var ids = Map.of("head", "p1", "henry", "p2");
        assertThat(service.rank(report, "abc", ids)).isEmpty();
        state.setAuctionStatus("ENDED");
        String html = LeaderboardEmail.render("Rank", "Test", service.rank(report, "abc", ids));
        assertThat(html).contains("<td>1</td><td>&lt;B&gt;</td><td>83</td>")
                .contains("<td>2</td><td>A", "<td>2</td><td>C");
    }

    @Test
    void realMailIsPrivatePerRoomDeduplicatedAndFinalOnly(@TempDir Path dir) throws Exception {
        var mail = mock(JavaMailSender.class);
        var smtp = new MailProperties();
        smtp.setUsername("from@example.invalid");
        smtp.setPassword("fake");
        var settings = new MatchSyncScheduler.Settings(matchId, "", "", dir, false, League.IPL);
        var options = new LeaderboardEmail.Options(true, false, "tester@example.invalid", "", Map.of());
        var email = new LeaderboardEmail(options, service, mail, smtp, settings);
        var pending = new MatchSyncScheduler.Report(matchId, "Test", false, false, List.of(), java.time.Instant.now(), League.IPL);
        email.onReport(pending);
        verifyNoInteractions(mail);
        var a = subscription("room1", "host@example.invalid", "a@example.invalid");
        var duplicate = subscription("room1", "host@example.invalid", "A@example.invalid");
        var b = subscription("room2", null, "b@example.invalid");
        var wpl = subscription("room3", null, "wpl@example.invalid");
        when(rooms.findLeaderboardSubscriptions()).thenReturn(List.of(a, duplicate, b, wpl));
        for (long id = 1; id <= 3; id++) {
            var room = new RoomEntity();
            if (id == 3) room.setLeague(League.WPL);
            room.setId(id);
            var state = new RoomStateEntity();
            state.setAuctionStatus("ENDED");
            var team = new TeamEntity();
            team.setName("Team" + id);
            team.setId(id);
            room.getTeams().add(team);
            when(rooms.findByRoomCode("room" + id)).thenReturn(Optional.of(room));
            when(states.findByRoom_Id(id)).thenReturn(Optional.of(state));
        }
        var factory = new JavaMailSenderImpl();
        when(mail.createMimeMessage()).thenAnswer(call -> factory.createMimeMessage());
        var report = new MatchSyncScheduler.Report(matchId, "Test", false, true, List.of(), java.time.Instant.now(), League.IPL);
        email.onReport(report);
        email.onReport(report);
        var messages = org.mockito.ArgumentCaptor.forClass(jakarta.mail.internet.MimeMessage.class);
        verify(mail, times(3)).send(messages.capture());
        var delivered = new HashMap<String, String>();
        for (var message : messages.getAllValues()) {
            assertThat(message.getAllRecipients()).hasSize(1);
            String recipient = message.getAllRecipients()[0].toString();
            var content = message.getContent().toString();
            boolean second = recipient.startsWith("b@");
            assertThat(content).contains(second ? "Team2" : "Team1").doesNotContain(second ? "Team1" : "Team2");
            delivered.put(recipient, message.getSubject());
        }
        assertThat(delivered).containsOnlyKeys("host@example.invalid", "a@example.invalid", "b@example.invalid");
        assertThat(delivered.get("b@example.invalid")).contains("room2");
    }

    private RoomRepository.Subscription subscription(String code, String host, String team) {
        var row = mock(RoomRepository.Subscription.class);
        when(row.getRoomCode()).thenReturn(code);
        when(row.getAuctioneerEmail()).thenReturn(host);
        when(row.getTeamEmail()).thenReturn(team);
        return row;
    }

    @Test
    void sampleRequiresOptInAndSurvivesRestartWithoutResending(@TempDir Path dir) {
        var mail = mock(JavaMailSender.class);
        var message = new JavaMailSenderImpl().createMimeMessage();
        when(mail.createMimeMessage()).thenReturn(message);
        var smtp = new MailProperties();
        smtp.setUsername("from@example.invalid");
        smtp.setPassword("fake");
        var settings = new MatchSyncScheduler.Settings(matchId, "", "sample", dir, false, League.IPL);
        var report = new MatchSyncScheduler.Report(matchId, "Test", true, false, List.of(), java.time.Instant.now(), League.IPL);
        var preview = new LeaderboardEmail.Options(true, false, "to@example.invalid", "", Map.of());
        new LeaderboardEmail(preview, service, mail, smtp, settings).onReport(report);
        verifyNoInteractions(mail);
        var enabled = new LeaderboardEmail.Options(true, true, "to@example.invalid", "", Map.of());
        new LeaderboardEmail(enabled, service, mail, smtp, settings).onReport(report);
        new LeaderboardEmail(enabled, service, mail, smtp, settings).onReport(report);
        verify(mail, times(1)).send(message);
    }
}
