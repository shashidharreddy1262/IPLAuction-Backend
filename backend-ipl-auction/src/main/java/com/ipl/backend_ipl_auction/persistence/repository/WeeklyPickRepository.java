package com.ipl.backend_ipl_auction.persistence.repository;

import com.ipl.backend_ipl_auction.persistence.entity.WeeklyPickEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public interface WeeklyPickRepository extends JpaRepository<WeeklyPickEntity, Long> {
    List<WeeklyPickEntity> findByTeamIdOrderByIdDesc(Long teamId);

    List<WeeklyPickEntity> findByTeamIdInAndWeekStartAndEffectiveAtLessThanEqualOrderByIdDesc(
            List<Long> teamIds, LocalDate weekStart, Instant kickoff);
}
