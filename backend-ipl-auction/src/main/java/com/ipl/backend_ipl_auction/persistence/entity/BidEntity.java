package com.ipl.backend_ipl_auction.persistence.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "auction_bids", indexes = @Index(name = "bid_room", columnList = "room_code,id"))
@Getter
@NoArgsConstructor
public class BidEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "room_code", nullable = false)
    private String roomCode;
    @Column(nullable = false)
    private Long teamId;
    @Column(nullable = false, length = 50)
    private String playerId;
    @Column(nullable = false)
    private String playerName;
    @Column(nullable = false)
    private double amountCr;

    public BidEntity(String roomCode, Long teamId, String playerId, String playerName, double amountCr) {
        this.roomCode = roomCode;
        this.teamId = teamId;
        this.playerId = playerId;
        this.playerName = playerName;
        this.amountCr = amountCr;
    }
}
