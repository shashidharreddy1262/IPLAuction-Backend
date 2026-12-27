package com.ipl.backend_ipl_auction.fantasy;

import com.ipl.backend_ipl_auction.persistence.repository.IplFixtureRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.jdbc.Sql;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static java.util.stream.Collectors.counting;
import static java.util.stream.Collectors.groupingBy;
import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest(showSql = false, properties = {
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect", "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Sql("/db/ipl-2027-dummy-fixtures.sql")
class FixtureControllerTests {
    @Autowired IplFixtureRepository fixtures;

    @Test
    void allTeamsHaveFourteenLeagueFixturesAndPlayoffsAreClearlyDummy() {
        var controller = new FixtureController(fixtures);
        assertThat(controller.schedule(2026).matches()).isEmpty();
        var schedule = controller.schedule(2027);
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
        var matches = new FixtureController(fixtures).schedule(2027).matches();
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
