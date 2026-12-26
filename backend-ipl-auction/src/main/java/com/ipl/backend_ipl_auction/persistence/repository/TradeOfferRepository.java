package com.ipl.backend_ipl_auction.persistence.repository;

import com.ipl.backend_ipl_auction.persistence.entity.TradeOfferEntity;
import com.ipl.backend_ipl_auction.persistence.entity.TradeOfferEntity.Status;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface TradeOfferRepository extends JpaRepository<TradeOfferEntity, Long> {
    Optional<TradeOfferEntity> findByRoomCodeAndId(String roomCode, Long id);
    List<TradeOfferEntity> findByRoomCodeAndStatus(String roomCode, Status status);

    @Query("""
            select t from TradeOfferEntity t where t.roomCode = :room
            and (t.senderId = :team or t.recipientId = :team) order by t.id desc
            """)
    List<TradeOfferEntity> forTeam(String room, Long team);
}
