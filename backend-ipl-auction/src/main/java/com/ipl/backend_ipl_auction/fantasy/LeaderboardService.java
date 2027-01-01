package com.ipl.backend_ipl_auction.fantasy;

import com.ipl.backend_ipl_auction.auction.service.SquadHistory;
import com.ipl.backend_ipl_auction.persistence.entity.TeamEntity;
import com.ipl.backend_ipl_auction.persistence.entity.WeeklyPickEntity;
import com.ipl.backend_ipl_auction.persistence.repository.BoosterPlayRepository;
import com.ipl.backend_ipl_auction.persistence.repository.PlayerRepository;
import com.ipl.backend_ipl_auction.persistence.repository.RoomRepository;
import com.ipl.backend_ipl_auction.persistence.repository.RoomStateRepository;
import com.ipl.backend_ipl_auction.persistence.repository.WeeklyPickRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.IntStream;

@Service
@RequiredArgsConstructor
public class LeaderboardService {
    public static class DifferentLeague extends RuntimeException {}

    public record Entry(int rank, Long teamId, String teamName, double points, List<Week> weeks) {}
    public record Week(LocalDate weekStart, double points, List<Match> matches,
                       Integer weekNumber, LocalDate weekEnd, boolean playoffs) {}
    public record Match(UUID matchId, String name, Instant kickoff, boolean provisional,
                        double points, List<PlayerPoints> players, Map<String, Integer> rules) {}
    public record PlayerPoints(String playerId, String name, Double auctionPriceCr, int runs, int fours,
                               int sixes, int wickets, int basePoints, double captainBonus,
                               double viceCaptainBonus, Booster booster, double boosterBonus, double points,
                               Map<String, Integer> breakdown, List<FantasyRuleEngine.Contribution> contributions) {}
    private record Score(Long teamId, String name, double points, List<Week> weeks) {}

