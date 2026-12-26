package com.ipl.backend_ipl_auction.persistence.repository;

import com.ipl.backend_ipl_auction.persistence.entity.RoomEntity;
import com.ipl.backend_ipl_auction.persistence.entity.TeamEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface TeamRepository extends JpaRepository<TeamEntity, Long> {
    Optional<TeamEntity> findByRoomAndNameIgnoreCase(RoomEntity room, String name);

    List<TeamEntity> findByRoomId(Long roomId);
}

