package com.ipl.backend_ipl_auction.fantasy;

import com.ipl.backend_ipl_auction.fantasy.FixtureController.Match;
import com.ipl.backend_ipl_auction.persistence.entity.RoomWeek;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static com.ipl.backend_ipl_auction.fantasy.WeeklyPickService.INDIA;

/** Shared starting calendar. Each room stores only its own changes. */
final class Wpl2027 {
    private Wpl2027() {}

    static final int SEASON = 2027;
    static final Set<String> TEAMS = Set.of("DC", "GG", "MI", "RCB", "UPW");
    static final Set<String> STAGES = Set.of("League", "Eliminator", "Final");
    static final List<RoomWeek> WEEKS = List.of(
            new RoomWeek(date(1, 14), date(1, 15), false),
            new RoomWeek(date(1, 16), date(1, 22), false),
            new RoomWeek(date(1, 23), date(1, 29), false),
            new RoomWeek(date(1, 30), date(2, 3), false),
            new RoomWeek(date(2, 5), date(2, 7), true));

    static final List<Match> MATCHES = List.of(
            match(1, 1, 14, "RCB", "MI"),
            match(2, 1, 15, "GG", "UPW"),
            match(3, 1, 16, "DC", "RCB"),
            match(4, 1, 17, "UPW", "MI"),
            match(5, 1, 18, "GG", "DC"),
            match(6, 1, 19, "RCB", "UPW"),
            match(7, 1, 20, "GG", "MI"),
            match(8, 1, 21, "UPW", "DC"),
            match(9, 1, 22, "GG", "RCB"),
            match(10, 1, 23, "DC", "MI"),
            match(11, 1, 24, "UPW", "GG"),
            match(12, 1, 26, "MI", "RCB"),
            match(13, 1, 27, "DC", "GG"),
            match(14, 1, 28, "MI", "UPW"),
            match(15, 1, 29, "RCB", "DC"),
            match(16, 1, 30, "MI", "GG"),
            match(17, 1, 31, "UPW", "RCB"),
            match(18, 2, 1, "MI", "DC"),
            match(19, 2, 2, "RCB", "GG"),
            match(20, 2, 3, "DC", "UPW"),
            match(21, 2, 5, "2nd", "3rd"),
            match(22, 2, 7, "1st", "ELW"));

    private static LocalDate date(int month, int day) {
        return LocalDate.of(SEASON, month, day);
    }

    private static Match match(int number, int month, int day, String one, String two) {
        var kickoff = date(month, day).atTime(19, 30).atZone(INDIA);
        String stage = switch (number) {
            case 21 -> "Eliminator";
            case 22 -> "Final";
            default -> "League";
        };
        String venue = number <= 11 ? "Vadodara" : "Mumbai";
        return new Match(number, stage, one, two, venue, kickoff.toOffsetDateTime(),
                MatchWeeks.start(WEEKS, kickoff.toInstant()), false);
    }

    // Older room edits may have copied the previous venue labels into the saved fixture.
    static String venueLabel(String saved, Match original) {
        return switch (saved) {
            case "Vadodara International Cricket Stadium" -> "Vadodara";
            case "Wankhede Stadium, Mumbai" -> "Mumbai";
            case "Venue TBC" -> original == null ? saved : original.venue();
            default -> saved;
        };
    }

    static boolean validTeam(String team, String stage, boolean first) {
        return TEAMS.contains(team)
                || ("Eliminator".equals(stage) && team.equals(first ? "2nd" : "3rd"))
                || ("Final".equals(stage) && team.equals(first ? "1st" : "ELW"));
    }
}
