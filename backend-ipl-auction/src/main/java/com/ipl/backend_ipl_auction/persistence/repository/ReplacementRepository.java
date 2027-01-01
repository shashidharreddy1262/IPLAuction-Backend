package com.ipl.backend_ipl_auction.persistence.repository;

import com.ipl.backend_ipl_auction.persistence.entity.ReplacementEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ReplacementRepository extends JpaRepository<ReplacementEntity, Long> {
    List<ReplacementEntity> findByRoomCodeOrderByIdAsc(String roomCode);
}
