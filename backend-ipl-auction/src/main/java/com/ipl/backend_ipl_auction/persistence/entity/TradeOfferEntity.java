package com.ipl.backend_ipl_auction.persistence.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@Entity
@Table(name = "trade_offers", indexes = {
        @Index(name = "trade_room", columnList = "room_code,status"),
        @Index(name = "trade_deadline", columnList = "status,deadline")
})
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
    // Keep the first IDs for existing one-for-one rows and their non-null columns.
    @JdbcTypeCode(SqlTypes.JSON)
    private List<String> offeredPlayerIds;
    @JdbcTypeCode(SqlTypes.JSON)
    private List<String> requestedPlayerIds;
    // A null ballot means the two owners have not yet agreed.
    @JdbcTypeCode(SqlTypes.JSON)
    private Map<String, Boolean> votes;
    private Integer automaticApprovals;
    private Instant deadline;

    public List<String> offered() {
        return offeredPlayerIds == null ? List.of(offeredPlayerId) : offeredPlayerIds;
    }

    public List<String> requested() {
        return requestedPlayerIds == null ? List.of(requestedPlayerId) : requestedPlayerIds;
    }

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status = Status.PENDING;
    @Column(nullable = false)
    private Instant createdAt = Instant.now();
    private Instant decidedAt;
}
