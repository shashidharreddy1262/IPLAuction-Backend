package com.ipl.backend_ipl_auction.persistence.repository;

import com.ipl.backend_ipl_auction.persistence.entity.TeamPlayerEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TeamPlayerRepository extends JpaRepository<TeamPlayerEntity, Long> {

    List<TeamPlayerEntity> findByTeamId(Long teamId);
}

