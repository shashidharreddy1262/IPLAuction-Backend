package com.ipl.backend_ipl_auction.fantasy;

import com.ipl.backend_ipl_auction.auction.model.AuctionStatus;
import com.ipl.backend_ipl_auction.auction.model.Player;
import com.ipl.backend_ipl_auction.auction.service.AuctionRoomService;
import com.ipl.backend_ipl_auction.persistence.entity.BoosterPlayEntity;
import com.ipl.backend_ipl_auction.persistence.entity.WeeklyPickEntity;
import com.ipl.backend_ipl_auction.persistence.entity.RoomWeek;
import com.ipl.backend_ipl_auction.persistence.repository.BoosterPlayRepository;
import com.ipl.backend_ipl_auction.persistence.repository.ReplacementRepository;
import com.ipl.backend_ipl_auction.persistence.repository.WeeklyPickRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAdjusters;
import java.util.*;

@Service
@RequiredArgsConstructor
public class WeeklyPickService {
    static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private final AuctionRoomService rooms;
    private final WeeklyPickRepository picks;
    private final BoosterPlayRepository boosters;
    private final ReplacementRepository replacements;
    private final TransactionTemplate transactions;
    private final RoomSchedule calendar;

    public record Selection(String weekStart, String captainId, String viceCaptainId, Booster booster, Integer matchNumber) {
        public Selection(String weekStart, String captainId, String viceCaptainId) {
            this(weekStart, captainId, viceCaptainId, null, null);
        }
    }
    public record PickChange(String captain, String viceCaptain, String savedAt) {}
    public record WeekHistory(String weekStart, List<PickChange> picks, Booster booster, String lockedAt,
                              Integer matchNumber, String matchStartsAt) {}
    public record Schedule(String currentWeek, List<Selection> selections, Map<Booster, String> boosterWeeks,
                           Map<Booster, Integer> boosterMatches, List<WeekHistory> history, List<RoomWeek> weeks) {}

