package com.ipl.backend_ipl_auction.fantasy;

import com.ipl.backend_ipl_auction.auction.model.League;
import com.ipl.backend_ipl_auction.fantasy.FixtureController.Match;
import com.ipl.backend_ipl_auction.fantasy.FixtureController.SeasonSchedule;
import com.ipl.backend_ipl_auction.persistence.entity.*;
import com.ipl.backend_ipl_auction.persistence.repository.BoosterPlayRepository;
import com.ipl.backend_ipl_auction.persistence.repository.IplFixtureRepository;
import com.ipl.backend_ipl_auction.persistence.repository.RoomRepository;
import com.ipl.backend_ipl_auction.persistence.repository.WeeklyPickRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static com.ipl.backend_ipl_auction.fantasy.WeeklyPickService.INDIA;
import static com.ipl.backend_ipl_auction.fantasy.WeeklyPickService.weekOf;

@Service
public class RoomSchedule {
    private static final Set<String> IPL_TEAMS = Set.of("CSK", "DC", "GT", "KKR", "LSG", "MI", "PBKS", "RCB", "RR", "SRH");
    private static final Set<String> IPL_STAGES = Set.of("League", "Qualifier 1", "Eliminator", "Qualifier 2", "Final");
    private final RoomRepository rooms;
    private final IplFixtureRepository fixtures;
    private final BoosterPlayRepository boosters;
    private final WeeklyPickRepository picks;
    private final int season;
    private final Clock clock;

    @Autowired
    public RoomSchedule(RoomRepository rooms, IplFixtureRepository fixtures, BoosterPlayRepository boosters,
                        WeeklyPickRepository picks, @Value("${fantasy.season:2027}") int season) {
        this(rooms, fixtures, boosters, picks, season, Clock.systemUTC());
    }

    RoomSchedule(RoomRepository rooms, IplFixtureRepository fixtures, BoosterPlayRepository boosters,
                 WeeklyPickRepository picks, int season, Clock clock) {
        this.rooms = rooms;
        this.fixtures = fixtures;
        this.boosters = boosters;
        this.picks = picks;
        this.season = season;
        this.clock = clock;
    }

    public record Edit(Integer matchNumber, String stage, String teamOne, String teamTwo,
                       LocalDateTime startsAtIst, String venue) {}

    Instant now() {
        return clock.instant();
    }

    int season() {
        return season;
    }

    @Transactional(readOnly = true)
    public LocalDate firstWeek(String code) {
        var room = rooms.findByRoomCode(code.toLowerCase(Locale.ROOT)).orElseThrow();
        return calendar(room).matches().stream().findFirst().map(Match::weekStart).orElse(null);
    }

    @Transactional(readOnly = true)
    public SeasonSchedule read(String code) {
        return calendar(rooms.findByRoomCode(code.toLowerCase(Locale.ROOT)).orElseThrow());
    }

    private List<RoomWeek> weeks(RoomEntity room) {
        return MatchWeeks.forRoom(room).stream().filter(w -> w.start().getYear() == season).toList();
    }

    @Transactional(readOnly = true)
    public List<RoomWeek> weeks(String code) {
        return weeks(rooms.findWithWeeksByRoomCode(code).orElseThrow());
    }

    // Called inside the transaction saving a captain pair or a booster.
    List<RoomWeek> lockWeeks(String code) {
        return weeks(rooms.lockByRoomCode(code).orElseThrow());
    }

    private SeasonSchedule calendar(RoomEntity room) {
        Map<Integer, Match> matches = new HashMap<>();
        for (var match : FixtureController.baseline(fixtures, season, room.getLeague()).matches()) {
            matches.put(match.matchNumber(), match);
        }
        room.getFixtures().forEach((number, row) -> {
            if (row.season() != season) return;
            var kickoff = row.startsAtIst().atZone(INDIA);
            String venue = room.getLeague() == League.WPL && season == Wpl2027.SEASON
                    ? Wpl2027.venueLabel(row.venue(), matches.get(number)) : row.venue();
            matches.put(number, new Match(number, row.stage(), row.teamOne(), row.teamTwo(), venue,
                    kickoff.toOffsetDateTime(), weekOf(kickoff.toInstant()), false));
        });
        var weeks = weeks(room);
        return new SeasonSchedule(season, INDIA.getId(), matches.values().stream()
                .map(match -> MatchWeeks.assign(weeks, match))
                .sorted(Comparator.comparing(Match::startsAt).thenComparingInt(Match::matchNumber)).toList(), weeks);
    }

