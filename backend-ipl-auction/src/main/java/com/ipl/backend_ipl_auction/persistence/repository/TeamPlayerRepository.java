package com.ipl.backend_ipl_auction.persistence.repository;

import com.ipl.backend_ipl_auction.persistence.entity.TeamPlayerEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface TeamPlayerRepository extends JpaRepository<TeamPlayerEntity, Long> {

    Optional<TeamPlayerEntity> findByTeamIdAndPlayerId(Long teamId, String playerId);

    List<TeamPlayerEntity> findByTeamId(Long teamId);
}

