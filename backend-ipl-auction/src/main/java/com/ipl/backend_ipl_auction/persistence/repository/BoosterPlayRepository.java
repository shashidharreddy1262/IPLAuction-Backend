package com.ipl.backend_ipl_auction.persistence.repository;

import com.ipl.backend_ipl_auction.persistence.entity.BoosterPlayEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface BoosterPlayRepository extends JpaRepository<BoosterPlayEntity, Long> {
    List<BoosterPlayEntity> findByTeamId(Long teamId);

    List<BoosterPlayEntity> findByTeamIdIn(List<Long> teamIds);
}