    @Transactional
    public SeasonSchedule saveWeeks(String code, String subject, List<RoomWeek> weeks) {
        var room = rooms.lockByRoomCode(code.toLowerCase(Locale.ROOT)).orElseThrow();
        if (subject == null || !subject.equals(room.getAuctioneerGoogleSubject())) {
            throw new SecurityException("Only the auctioneer for this room can set match weeks.");
        }
        MatchWeeks.validate(season, weeks);
        var previous = calendar(room);
        var now = now();
        Map<LocalDate, LocalDate> moves = new HashMap<>();
        Set<LocalDate> started = new HashSet<>();
        for (var match : previous.matches()) {
            var target = MatchWeeks.assign(weeks, match).weekStart();
            if (!match.startsAt().toInstant().isAfter(now)) {
                if (!match.weekStart().equals(target)) {
                    throw new IllegalArgumentException("Keep match " + match.matchNumber()
                            + " in the week starting " + match.weekStart() + ". It has already started.");
                }
                started.add(target);
            }
            // A weekly pair follows the first fixture of its original week. Latest saved pair wins a merge.
            moves.putIfAbsent(match.weekStart(), target);
        }
        var ids = room.getTeams().stream().map(TeamEntity::getId).toList();
        if (!ids.isEmpty()) {
            for (var pick : picks.findByTeamIdInOrderByIdDesc(ids)) {
                var target = moves.get(pick.getWeekStart());
                if (target == null || target.equals(pick.getWeekStart())) continue;
                if (started.contains(target)) {
                    throw new IllegalArgumentException("A saved captain pair cannot move into a week already in play.");
                }
                pick.setWeekStart(target);
            }
            moveBoosters(boosters.findByTeamIdIn(ids), weeks, moves);
        }
        room.getWeeks().removeIf(w -> w.start().getYear() == season);
        room.getWeeks().addAll(weeks);
        return calendar(room);
    }

    // Preserve each card's exact kickoff and avoid transient clashes on the unique team/week index.
    private void moveBoosters(List<BoosterPlayEntity> cards, List<RoomWeek> weeks, Map<LocalDate, LocalDate> moves) {
        Map<Long, Set<LocalDate>> occupied = new HashMap<>();
        Map<BoosterPlayEntity, LocalDate> pending = new LinkedHashMap<>();
        for (var card : cards) {
            var start = card.getMatchStartsAt();
            var target = start == null || start.atZone(INDIA).getYear() != season
                    ? moves.getOrDefault(card.getWeekStart(), card.getWeekStart()) : MatchWeeks.start(weeks, start);
            if (!occupied.computeIfAbsent(card.getTeamId(), ignored -> new HashSet<>()).add(target)) {
                throw new IllegalArgumentException("These dates put two of a team's boosters in the week of " + target + ".");
            }
            if (!target.equals(card.getWeekStart())) pending.put(card, target);
        }
        while (!pending.isEmpty()) {
            var next = pending.entrySet().stream().filter(entry -> cards.stream().noneMatch(card ->
                    card.getTeamId().equals(entry.getKey().getTeamId()) && card.getWeekStart().equals(entry.getValue())))
                    .findFirst().orElseThrow(() -> new IllegalArgumentException("Conflicting booster dates."));
            var card = next.getKey();
            card.reschedule(next.getValue(), card.getMatchStartsAt());
            pending.remove(card);
            boosters.flush();
        }
    }

    private static boolean validTeams(League league, Edit edit) {
        if (edit.teamOne() == null || edit.teamTwo() == null || edit.teamOne().equals(edit.teamTwo())) return false;
        if (league == League.WPL) {
            return Wpl2027.validTeam(edit.teamOne(), edit.stage(), true)
                    && Wpl2027.validTeam(edit.teamTwo(), edit.stage(), false);
        }
        return IPL_TEAMS.contains(edit.teamOne()) && IPL_TEAMS.contains(edit.teamTwo());
    }

