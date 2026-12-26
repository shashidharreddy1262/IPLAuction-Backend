package com.ipl.backend_ipl_auction.persistence.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.time.LocalDate;

@Entity
@Table(name = "weekly_picks", indexes = @Index(name = "pick_team_week", columnList = "team_id,week_start,effective_at"))
@Getter
@Setter
public class WeeklyPickEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "team_id", nullable = false)
    private Long teamId;
    @Column(name = "week_start", nullable = false)
    private LocalDate weekStart;
    @Column(nullable = false, length = 50)
    private String captainId;
    @Column(nullable = false, length = 50)
    private String viceCaptainId;
    @Column(name = "effective_at", nullable = false)
    private Instant effectiveAt;

    public double multiplier(String playerId) {
        if (captainId.equals(playerId)) return 2;
        if (viceCaptainId.equals(playerId)) return 1.5;
        return 1;
    }
}
