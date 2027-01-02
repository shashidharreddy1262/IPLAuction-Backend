package com.ipl.backend_ipl_auction.fantasy;

import com.ipl.backend_ipl_auction.auction.model.League;
import com.ipl.backend_ipl_auction.persistence.entity.IplFixtureEntity;
import com.ipl.backend_ipl_auction.persistence.entity.RoomWeek;
import com.ipl.backend_ipl_auction.persistence.repository.IplFixtureRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

@RestController
@RequiredArgsConstructor
public class FixtureController {
    private final IplFixtureRepository fixtures;

    public record Match(int matchNumber, String stage, String teamOne, String teamTwo, String venue,
                        OffsetDateTime startsAt, LocalDate weekStart, boolean dummy) {
        static Match from(IplFixtureEntity entity) {
            var start = entity.getStartsAtIst().atZone(WeeklyPickService.INDIA);
            return new Match(entity.getMatchNumber(), entity.getStage(), entity.getTeamOne(), entity.getTeamTwo(),
                    entity.getVenue(), start.toOffsetDateTime(), WeeklyPickService.weekOf(start.toInstant()),
                    entity.isDummy());
        }
    }

    public record PickDeadlines(Integer captainMinutes, Integer boosterMinutes) {
        static final PickDeadlines DEFAULT = new PickDeadlines(60, 60);
    }

    public record SeasonSchedule(int season, String timeZone, List<Match> matches, List<RoomWeek> weeks,
                                 PickDeadlines deadlines) {
        public SeasonSchedule(int season, String timeZone, List<Match> matches, List<RoomWeek> weeks) {
            this(season, timeZone, matches, weeks, PickDeadlines.DEFAULT);
        }
    }

    static SeasonSchedule baseline(IplFixtureRepository fixtures, int season, League league) {
        if (league == League.WPL) {
            return new SeasonSchedule(season, WeeklyPickService.INDIA.getId(),
                    season == Wpl2027.SEASON ? Wpl2027.MATCHES : List.of(),
                    season == Wpl2027.SEASON ? Wpl2027.WEEKS : List.of());
        }
        var matches = fixtures.findBySeasonOrderByStartsAtIstAscMatchNumberAsc(season)
                .stream().map(Match::from).toList();
        return new SeasonSchedule(season, WeeklyPickService.INDIA.getId(), matches, List.of());
    }

    @GetMapping("/api/seasons/{season}/schedule")
    @CrossOrigin(origins = "*")
    public SeasonSchedule schedule(@PathVariable int season, @RequestParam(defaultValue = "IPL") League league) {
        return baseline(fixtures, season, league);
    }
}
