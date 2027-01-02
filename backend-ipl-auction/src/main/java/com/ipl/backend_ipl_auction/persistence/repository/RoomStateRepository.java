package com.ipl.backend_ipl_auction.persistence.repository;

import com.ipl.backend_ipl_auction.persistence.entity.RoomStateEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

public interface RoomStateRepository extends JpaRepository<RoomStateEntity, Long> {

    Optional<RoomStateEntity> findByRoom_Id(Long roomId);

    @Modifying
    @Query("""
            update RoomStateEntity s set s.currentPlayerId = :player, s.currentBid = :price,
                s.highestBidderTeamId = :leader
            where s.room.id = (select r.id from RoomEntity r where r.roomCode = :code)
            """)
    int updateLot(String code, String player, double price, Long leader);

    @Modifying
    @Query("""
            update RoomStateEntity s set s.currentPlayerId = :player, s.currentBid = :price,
                s.highestBidderTeamId = null, s.availablePlayerIdsJson = :available,
                s.reauctionPlayerIds = :reauction
            where s.room.id = (select r.id from RoomEntity r where r.roomCode = :code)
            """)
    int openLot(String code, String player, double price, String available, String reauction);
}
