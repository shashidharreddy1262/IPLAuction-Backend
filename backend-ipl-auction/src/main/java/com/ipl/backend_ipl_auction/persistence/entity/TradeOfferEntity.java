package com.ipl.backend_ipl_auction.persistence.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "trade_offers", indexes = @Index(name = "trade_room", columnList = "room_code,status"))
@Getter
@Setter
public class TradeOfferEntity {
    public enum Status { PENDING, ACCEPTED, DECLINED, WITHDRAWN, EXPIRED }

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "room_code", nullable = false)
    private String roomCode;
    @Column(nullable = false)
    private Long senderId;
    @Column(nullable = false)
    private Long recipientId;
    @Column(nullable = false, length = 50)
    private String offeredPlayerId;
    @Column(nullable = false, length = 50)
    private String requestedPlayerId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status = Status.PENDING;
    @Column(nullable = false)
    private Instant createdAt = Instant.now();
    private Instant decidedAt;
}
