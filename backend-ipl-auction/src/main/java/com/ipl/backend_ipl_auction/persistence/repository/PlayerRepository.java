package com.ipl.backend_ipl_auction.persistence.repository;

import com.ipl.backend_ipl_auction.auction.model.PlayerStatus;
import com.ipl.backend_ipl_auction.persistence.entity.PlayerEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PlayerRepository extends JpaRepository<PlayerEntity, String> {

    List<PlayerEntity> findByStatus(PlayerStatus status);
}

