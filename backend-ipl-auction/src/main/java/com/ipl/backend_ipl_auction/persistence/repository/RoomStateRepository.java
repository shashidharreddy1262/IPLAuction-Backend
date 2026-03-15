package com.ipl.backend_ipl_auction.persistence.repository;

import com.ipl.backend_ipl_auction.persistence.entity.RoomStateEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface RoomStateRepository extends JpaRepository<RoomStateEntity, Long> {

    Optional<RoomStateEntity> findByRoom_Id(Long roomId);
}