    static LocalDate weekOf(Instant instant) {
        return instant.atZone(INDIA).toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    public Schedule schedule(String room, String session, Selection selection) {
        var state = rooms.requireRoom(room);
        state.getLock().lock();
        try {
            if (state.getAuctionStatus() != AuctionStatus.ENDED) {
                throw new IllegalStateException("Weekly picks open after the auction ends.");
            }
            Long team = state.getTeamSessions().entrySet().stream()
                    .filter(entry -> entry.getValue().equals(session)).map(Map.Entry::getKey).findFirst()
                    .orElseThrow(() -> new IllegalStateException("Rejoin as a participant to play booster cards."));
            Instant now = calendar.now();
            var weeks = calendar.weeks(state.getRoomId());
            var today = now.atZone(INDIA).toLocalDate();
            // Off days between the league and playoffs should not re-open a completed week.
            LocalDate currentWeek = weeks.isEmpty() ? weekOf(now) : weeks.stream().filter(w -> w.contains(today))
                    .map(RoomWeek::start).findFirst().orElse(today);
            if (selection != null) {
                LocalDate start;
                try {
                    start = LocalDate.parse(Objects.toString(selection.weekStart(), ""));
                } catch (DateTimeParseException invalid) {
                    throw new IllegalArgumentException("Choose a valid week.");
                }
                if (!weeks.isEmpty() && weeks.stream().noneMatch(w -> w.start().equals(start)
                        && !w.end().isBefore(today))) {
                    throw new IllegalArgumentException("Choose a current or future week from this room’s schedule.");
                }
                if (weeks.isEmpty() && (start.getDayOfWeek() != DayOfWeek.MONDAY || start.isBefore(currentWeek) || start.getYear() > 9999)) {
                    throw new IllegalArgumentException("Choose a Monday in the current or a future week.");
                }
                var card = selection.booster();
                var squad = state.getTeams().get(team).getPlayers();
                boolean savePair = selection.captainId() != null || selection.viceCaptainId() != null;
                var pair = squad.stream().filter(p -> p.getId().equals(selection.captainId())
                        || p.getId().equals(selection.viceCaptainId())).toList();
                if ((savePair || card == null) && pair.size() != 2) {
                    throw new IllegalArgumentException("Choose two different players from your own squad.");
                }
                if (card == null && selection.matchNumber() != null) {
                    throw new IllegalArgumentException("Choose a booster for the selected match.");
                }
                if (card != null && squad.isEmpty()) throw new IllegalArgumentException("Your squad has no players.");
                // Commit both choices under the room lock. A retry cannot change a card's activation time.
                try {
                    transactions.executeWithoutResult(tx -> {
                        var locked = calendar.lockSchedule(state.getRoomId());
                        if (!weeks.equals(locked.weeks())) {
                            throw new IllegalArgumentException("The match weeks changed. Refresh and choose the new week.");
                        }
                        Instant savedAt = calendar.now();
                        if (savePair) calendar.checkCaptains(locked, start, pair, savedAt);
                        if (card != null) calendar.reserve(locked, team, squad, card, selection.matchNumber(), start, savedAt);
                        if (savePair) {
                            var pick = new WeeklyPickEntity();
                            pick.setWeekStart(start);
                            pick.setTeamId(team);
                            pick.setCaptainId(selection.captainId());
                            pick.setViceCaptainId(selection.viceCaptainId());
                            pick.setEffectiveAt(savedAt);
                            picks.save(pick);
                        }
                    });
                } catch (DataIntegrityViolationException conflict) {
                    throw new IllegalStateException("Could not save these choices. Refresh to check your cards.", conflict);
                }
            }
            Map<Booster, String> used = new EnumMap<>(Booster.class);
            Map<Booster, Integer> matches = new EnumMap<>(Booster.class);
            Map<LocalDate, BoosterPlayEntity> cards = new HashMap<>();
            for (var play : boosters.findByTeamId(team)) {
                used.put(play.getCard(), play.getWeekStart().toString());
                if (play.getMatchNumber() != null) matches.put(play.getCard(), play.getMatchNumber());
                cards.put(play.getWeekStart(), play);
            }
            // A previously selected player may have moved to another squad or left the room's pool.
            var rows = picks.findByTeamIdOrderByIdDesc(team);
            Map<String, String> names = new HashMap<>();
            state.getTeams().values().forEach(owner -> owner.getPlayers().forEach(p -> names.put(p.getId(), p.getName())));
            if (rows.stream().anyMatch(p -> !names.containsKey(p.getCaptainId()) || !names.containsKey(p.getViceCaptainId()))) {
                replacements.findByRoomCodeOrderByIdAsc(state.getRoomId())
                        .forEach(change -> names.put(change.getOutgoingId(), change.getOutgoingName()));
            }
            Map<LocalDate, Selection> latest = new TreeMap<>();
            Map<LocalDate, List<PickChange>> changes = new TreeMap<>(Comparator.reverseOrder());
            cards.keySet().forEach(day -> changes.put(day, new ArrayList<>()));
            for (var pick : rows) {
                changes.computeIfAbsent(pick.getWeekStart(), day -> new ArrayList<>()).add(new PickChange(
                        names.getOrDefault(pick.getCaptainId(), pick.getCaptainId()),
                        names.getOrDefault(pick.getViceCaptainId(), pick.getViceCaptainId()),
                        pick.getEffectiveAt().toString()));
                if (!pick.getWeekStart().isBefore(currentWeek)) {
                    latest.putIfAbsent(pick.getWeekStart(), new Selection(pick.getWeekStart().toString(),
                            pick.getCaptainId(), pick.getViceCaptainId()));
                }
            }
            var history = changes.entrySet().stream().map(entry -> {
                var play = cards.get(entry.getKey());
                return new WeekHistory(entry.getKey().toString(), List.copyOf(entry.getValue()),
                        play == null ? null : play.getCard(), play == null ? null : play.getEffectiveAt().toString(),
                        play == null ? null : play.getMatchNumber(),
                        play == null || play.getMatchStartsAt() == null ? null : play.getMatchStartsAt().toString());
            }).toList();
            return new Schedule(currentWeek.toString(), List.copyOf(latest.values()), used, matches, history, weeks);
        } finally {
            state.getLock().unlock();
        }
    }
}