    @Transactional
    public SeasonSchedule save(String code, String subject, Edit edit) {
        var room = rooms.lockByRoomCode(code.toLowerCase(Locale.ROOT)).orElseThrow();
        if (subject == null || !subject.equals(room.getAuctioneerGoogleSubject())) {
            throw new SecurityException("Only the auctioneer for this room can change matches.");
        }
        var matches = calendar(room).matches();
        if (!validTeams(room.getLeague(), edit)) {
            throw new IllegalArgumentException("Choose two different " + room.getLeague() + " teams.");
        }
        var stages = room.getLeague() == League.WPL ? Wpl2027.STAGES : IPL_STAGES;
        if (edit.stage() == null || !stages.contains(edit.stage()) || edit.venue() == null
                || edit.venue().isBlank() || edit.venue().strip().length() > 100) {
            throw new IllegalArgumentException("Choose a stage and enter a venue of up to 100 characters.");
        }
        var start = edit.startsAtIst();
        if (start == null || start.getYear() != season || start.getSecond() != 0 || start.getNano() != 0
                || !start.atZone(INDIA).toInstant().isAfter(now())) {
            throw new IllegalArgumentException("Choose a future kickoff in " + season + " (IST).");
        }
        int number = edit.matchNumber() == null
                ? matches.stream().mapToInt(Match::matchNumber).max().orElse(0) + 1 : edit.matchNumber();
        var kickoff = start.atZone(INDIA).toInstant();
        if (matches.stream().anyMatch(m -> m.matchNumber() != number && m.startsAt().toInstant().equals(kickoff))) {
            throw new IllegalArgumentException("Another match starts at that time. Choose a different kickoff.");
        }
        if (edit.matchNumber() != null) {
            var previous = match(matches, number);
            if (!previous.startsAt().toInstant().isAfter(now())) {
                throw new IllegalArgumentException("A match cannot be changed after kickoff.");
            }
            if (!previous.startsAt().toInstant().equals(kickoff)) rescheduleCards(room, number, kickoff);
        }
        room.getFixtures().put(number, new RoomFixture(season, edit.stage(), edit.teamOne(), edit.teamTwo(),
                start, edit.venue().strip()));
        return calendar(room);
    }

    private static Match match(List<Match> matches, int number) {
        return matches.stream().filter(m -> m.matchNumber() == number).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Choose a match on this room’s schedule."));
    }

    private void rescheduleCards(RoomEntity room, int number, Instant kickoff) {
        var ids = room.getTeams().stream().map(TeamEntity::getId).toList();
        var cards = boosters.findByTeamIdIn(ids);
        var week = MatchWeeks.start(weeks(room), kickoff);
        for (var play : cards) {
            if (!Objects.equals(play.getMatchNumber(), number)) continue;
            if (cards.stream().anyMatch(other -> other != play && other.getTeamId().equals(play.getTeamId())
                    && other.getWeekStart().equals(week))) {
                throw new IllegalArgumentException("A team already has another booster that week. Choose another week.");
            }
            play.reschedule(week, kickoff);
        }
    }

    // Called inside the same transaction as the weekly picks. Serialize with any auctioneer edits.
    void reserve(String code, Long team, Booster card, Integer number, LocalDate week) {
        if (number == null) throw new IllegalArgumentException("Choose one match for this booster.");
        var room = rooms.lockByRoomCode(code).orElseThrow();
        var matches = calendar(room).matches();
        var fixture = match(matches, number);
        var kickoff = fixture.startsAt().toInstant();
        var existing = boosters.findByTeamId(team);
        var play = existing.stream().filter(row -> row.getCard() == card).findFirst()
                .orElseGet(() -> new BoosterPlayEntity(team, card));
        if (play.getMatchNumber() != null) {
            if (number.equals(play.getMatchNumber()) && week.equals(play.getWeekStart())) return;
            throw new IllegalArgumentException("This card is already assigned to match " + play.getMatchNumber() + ".");
        }
        if (!fixture.weekStart().equals(week)) throw new IllegalArgumentException("Choose a match in the selected week.");
        if (matches.stream().filter(m -> m.startsAt().toInstant().equals(kickoff)).count() != 1) {
            throw new IllegalArgumentException("Ask the auctioneer to resolve the duplicate kickoff time.");
        }
        if (existing.stream().anyMatch(row -> row.getCard() != card && week.equals(row.getWeekStart()))) {
            throw new IllegalArgumentException("You can play only one special card per week.");
        }
        var now = now();
        if (!now.isBefore(kickoff)) throw new IllegalArgumentException("That match has already started.");
        play.lockMatch(number, week, kickoff, now);
        boosters.save(play);
    }
}
