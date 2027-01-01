package com.ipl.backend_ipl_auction.persistence.repository;

import com.ipl.backend_ipl_auction.persistence.entity.TradeOfferEntity;
import com.ipl.backend_ipl_auction.persistence.entity.TradeOfferEntity.Status;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface TradeOfferRepository extends JpaRepository<TradeOfferEntity, Long> {
    Optional<TradeOfferEntity> findByRoomCodeAndId(String roomCode, Long id);
    List<TradeOfferEntity> findByRoomCodeAndStatus(String roomCode, Status status);

    List<TradeOfferEntity> findByRoomCodeOrderByIdDesc(String roomCode);

    @Query("""
            select distinct t.roomCode from TradeOfferEntity t where t.status = :status
            and (t.deadline is null or t.deadline <= :now)
            """)
    List<String> dueRooms(Status status, Instant now);

    @Query("""
            select t from TradeOfferEntity t where t.roomCode = :room and t.status = :status
            and (t.deadline is null or t.deadline <= :now) order by t.deadline, t.id
            """)
    List<TradeOfferEntity> due(String room, Status status, Instant now);
}
