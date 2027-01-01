package com.ipl.backend_ipl_auction.fantasy;

import com.ipl.backend_ipl_auction.auction.model.League;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ipl.backend_ipl_auction.persistence.entity.*;
import com.ipl.backend_ipl_auction.persistence.repository.*;
import com.ipl.backend_ipl_auction.auction.service.SquadHistory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Path;
import java.util.*;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class LeaderboardControllerTests {
    @Test
    void servesSavedReportForRequestedRoomAndKeepsDemoSeparate(@TempDir Path dir) throws Exception {
        var mapper = new ObjectMapper();
        var sample = Path.of("src/test/resources/aus-nz-sample.json");
        var response = mapper.readTree(sample.toFile());
        var settings = new MatchSyncScheduler.Settings(UUID.fromString(response.at("/data/id").asText()),
                "", sample.toString(), dir, false, League.IPL);
        var rooms = mock(RoomRepository.class);
        var states = mock(RoomStateRepository.class);
        var room = new RoomEntity();
        room.setId(5L);
        var team = new TeamEntity();
        team.setId(7L);
        team.setName("RCB");
        var player = new TeamPlayerEntity();
        player.setPlayerId("p1");
        team.getPlayers().add(player);
        room.getTeams().add(team);
        var state = new RoomStateEntity();
        when(rooms.findByRoomCode("abcd")).thenReturn(Optional.of(room));
        when(states.findByRoom_Id(5L)).thenReturn(Optional.of(state));
        var options = new LeaderboardEmail.Options(false, false, "", "",
                Map.of("d6720897-e81d-4703-bf33-d2b60c973d30", "p1"));
        var calendar = mock(RoomSchedule.class);
        when(calendar.season()).thenReturn(2027);
        var mvc = MockMvcBuilders.standaloneSetup(new LeaderboardController(settings, options,
                new LeaderboardService(rooms, states,
                        new SquadHistory(mock(TradeOfferRepository.class), mock(ReplacementRepository.class)),
                        mock(WeeklyPickRepository.class), mock(BoosterPlayRepository.class), mock(PlayerRepository.class),
                        new FantasyRuleEngine(1, 2, 25)),
                mapper, calendar)).build();
        String url = "/api/rooms/abcd/leaderboard";
        mvc.perform(get(url).header("Origin", "https://auction.example"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Access-Control-Allow-Origin", "*"))
                .andExpect(jsonPath("$.error").value("REPORT_NOT_READY"));
        new MatchSyncScheduler(settings, new FantasyRuleEngine(1, 2, 25), mapper, e -> {}).run();
        mvc.perform(get("/api/rooms/other/leaderboard")).andExpect(status().isNotFound());
        mvc.perform(get(url)).andExpect(status().isConflict());
        state.setAuctionStatus("ENDED");
        mvc.perform(get(url).header("Origin", "https://auction.example")).andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "*"))
                .andExpect(jsonPath("$.sample").value(true))
                .andExpect(jsonPath("$.roomId").value("abcd"))
                .andExpect(jsonPath("$.leaderboard.length()").value(1))
                .andExpect(jsonPath("$.leaderboard[0].teamId").value(7))
                .andExpect(jsonPath("$.leaderboard[0].points").value(58))
                .andExpect(jsonPath("$.provisional").value(true));
        room.setLeague(League.WPL);
        mvc.perform(get(url)).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("REPORT_NOT_READY"));
        var wpl = new MatchSyncScheduler.Settings(settings.matchId(), "", sample.toString(), dir, false, League.WPL);
        new MatchSyncScheduler(wpl, new FantasyRuleEngine(1, 2, 25), mapper, e -> {}).run();
        mvc.perform(get(url)).andExpect(status().isOk())
                .andExpect(jsonPath("$.leaderboard[0].points").value(58));
        room.setLeague(null);
        mvc.perform(get(url)).andExpect(status().isServiceUnavailable());
        mvc.perform(get("/api/fantasy/leaderboard/demo")).andExpect(status().isOk())
                .andExpect(jsonPath("$.leaderboard.length()").value(10))
                .andExpect(jsonPath("$.leaderboard[0].points").value(58))
                .andExpect(jsonPath("$.leaderboard[9].rank").value(3));
    }

    @Test
    void seasonOnlyReadsLiveReportsForTheConfiguredYear(@TempDir Path dir) throws Exception {
        var mapper = new ObjectMapper();
        var calendar = mock(RoomSchedule.class);
        when(calendar.season()).thenReturn(2027);
        var settings = new MatchSyncScheduler.Settings(UUID.randomUUID(), "", "", dir, false, League.IPL);
        var options = new LeaderboardEmail.Options(false, false, "", "", Map.of());
        var leaderboard = mock(LeaderboardService.class);
        var controller = new LeaderboardController(settings, options, leaderboard, mapper, calendar);
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        String url = "/api/rooms/abcd/leaderboard/season";
        mvc.perform(get(url)).andExpect(status().isServiceUnavailable());
        for (int year : List.of(2026, 2027, 2027)) {
            var id = UUID.randomUUID();
            var json = mapper.createObjectNode().put("source", "cricketdata").put("league", "IPL").put("provisional", false);
            json.putObject("data").put("id", id.toString()).put("dateTimeGMT", year + "-04-07T14:00:00");
            json.putArray("players");
            mapper.writeValue(dir.resolve(id + ".json").toFile(), json);
            mapper.writeValue(dir.resolve(id + "-sample.json").toFile(), json);
        }
        when(leaderboard.season(anyList(), eq("abcd"), anyMap())).thenReturn(List.of());
        mvc.perform(get(url)).andExpect(status().isConflict());
        verify(leaderboard).season(argThat(reports -> reports.size() == 2
                && reports.stream().allMatch(report -> report.kickoff().toString().startsWith("2027"))),
                eq("abcd"), anyMap());
    }
}
