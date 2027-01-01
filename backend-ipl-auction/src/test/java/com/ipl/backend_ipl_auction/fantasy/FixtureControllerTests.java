package com.ipl.backend_ipl_auction.fantasy;

import com.ipl.backend_ipl_auction.auction.model.League;
import com.ipl.backend_ipl_auction.persistence.entity.RoomEntity;
import com.ipl.backend_ipl_auction.persistence.entity.RoomWeek;
import com.ipl.backend_ipl_auction.persistence.repository.BoosterPlayRepository;
import com.ipl.backend_ipl_auction.persistence.repository.IplFixtureRepository;
import com.ipl.backend_ipl_auction.persistence.repository.RoomRepository;
import com.ipl.backend_ipl_auction.persistence.repository.WeeklyPickRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.jdbc.Sql;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static java.util.stream.Collectors.counting;
import static java.util.stream.Collectors.groupingBy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest(showSql = false, properties = {
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect", "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Sql("/db/ipl-2027-dummy-fixtures.sql")
class FixtureControllerTests {
    @Autowired IplFixtureRepository fixtures;
    @Autowired RoomRepository rooms;
    @Autowired WeeklyPickRepository picks;
    @Autowired BoosterPlayRepository boosters;
    @Autowired EntityManager entities;

    @Test
    void wplUsesFiveIndianMatchWeeksWithNoFixtureOnThePlayoffRestDay() {
        var controller = new FixtureController(fixtures);
        assertThat(controller.schedule(2026, League.WPL).matches()).isEmpty();
        var schedule = controller.schedule(2027, League.WPL);
        var matches = schedule.matches();
        assertThat(matches).extracting(FixtureController.Match::matchNumber)
                .containsExactlyElementsOf(IntStream.rangeClosed(1, 22).boxed().toList());
        assertThat(matches).allSatisfy(match -> {
            assertThat(match.startsAt().getOffset()).isEqualTo(ZoneOffset.ofHoursMinutes(5, 30));
            assertThat(match.startsAt().toLocalTime()).isEqualTo(LocalTime.of(19, 30));
            assertThat(match.startsAt().toLocalDate()).isNotEqualTo(LocalDate.of(2027, 2, 6));
            assertThat(match.dummy()).isFalse();
        });
        assertThat(matches.subList(0, 11)).extracting(FixtureController.Match::venue)
                .containsOnly("Vadodara");
        assertThat(matches.subList(11, 22)).extracting(FixtureController.Match::venue)
                .containsOnly("Mumbai");
        assertThat(schedule.weeks()).extracting(w -> w.start() + "/" + w.end()).containsExactly(
                "2027-01-14/2027-01-15", "2027-01-16/2027-01-22", "2027-01-23/2027-01-29",
                "2027-01-30/2027-02-03", "2027-02-05/2027-02-07");
        assertThat(schedule.weeks().stream().map(w -> matches.stream()
                .filter(m -> m.weekStart().equals(w.start())).count())).containsExactly(2L, 7L, 6L, 5L, 2L);
        assertThat(schedule.weeks().getLast().playoffs()).isTrue();
        var pairs = matches.subList(0, 20).stream().collect(groupingBy(
                m -> Stream.of(m.teamOne(), m.teamTwo()).sorted().toList(), counting()));
        assertThat(pairs).hasSize(10);
        assertThat(pairs.values()).containsOnly(2L);
        assertThat(matches.subList(20, 22)).extracting(FixtureController.Match::stage)
                .containsExactly("Eliminator", "Final");
    }

    @Test
    void wplAuctioneerCanEditPlayoffsAddFixturesAndChangeWeeksOnlyForTheirRoom() {
        var calendar = new RoomSchedule(rooms, fixtures, boosters, picks, 2027,
                Clock.fixed(Instant.parse("2027-01-14T14:00:00Z"), ZoneOffset.UTC));
        for (String code : new String[]{"wpl1", "wpl2"}) {
            var room = new RoomEntity();
            room.setLeague(League.WPL);
            room.setRoomCode(code);
            room.setAuctioneerGoogleSubject(code);
            rooms.save(room);
        }
        assertThat(calendar.firstWeek("wpl1")).isEqualTo("2027-01-14");
        var kickoff = LocalDateTime.parse("2027-02-07T19:30");
        var edit = new RoomSchedule.Edit(22, "Final", "GG", "UPW", kickoff, "Delhi");
        assertThatThrownBy(() -> calendar.save("wpl1", "wpl2", edit)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> calendar.save("wpl1", "wpl1",
                new RoomSchedule.Edit(22, "Final", "GG", "CSK", kickoff, "Mumbai"))).hasMessageContaining("WPL");
        assertThatThrownBy(() -> calendar.save("wpl1", "wpl1", new RoomSchedule.Edit(
                1, "League", "RCB", "MI", LocalDateTime.parse("2027-01-15T15:30"), "Mumbai")))
                .hasMessageContaining("after kickoff");
        calendar.save("wpl1", "wpl1", edit);
        calendar.save("wpl1", "wpl1", new RoomSchedule.Edit(21, "Eliminator", "RCB", "DC",
                LocalDateTime.parse("2027-02-05T19:30"), "Venue TBC"));
        calendar.save("wpl1", "wpl1", new RoomSchedule.Edit(null, "League", "DC", "MI",
                LocalDateTime.parse("2027-01-25T19:30"), "Delhi"));
        var weeks = new ArrayList<>(calendar.weeks("wpl1"));
        weeks.set(1, new RoomWeek(LocalDate.of(2027, 1, 16), LocalDate.of(2027, 1, 23), false));
        weeks.set(2, new RoomWeek(LocalDate.of(2027, 1, 24), LocalDate.of(2027, 1, 29), false));
        assertThatThrownBy(() -> calendar.saveWeeks("wpl1", "wpl2", weeks)).isInstanceOf(SecurityException.class);
        calendar.saveWeeks("wpl1", "wpl1", weeks);
        entities.flush();
        entities.clear();
        var updated = calendar.read("wpl1");
        assertThat(updated.matches()).hasSize(23);
        assertThat(updated.matches().getLast().teamOne()).isEqualTo("GG");
        assertThat(updated.matches().getLast().venue()).isEqualTo("Delhi");
        assertThat(updated.matches()).filteredOn(m -> m.matchNumber() == 21)
                .extracting(FixtureController.Match::venue).containsExactly("Mumbai");
        assertThat(updated.matches().get(9).weekStart()).isEqualTo("2027-01-16");
        assertThat(calendar.weeks("wpl1")).isEqualTo(weeks);
        var other = calendar.read("wpl2");
        assertThat(other.matches()).hasSize(22);
        assertThat(other.matches().getLast().teamOne()).isEqualTo("1st");
        assertThat(other.matches().get(9).weekStart()).isEqualTo("2027-01-23");
    }

    @Test
    void allTeamsHaveFourteenLeagueFixturesAndPlayoffsAreClearlyDummy() {
        var controller = new FixtureController(fixtures);
        assertThat(controller.schedule(2026, League.IPL).matches()).isEmpty();
        var schedule = controller.schedule(2027, League.IPL);
        assertThat(schedule.timeZone()).isEqualTo("Asia/Kolkata");
        var matches = schedule.matches();
        assertThat(matches).extracting(FixtureController.Match::matchNumber)
                .containsExactlyElementsOf(IntStream.rangeClosed(1, 74).boxed().toList());
        assertThat(matches).allSatisfy(match -> {
            assertThat(match.dummy()).isTrue();
            assertThat(match.startsAt().getYear()).isEqualTo(2027);
            assertThat(match.startsAt().getOffset()).isEqualTo(ZoneOffset.ofHoursMinutes(5, 30));
            assertThat(match.teamOne()).isNotEqualTo(match.teamTwo());
        });
        assertThat(matches.subList(0, 70)).extracting(FixtureController.Match::stage).containsOnly("League");
        var appearances = matches.subList(0, 70).stream().flatMap(m -> Stream.of(m.teamOne(), m.teamTwo()))
                .collect(groupingBy(team -> team, counting()));
        assertThat(appearances.keySet()).containsExactlyInAnyOrder("RCB", "SRH", "CSK", "MI", "RR", "DC", "GT", "PBKS", "LSG", "KKR");
        assertThat(appearances.values()).containsOnly(14L);
        assertThat(matches.subList(70, 74)).extracting(FixtureController.Match::stage)
                .containsExactly("Qualifier 1", "Eliminator", "Qualifier 2", "Final");
        assertThat(matches.getLast().startsAt().toLocalDate()).isEqualTo("2027-05-31");
    }

    @Test
    void doubleHeadersAndWeeklyPicksUseThe2027IndianCalendar() {
        var matches = new FixtureController(fixtures).schedule(2027, League.IPL).matches();
        assertThat(matches.getFirst().startsAt().toLocalDate()).isEqualTo("2027-03-28");
        assertThat(matches.getFirst().weekStart()).isEqualTo("2027-03-22");
        assertThat(matches.get(1).weekStart()).isEqualTo("2027-03-29");
        assertThat(matches.get(36).venue()).isEqualTo("Chennai");
        assertThat(matches.get(65).venue()).isEqualTo("Ahmedabad");
        var byDate = matches.stream().collect(groupingBy(m -> m.startsAt().toLocalDate()));
        assertThat(byDate).hasSize(62);
        assertThat(byDate.values().stream().filter(day -> day.size() == 2)).hasSize(12);
        assertThat(byDate.get(LocalDate.of(2027, 4, 4))).extracting(m -> m.startsAt().toLocalTime())
                .containsExactly(LocalTime.of(15, 30), LocalTime.of(19, 30));
    }
}
