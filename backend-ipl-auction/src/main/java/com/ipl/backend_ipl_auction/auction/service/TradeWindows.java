package com.ipl.backend_ipl_auction.auction.service;

import com.ipl.backend_ipl_auction.persistence.entity.RoomEntity;
import com.ipl.backend_ipl_auction.persistence.entity.RoomTradeWindow;
import com.ipl.backend_ipl_auction.persistence.entity.TradeWindowNotice;
import com.ipl.backend_ipl_auction.persistence.repository.IplFixtureRepository;
import com.ipl.backend_ipl_auction.persistence.repository.RoomRepository;
import com.ipl.backend_ipl_auction.persistence.repository.TradeWindowNoticeRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

@Service
public class TradeWindows {
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private final IplFixtureRepository fixtures;
    private final RoomRepository rooms;
    private final TradeWindowNoticeRepository notices;
    private final int season;
    private final Clock clock;

    @Autowired
    public TradeWindows(IplFixtureRepository fixtures, RoomRepository rooms, TradeWindowNoticeRepository notices,
                        @Value("${fantasy.season:2027}") int season) {
        this(fixtures, rooms, notices, season, Clock.systemUTC());
    }

    public TradeWindows(IplFixtureRepository fixtures, RoomRepository rooms, TradeWindowNoticeRepository notices,
                        int season, Clock clock) {
        this.fixtures = fixtures;
        this.rooms = rooms;
        this.notices = notices;
        this.season = season;
        this.clock = clock;
    }

    Instant now() {
        return clock.instant();
    }

    public enum Phase {
        AWAITING_SETUP, SCHEDULED, FIRST_WINDOW, SECOND_WINDOW, OPEN, CLOSED,
        PRE_SEASON, WAITING, CONFIRM_FINISH, MID_SEASON, NO_SCHEDULE
    }

    public record Dates(LocalDateTime opensAt, LocalDateTime closesAt) {}

    // Keep accepting the original two-pair request from already-open clients.
    public record Schedule(LocalDateTime tradeOpensAt, LocalDateTime tradeClosesAt,
                           LocalDateTime secondTradeOpensAt, LocalDateTime secondTradeClosesAt,
                           List<Dates> windows) {
        public Schedule(LocalDateTime start, LocalDateTime end, LocalDateTime secondStart, LocalDateTime secondEnd) {
            this(start, end, secondStart, secondEnd, null);
        }

        public Schedule(List<Dates> windows) {
            this(null, null, null, null, windows);
        }

        List<Dates> additions(int published) {
            boolean first = tradeOpensAt != null || tradeClosesAt != null;
            boolean second = secondTradeOpensAt != null || secondTradeClosesAt != null;
            if (windows != null) {
                if (first || second || windows.isEmpty()) {
                    throw new IllegalArgumentException("Provide only the new trading windows.");
                }
                return windows;
            }
            if (published > 0 && first) {
                throw new IllegalStateException("These trading dates are already published.");
            }
            var dates = new ArrayList<Dates>();
            if (published == 0) dates.add(new Dates(tradeOpensAt, tradeClosesAt));
            if (second || published > 0) dates.add(new Dates(secondTradeOpensAt, secondTradeClosesAt));
            return dates;
        }
    }

    public record Window(Phase phase, Instant closesAt, Instant match35Start, Instant match36Start,
                         Instant opensAt, List<RoomTradeWindow> intervals) {
        Window(Phase phase, Instant closesAt, Instant match35Start, Instant match36Start) {
            this(phase, closesAt, match35Start, match36Start, null, List.of());
        }

        void requireOpen() {
            if (closesAt == null) throw new IllegalStateException("The trading window is closed.");
        }
    }

    void configure(String roomId, Schedule schedule, Instant now) {
        var room = rooms.lockByRoomCode(roomId).orElseThrow();
        var existing = published(room);
        if (existing.isEmpty() && !Boolean.TRUE.equals(room.getTradeSetupPending())) {
            throw new IllegalStateException("This room uses fixture-based trading dates.");
        }

        Instant previousClose = existing.isEmpty() ? null : existing.getLast().closesAt();
        var additions = new ArrayList<RoomTradeWindow>();
        for (var dates : schedule.additions(existing.size())) {
            int number = existing.size() + additions.size() + 1;
            String label = switch (number) {
                case 1 -> "the first window";
                case 2 -> "the second window";
                default -> "window " + number;
            };
            if (dates == null || dates.opensAt() == null || dates.closesAt() == null) {
                throw new IllegalArgumentException("Set the opening and closing times for " + label + ".");
            }
            var start = dates.opensAt().atZone(INDIA).toInstant();
            var end = dates.closesAt().atZone(INDIA).toInstant();
            if (!start.isBefore(end)) {
                throw new IllegalArgumentException("Window " + number + " must close after it opens.");
            }
            if (!end.isAfter(now)) {
                throw new IllegalArgumentException("Choose a future closing time for " + label + ".");
            }
            if (previousClose != null && start.isBefore(previousClose)) {
                throw new IllegalArgumentException("Schedule " + label + " after the previous window, without overlap.");
            }
            additions.add(new RoomTradeWindow(start, end));
            previousClose = end;
        }

        // Copy old dates only on the first append. Never requeue their opening emails.
        if (room.getTradeWindows().isEmpty()) room.getTradeWindows().addAll(existing);
        room.getTradeWindows().addAll(additions);
        room.setTradeSetupPending(false);
        additions.forEach(interval -> queueOpening(room, interval.opensAt(), interval.closesAt()));
        rooms.save(room);
    }

