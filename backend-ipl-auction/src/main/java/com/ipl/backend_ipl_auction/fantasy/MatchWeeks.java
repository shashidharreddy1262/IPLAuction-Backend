package com.ipl.backend_ipl_auction.fantasy;

import com.ipl.backend_ipl_auction.auction.model.League;
import com.ipl.backend_ipl_auction.fantasy.FixtureController.Match;
import com.ipl.backend_ipl_auction.persistence.entity.RoomEntity;
import com.ipl.backend_ipl_auction.persistence.entity.RoomWeek;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static com.ipl.backend_ipl_auction.fantasy.WeeklyPickService.INDIA;

/** Room-specific boundaries shared by fixtures, selections and scoring. */
public final class MatchWeeks {
    private MatchWeeks() {}

    public static List<RoomWeek> forRoom(RoomEntity room) {
        var saved = room.getWeeks();
        if (room.getLeague() == League.WPL && saved.stream().noneMatch(w -> w.start().getYear() == Wpl2027.SEASON)) {
            return Stream.concat(saved.stream(), Wpl2027.WEEKS.stream())
                    .sorted(Comparator.comparing(RoomWeek::start)).toList();
        }
        return List.copyOf(saved);
    }

    static LocalDate start(List<RoomWeek> weeks, Instant kickoff) {
        LocalDate date = kickoff.atZone(INDIA).toLocalDate();
        return weeks.stream().filter(w -> w.contains(date)).findFirst()
                .map(RoomWeek::start).orElseGet(() -> WeeklyPickService.weekOf(kickoff));
    }

    static void validate(int season, List<RoomWeek> weeks) {
        if (weeks == null || weeks.isEmpty() || weeks.size() > 366) {
            throw new IllegalArgumentException("Set the dates for at least one league week.");
        }
        RoomWeek prior = null;
        for (var week : weeks) {
            if (week == null || week.start() == null || week.end() == null || week.start().getYear() != season
                    || week.end().getYear() != season || week.end().isBefore(week.start())) {
                throw new IllegalArgumentException("Each week needs a valid start and end date in " + season + ".");
            }
            if (prior == null ? week.playoffs() : prior.playoffs()) {
                throw new IllegalArgumentException("Put one playoff week after the league weeks.");
            }
            if (prior != null && (!week.start().isAfter(prior.end())
                    || !week.playoffs() && !week.start().equals(prior.end().plusDays(1)))) {
                throw new IllegalArgumentException("Keep league weeks consecutive and avoid overlapping dates.");
            }
            prior = week;
        }
    }

    static Match assign(List<RoomWeek> weeks, Match match) {
        if (weeks.isEmpty()) return match;
        var date = match.startsAt().toLocalDate();
        boolean playoffs = !"League".equalsIgnoreCase(match.stage());
        var week = weeks.stream().filter(w -> w.contains(date) && w.playoffs() == playoffs).findFirst();
        if (week.isEmpty()) {
            String stage = playoffs ? "playoff" : "league";
            throw new IllegalArgumentException("Include match " + match.matchNumber() + " (" + date
                    + ") in a " + stage + " week. Adjust the week dates first.");
        }
        return new Match(match.matchNumber(), match.stage(), match.teamOne(), match.teamTwo(), match.venue(),
                match.startsAt(), week.get().start(), match.dummy());
    }
}
