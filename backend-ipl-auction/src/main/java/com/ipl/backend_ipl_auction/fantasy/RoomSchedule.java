package com.ipl.backend_ipl_auction.fantasy;

import com.ipl.backend_ipl_auction.auction.model.League;
import com.ipl.backend_ipl_auction.auction.model.Player;
import com.ipl.backend_ipl_auction.fantasy.FixtureController.Match;
import com.ipl.backend_ipl_auction.fantasy.FixtureController.PickDeadlines;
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
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

import static com.ipl.backend_ipl_auction.fantasy.WeeklyPickService.INDIA;
import static com.ipl.backend_ipl_auction.fantasy.WeeklyPickService.weekOf;

@Service
public class RoomSchedule {
    private static final DateTimeFormatter DEADLINE_LABEL =
            DateTimeFormatter.ofPattern("d MMM, h:mm a", Locale.ENGLISH).withZone(INDIA);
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

    public RoomSchedule(RoomRepository rooms, IplFixtureRepository fixtures, BoosterPlayRepository boosters,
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
    SeasonSchedule lockSchedule(String code) {
        return calendar(rooms.lockByRoomCode(code).orElseThrow());
    }

    void checkCaptains(SeasonSchedule schedule, LocalDate week, List<Player> pair, Instant now) {
        // Include finished matches. A later game must never reopen this week's captain picks.
        var matches = schedule.matches().stream().filter(m -> m.weekStart().equals(week)).toList();
        var first = matches.stream().min(Comparator.comparing(Match::startsAt))
                .orElseThrow(() -> new IllegalArgumentException("Choose a week with a scheduled match."));
        checkDeadline(first, now, schedule.deadlines().captainMinutes(), "Captain and vice-captain picks for this week");
        if (pair.stream().anyMatch(player -> matches.stream().noneMatch(match -> playing(player, match)))) {
            throw new IllegalArgumentException("Choose two players from teams playing this week.");
        }
    }

    private static boolean playing(Player player, Match match) {
        var team = Objects.toString(player.getFranchise(), "").strip();
        return team.equalsIgnoreCase(match.teamOne()) || team.equalsIgnoreCase(match.teamTwo());
    }

    private static void checkDeadline(Match match, Instant now, int minutes, String subject) {
        var deadline = match.startsAt().toInstant().minus(Duration.ofMinutes(minutes));
        if (!now.isBefore(deadline)) {
            throw new IllegalArgumentException(subject + " closed at " + DEADLINE_LABEL.format(deadline) + " IST.");
        }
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
        var deadlines = new PickDeadlines(
                Objects.requireNonNullElse(room.getCaptainLockMinutes(), PickDeadlines.DEFAULT.captainMinutes()),
                Objects.requireNonNullElse(room.getBoosterLockMinutes(), PickDeadlines.DEFAULT.boosterMinutes()));
        return new SeasonSchedule(season, INDIA.getId(), matches.values().stream()
                .map(match -> MatchWeeks.assign(weeks, match))
                .sorted(Comparator.comparing(Match::startsAt).thenComparingInt(Match::matchNumber)).toList(), weeks, deadlines);
    }

    @Transactional
    public SeasonSchedule saveDeadlines(String code, String subject, PickDeadlines deadlines) {
        var room = rooms.lockByRoomCode(code.toLowerCase(Locale.ROOT)).orElseThrow();
        if (subject == null || !subject.equals(room.getAuctioneerGoogleSubject())) {
            throw new SecurityException("Only the auctioneer for this room can set pick deadlines.");
        }
        if (deadlines.captainMinutes() == null || deadlines.captainMinutes() < 0
                || deadlines.boosterMinutes() == null || deadlines.boosterMinutes() < 0) {
            throw new IllegalArgumentException("Enter zero or more minutes for both deadlines.");
        }
        room.setCaptainLockMinutes(deadlines.captainMinutes());
        room.setBoosterLockMinutes(deadlines.boosterMinutes());
        return calendar(room);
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
    void reserve(SeasonSchedule schedule, Long team, List<Player> squad, Booster card, Integer number, LocalDate week, Instant now) {
        if (number == null) throw new IllegalArgumentException("Choose one match for this booster.");
        var matches = schedule.matches();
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
        if (!now.isBefore(kickoff)) throw new IllegalArgumentException("That match has already started.");
        checkDeadline(fixture, now, schedule.deadlines().boosterMinutes(), "Season boosters for match " + number);
        if (squad.stream().noneMatch(player -> playing(player, fixture))) {
            throw new IllegalArgumentException("Your squad has no players from either team in this match.");
        }
        play.lockMatch(number, week, kickoff, now);
        boosters.save(play);
    }
}
