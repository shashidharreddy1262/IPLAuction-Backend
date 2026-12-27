package com.ipl.backend_ipl_auction.fantasy;

import com.ipl.backend_ipl_auction.auction.service.SquadHistory;
import com.ipl.backend_ipl_auction.persistence.entity.TeamEntity;
import com.ipl.backend_ipl_auction.persistence.entity.WeeklyPickEntity;
import com.ipl.backend_ipl_auction.persistence.repository.RoomRepository;
import com.ipl.backend_ipl_auction.persistence.repository.RoomStateRepository;
import com.ipl.backend_ipl_auction.persistence.repository.WeeklyPickRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.IntStream;

@Service
@RequiredArgsConstructor
public class LeaderboardService {
    public record Entry(int rank, Long teamId, String teamName, double points) {}
    private record Score(Long teamId, String name, double points) {}

    private final RoomRepository rooms;
    private final RoomStateRepository states;
    private final SquadHistory history;
    private final WeeklyPickRepository picks;

    @Transactional(readOnly = true)
    public Map<String, Set<String>> subscribers() {
        Map<String, Set<String>> byRoom = new LinkedHashMap<>();
        for (var subscription : rooms.findLeaderboardSubscriptions()) {
            var addresses = byRoom.computeIfAbsent(subscription.getRoomCode(),
                    ignored -> new TreeSet<>(String.CASE_INSENSITIVE_ORDER));
            String host = subscription.getAuctioneerEmail();
            String participant = subscription.getTeamEmail();
            if (host != null && !host.isBlank()) addresses.add(host);
            if (participant != null && !participant.isBlank()) addresses.add(participant);
        }
        return byRoom;
    }

    @Transactional(readOnly = true)
    public List<Entry> rank(MatchSyncScheduler.Report report, String roomCode, Map<String, String> mapping) {
        Map<String, Integer> scores = new HashMap<>();
        for (var player : report.players()) {
            String localId = roomCode.isBlank() ? player.id() : mapping.getOrDefault(player.id(), player.id());
            if (scores.put(localId, player.points()) != null) {
                throw new IllegalArgumentException("Duplicate player mapping");
            }
        }

        List<Score> entries;
        if (report.sample() && roomCode.isBlank()) {
            // Demo ownership is specific to the bundled two-player fixture.
            entries = IntStream.rangeClosed(1, 10).mapToObj(i -> new Score(null, "Participant " + i, switch (i) {
                case 1 -> scores.getOrDefault("d6720897-e81d-4703-bf33-d2b60c973d30", 0);
                case 2 -> scores.getOrDefault("36e929d1-32f1-4d41-96c2-7df1364d0bab", 0);
                default -> 0;
            })).toList();
        } else {
            var room = rooms.findByRoomCode(roomCode.toLowerCase(Locale.ROOT)).orElseThrow();
            var state = states.findByRoom_Id(room.getId()).orElseThrow();
            if (!"ENDED".equals(state.getAuctionStatus())) {
                return List.of();
            }
            var squads = history.at(room, report.kickoff());
            var ids = room.getTeams().stream().map(TeamEntity::getId).toList();
            var week = WeeklyPickService.weekOf(report.kickoff());
            Map<Long, WeeklyPickEntity> selected = new HashMap<>();
            for (var pick : picks.findByTeamIdInAndWeekStartAndEffectiveAtLessThanEqualOrderByIdDesc(ids, week, report.kickoff())) {
                selected.putIfAbsent(pick.getTeamId(), pick);
            }
            entries = room.getTeams().stream().map(team -> {
                var pick = selected.get(team.getId());
                double total = squads.get(team.getId()).stream().mapToDouble(id ->
                        scores.getOrDefault(id, 0) * (pick == null ? 1 : pick.multiplier(id))).sum();
                return new Score(team.getId(), team.getName(), total);
            }).toList();
        }
        var ordered = entries.stream().sorted(Comparator.comparingDouble(Score::points).reversed()
                .thenComparing(Score::teamId, Comparator.nullsLast(Comparator.naturalOrder()))).toList();
        List<Entry> result = new ArrayList<>();
        int rank = 0;
        for (var score : ordered) {
            if (result.isEmpty() || result.getLast().points() != score.points()) {
                rank = result.size() + 1;
            }
            result.add(new Entry(rank, score.teamId(), score.name(), score.points()));
        }
        return List.copyOf(result);
    }
}