    private final RoomRepository rooms;
    private final RoomStateRepository states;
    private final SquadHistory history;
    private final WeeklyPickRepository picks;
    private final BoosterPlayRepository boosters;
    private final PlayerRepository players;
    private final FantasyRuleEngine engine;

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
        if (report.sample() && roomCode.isBlank()) {
            var scores = mappedScores(report.players(), Map.of());
            return sorted(IntStream.rangeClosed(1, 10).mapToObj(i -> {
                var player = scores.get(switch (i) {
                    case 1 -> "d6720897-e81d-4703-bf33-d2b60c973d30";
                    case 2 -> "36e929d1-32f1-4d41-96c2-7df1364d0bab";
                    default -> "";
                });
                return new Score(null, "Participant " + i, player == null ? 0 : player.points(), List.of());
            }).toList());
        }
        return season(List.of(report), roomCode, mapping);
    }

    @Transactional(readOnly = true)
    public List<Entry> season(List<MatchSyncScheduler.Report> reports, String roomCode, Map<String, String> mapping) {
        var room = rooms.findByRoomCode(roomCode.toLowerCase(Locale.ROOT)).orElseThrow();
        var matches = reports.stream().filter(report -> room.getLeague() == report.league())
                .sorted(Comparator.comparing(MatchSyncScheduler.Report::kickoff)).toList();
        if (matches.isEmpty()) throw new DifferentLeague();
        var state = states.findByRoom_Id(room.getId()).orElseThrow();
        if (!"ENDED".equals(state.getAuctionStatus())) return List.of();

        var weeksByDate = MatchWeeks.forRoom(room);
        var timeline = history.timeline(room);
        var ids = room.getTeams().stream().map(TeamEntity::getId).toList();
        var selections = picks.findByTeamIdInOrderByIdDesc(ids);
        var plays = boosters.findByTeamIdIn(ids);
        var rates = engine.rates(room.getFantasyRules());
        Map<String, String> roles = new HashMap<>();
        for (var team : room.getTeams()) {
            for (var purchase : team.getPlayers()) {
                if (purchase.getPlayerRole() != null) roles.put(purchase.getPlayerId(), purchase.getPlayerRole());
            }
        }
        if (state.getPlayerOverrides() != null) {
            state.getPlayerOverrides().forEach((id, player) -> {
                if (player.getRole() != null) roles.put(id, player.getRole());
            });
        }
        var missingRoles = matches.stream().flatMap(match -> match.players().stream())
                .map(player -> mapping.getOrDefault(player.id(), player.id()))
                .filter(id -> !roles.containsKey(id)).distinct().toList();
        if (!missingRoles.isEmpty()) {
            players.playersById(room.getLeague(), missingRoles).forEach(player -> {
                if (player.getRole() != null) roles.put(player.getId(), player.getRole());
            });
        }
        mapping.forEach((external, local) -> {
            if (roles.containsKey(local)) roles.put(external, roles.get(local));
        });
        Map<Long, Map<LocalDate, List<Match>>> totals = new HashMap<>();
        for (var report : matches) {
            // All rooms share the raw scorecard. Never mutate or overwrite the provider report.
            boolean canRescore = report.data() != null && report.data().path("scorecard").isArray()
                    && !report.data().path("scorecard").isEmpty();
            var scored = canRescore ? new ScorecardScorer(rates, roles)
                    .score(report.data().get("scorecard"), report.data()) : report.players();
            var scores = mappedScores(scored, mapping);
            var applied = canRescore ? rates : legacyRates(report.rules());
            var snapshot = timeline.apply(report.kickoff());
            var week = MatchWeeks.start(weeksByDate, report.kickoff());
            Map<Long, WeeklyPickEntity> selected = new HashMap<>();
            for (var pick : selections) {
                if (week.equals(pick.getWeekStart()) && !pick.getEffectiveAt().isAfter(report.kickoff())) {
                    selected.putIfAbsent(pick.getTeamId(), pick);
                }
            }
            Map<Long, Booster> cards = new HashMap<>();
            if (report.hasKickoff()) {
                for (var play : plays) {
                    if (report.kickoff().equals(play.getMatchStartsAt()) && play.getEffectiveAt().isBefore(report.kickoff())) {
                        cards.put(play.getTeamId(), play.getCard());
                    }
                }
            }
            var countries = snapshot.countries();
            if (cards.values().stream().anyMatch(card -> card != Booster.DOUBLE_POWER)) {
                if (state.getPlayerOverrides() != null) {
                    state.getPlayerOverrides().forEach((id, p) -> countries.putIfAbsent(id, p.getCountry()));
                }
                var missing = snapshot.squads().values().stream().flatMap(Set::stream)
                        .filter(id -> scores.containsKey(id) && countries.get(id) == null).toList();
                if (!missing.isEmpty()) {
                    players.playersById(room.getLeague(), missing).forEach(p -> countries.put(p.getId(), p.getCountry()));
                }
            }
            for (var team : room.getTeams()) {
                var id = team.getId();
                var lines = snapshot.squads().get(id).stream().filter(scores::containsKey)
                        .map(player -> points(player, scores.get(player), snapshot, selected.get(id), cards.get(id)))
                        .sorted(Comparator.comparingDouble(PlayerPoints::points).reversed().thenComparing(PlayerPoints::playerId))
                        .toList();
                double score = lines.stream().mapToDouble(PlayerPoints::points).sum();
                totals.computeIfAbsent(id, ignored -> new TreeMap<>())
                        .computeIfAbsent(week, ignored -> new ArrayList<>())
                        .add(new Match(report.matchId(), report.name(), report.kickoff(), !report.ended(), score, lines,
                                applied));
            }
        }
        return sorted(room.getTeams().stream().map(team -> {
            var weeks = totals.get(team.getId()).entrySet().stream().map(row -> {
                var period = weeksByDate.stream().filter(w -> w.start().equals(row.getKey())).findFirst().orElse(null);
                Integer number = period == null ? null : (int) weeksByDate.stream()
                        .filter(w -> w.start().getYear() == row.getKey().getYear() && !w.start().isAfter(row.getKey())).count();
                return new Week(row.getKey(), row.getValue().stream().mapToDouble(Match::points).sum(), row.getValue(),
                        number, period == null ? null : period.end(), period != null && period.playoffs());
            }).toList();
            return new Score(team.getId(), team.getName(), weeks.stream().mapToDouble(Week::points).sum(), weeks);
        }).toList());
    }

    private static Map<String, Integer> legacyRates(FantasyRuleEngine rules) {
        return rules == null ? null : Map.of("run", rules.run(), "boundary", rules.boundary(), "wicket", rules.wicket());
    }

    private static Map<String, FantasyRuleEngine.PlayerScore> mappedScores(List<FantasyRuleEngine.PlayerScore> players,
                                                                         Map<String, String> mapping) {
        Map<String, FantasyRuleEngine.PlayerScore> scores = new HashMap<>();
        for (var player : players) {
            if (scores.put(mapping.getOrDefault(player.id(), player.id()), player) != null) {
                throw new IllegalArgumentException("Duplicate player mapping");
            }
        }
        return scores;
    }

    private static PlayerPoints points(String id, FantasyRuleEngine.PlayerScore player, SquadHistory.Snapshot snapshot,
                                       WeeklyPickEntity pick, Booster card) {
        int base = player.points();
        double multiplier = pick == null ? 1 : pick.multiplier(id);
        double captain = multiplier == 2 ? base : 0;
        double vice = multiplier == 1.5 ? base * 0.5 : 0;
        double subtotal = base + captain + vice;
        boolean doubled = card != null && card.appliesTo(snapshot.countries().get(id));
        double bonus = doubled ? subtotal : 0;
        return new PlayerPoints(id, player.name(), snapshot.prices().get(id), player.runs(), player.fours(),
                player.sixes(), player.wickets(), base, captain, vice, doubled ? card : null, bonus, subtotal + bonus,
                player.breakdown(), player.contributions());
    }

    private static List<Entry> sorted(List<Score> entries) {
        var ordered = entries.stream().sorted(Comparator.comparingDouble(Score::points).reversed()
                .thenComparing(Score::teamId, Comparator.nullsLast(Comparator.naturalOrder()))).toList();
        List<Entry> result = new ArrayList<>();
        int rank = 0;
        for (var score : ordered) {
            if (result.isEmpty() || result.getLast().points() != score.points()) rank = result.size() + 1;
            result.add(new Entry(rank, score.teamId(), score.name(), score.points(), score.weeks()));
        }
        return List.copyOf(result);
    }
}