    private List<RoomTradeWindow> published(RoomEntity room) {
        if (!room.getTradeWindows().isEmpty()) return List.copyOf(room.getTradeWindows());
        if (room.getTradeOpensAt() == null) return List.of();
        var first = new RoomTradeWindow(room.getTradeOpensAt(), room.getTradeClosesAt());
        if (room.getSecondTradeOpensAt() == null) return List.of(first);
        return List.of(first, new RoomTradeWindow(room.getSecondTradeOpensAt(), room.getSecondTradeClosesAt()));
    }

    private void queueOpening(RoomEntity room, Instant opensAt, Instant closesAt) {
        notices.saveAll(room.getTeams().stream()
                .map(team -> new TradeWindowNotice(team.getId(), opensAt, closesAt)).toList());
    }

    private Window configured(List<RoomTradeWindow> intervals, Instant now) {
        for (int index = 0; index < intervals.size(); index++) {
            var interval = intervals.get(index);
            if (now.isBefore(interval.opensAt())) {
                return new Window(Phase.SCHEDULED, null, null, null, interval.opensAt(), intervals);
            }
            if (now.isBefore(interval.closesAt())) {
                var phase = switch (index) {
                    case 0 -> Phase.FIRST_WINDOW;
                    case 1 -> Phase.SECOND_WINDOW;
                    default -> Phase.OPEN;
                };
                return new Window(phase, interval.closesAt(), null, null, interval.opensAt(), intervals);
            }
        }
        return new Window(Phase.CLOSED, null, null, null, null, intervals);
    }

    Window current(String room, Instant now) {
        var entity = rooms.findWithTradeWindowsByRoomCode(room).orElseThrow();
        var intervals = published(entity);
        if (!intervals.isEmpty()) return configured(intervals, now);
        if (Boolean.TRUE.equals(entity.getTradeSetupPending())) {
            return new Window(Phase.AWAITING_SETUP, null, null, null);
        }
        // Rooms created before custom windows retain their fixture schedule.
        var times = new HashMap<Integer, Instant>();
        for (var match : fixtures.findBySeasonAndMatchNumberIn(season, List.of(1, 35, 36))) {
            times.put(match.getMatchNumber(), match.getStartsAtIst().atZone(INDIA).toInstant());
        }
        rooms.findWithFixturesByRoomCode(room).orElseThrow().getFixtures().forEach((number, match) -> {
            if (match.season() == season) times.put(number, match.startsAtIst().atZone(INDIA).toInstant());
        });
        Instant first = times.get(1), start = times.get(35), end = times.get(36);
        if (first != null) {
            var cutoff = first.atZone(INDIA).toLocalDate().minusDays(1).atTime(18, 0).atZone(INDIA).toInstant();
            if (now.isBefore(cutoff)) return new Window(Phase.PRE_SEASON, cutoff, start, end);
        }
        if (start == null || end == null || !start.isBefore(end)) {
            return new Window(Phase.NO_SCHEDULE, null, start, end);
        }
        if (!now.isAfter(start)) return new Window(first == null ? Phase.NO_SCHEDULE : Phase.WAITING, null, start, end);
        if (!now.isBefore(end)) return new Window(Phase.CLOSED, null, start, end);
        var opened = entity.getMidseasonOpenedAt();
        if (opened == null || opened.isBefore(start)) return new Window(Phase.CONFIRM_FINISH, null, start, end);
        return new Window(Phase.MID_SEASON, end, start, end);
    }

    void confirmFinish(String room, Instant now) {
        var entity = rooms.lockByRoomCode(room).orElseThrow();
        var window = current(room, now);
        if (window.phase() != Phase.CONFIRM_FINISH) {
            throw new IllegalStateException("Confirm the end of match 35 once, before match 36 starts.");
        }
        entity.setMidseasonOpenedAt(now);
        queueOpening(entity, now, window.match36Start());
        rooms.save(entity);
    }
}
