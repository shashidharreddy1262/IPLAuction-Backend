package com.ipl.backend_ipl_auction.persistence.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "trade_window_notices",
        uniqueConstraints = @UniqueConstraint(name = "trade_notice_team_open", columnNames = {"team_id", "opens_at"}),
        indexes = @Index(name = "trade_notice_due", columnList = "next_attempt_at,closes_at"))
@Getter
@NoArgsConstructor
public class TradeWindowNotice {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "team_id", nullable = false)
    private Long teamId;
    @Column(name = "opens_at", nullable = false)
    private Instant opensAt;
    @Column(name = "closes_at", nullable = false)
    private Instant closesAt;
    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;
    @Column(name = "sent_at")
    private Instant sentAt;

    public TradeWindowNotice(Long teamId, Instant opensAt, Instant closesAt) {
        this.teamId = teamId;
        this.opensAt = opensAt;
        this.closesAt = closesAt;
        this.nextAttemptAt = opensAt;
    }
}
