package com.ipl.backend_ipl_auction.auction.service;

import com.ipl.backend_ipl_auction.persistence.entity.RoomEntity;
import com.ipl.backend_ipl_auction.persistence.repository.IplFixtureRepository;
import com.ipl.backend_ipl_auction.persistence.repository.RoomRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;

@Service
public class TradeWindows {
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private final IplFixtureRepository fixtures;
    private final RoomRepository rooms;
    private final int season;
    private final Clock clock;

    @Autowired
    public TradeWindows(IplFixtureRepository fixtures, RoomRepository rooms, @Value("${fantasy.season:2027}") int season) {
        this(fixtures, rooms, season, Clock.systemUTC());
    }

    public TradeWindows(IplFixtureRepository fixtures, RoomRepository rooms, int season, Clock clock) {
        this.fixtures = fixtures;
        this.rooms = rooms;
        this.season = season;
        this.clock = clock;
    }

    Instant now() {
        return clock.instant();
    }

    public enum Phase {
        AWAITING_SETUP, SCHEDULED, FIRST_WINDOW, SECOND_WINDOW, CLOSED,
        PRE_SEASON, WAITING, CONFIRM_FINISH, MID_SEASON, NO_SCHEDULE
    }

    public record Schedule(LocalDateTime tradeOpensAt, LocalDateTime tradeClosesAt,
                           LocalDateTime secondTradeOpensAt, LocalDateTime secondTradeClosesAt) {}

    public record Interval(Instant opensAt, Instant closesAt) {}

    public record Window(Phase phase, Instant closesAt, Instant match35Start, Instant match36Start,
                         Instant opensAt, List<Interval> intervals) {
        Window(Phase phase, Instant closesAt, Instant match35Start, Instant match36Start) {
            this(phase, closesAt, match35Start, match36Start, null, List.of());
        }

        void requireOpen() {
            if (closesAt == null) throw new IllegalStateException("The trading window is closed.");
        }
    }

    void configure(String roomId, Schedule schedule, Instant now) {
        var room = rooms.findByRoomCode(roomId).orElseThrow();
        if (!Boolean.TRUE.equals(room.getTradeSetupPending()) || room.getTradeOpensAt() != null) {
            throw new IllegalStateException("This room already has a trading schedule.");
        }
        var start = schedule.tradeOpensAt();
        var end = schedule.tradeClosesAt();
        var secondStart = schedule.secondTradeOpensAt();
        var secondEnd = schedule.secondTradeClosesAt();
        if (start == null || end == null) {
            throw new IllegalArgumentException("Set the opening and closing times for trading.");
        }
        if (!start.isBefore(end)) {
            throw new IllegalArgumentException("The first trade window must close after it opens.");
        }
        if (!end.atZone(INDIA).toInstant().isAfter(now)) {
            throw new IllegalArgumentException("Choose a future closing time for the first trade window.");
        }
        if (secondStart != null || secondEnd != null) {
            if (secondStart == null || secondEnd == null
                    || !secondStart.isBefore(secondEnd) || secondStart.isBefore(end)) {
                throw new IllegalArgumentException("Choose a second trade window after the first, without overlap.");
            }
            room.setSecondTradeOpensAt(secondStart.atZone(INDIA).toInstant());
            room.setSecondTradeClosesAt(secondEnd.atZone(INDIA).toInstant());
        }
        room.setTradeOpensAt(start.atZone(INDIA).toInstant());
        room.setTradeClosesAt(end.atZone(INDIA).toInstant());
        room.setTradeSetupPending(false);
        rooms.save(room);
    }

    private Window configured(RoomEntity room, Instant now) {
        var first = new Interval(room.getTradeOpensAt(), room.getTradeClosesAt());
        var intervals = room.getSecondTradeOpensAt() == null ? List.of(first)
                : List.of(first, new Interval(room.getSecondTradeOpensAt(), room.getSecondTradeClosesAt()));
        for (var interval : intervals) {
            if (now.isBefore(interval.opensAt())) {
                return new Window(Phase.SCHEDULED, null, null, null, interval.opensAt(), intervals);
            }
            if (now.isBefore(interval.closesAt())) {
                var phase = interval.equals(first) ? Phase.FIRST_WINDOW : Phase.SECOND_WINDOW;
                return new Window(phase, interval.closesAt(), null, null, interval.opensAt(), intervals);
            }
        }
        return new Window(Phase.CLOSED, null, null, null, null, intervals);
    }

    Window current(String room, Instant now) {
        var entity = rooms.findByRoomCode(room).orElseThrow();
        if (entity.getTradeOpensAt() != null) return configured(entity, now);
        if (Boolean.TRUE.equals(entity.getTradeSetupPending())) {
            return new Window(Phase.AWAITING_SETUP, null, null, null);
        }
        // Rooms created before custom windows retain their fixture schedule.
        var times = new HashMap<Integer, Instant>();
        for (var match : fixtures.findBySeasonAndMatchNumberIn(season, List.of(1, 35, 36))) {
            times.put(match.getMatchNumber(), match.getStartsAtIst().atZone(INDIA).toInstant());
        }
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
        if (current(room, now).phase() != Phase.CONFIRM_FINISH) {
            throw new IllegalStateException("Confirm the end of match 35 once, before match 36 starts.");
        }
        var entity = rooms.findByRoomCode(room).orElseThrow();
        entity.setMidseasonOpenedAt(now);
        rooms.save(entity);
    }
}
