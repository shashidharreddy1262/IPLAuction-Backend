package com.ipl.backend_ipl_auction.persistence.entity;

import com.ipl.backend_ipl_auction.fantasy.Booster;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.time.LocalDate;

@Entity
@Table(name = "booster_plays", uniqueConstraints = {
        @UniqueConstraint(name = "booster_team_card", columnNames = {"team_id", "card"}),
        @UniqueConstraint(name = "booster_team_week", columnNames = {"team_id", "week_start"})
})
@Getter
@NoArgsConstructor
public class BoosterPlayEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "team_id", nullable = false)
    private Long teamId;
    @Column(name = "week_start", nullable = false)
    private LocalDate weekStart;
    @Enumerated(EnumType.STRING)
    @Column(name = "card", nullable = false, length = 24)
    private Booster card;
    @Column(name = "effective_at", nullable = false)
    private Instant effectiveAt;
    @Column(name = "match_number")
    private Integer matchNumber;
    @Column(name = "match_starts_at")
    private Instant matchStartsAt;

    public BoosterPlayEntity(Long teamId, Booster card) {
        this.teamId = teamId;
        this.card = card;
    }

    public void lockMatch(int number, LocalDate week, Instant kickoff, Instant now) {
        if (matchNumber != null) throw new IllegalStateException("This card is already locked.");
        matchNumber = number;
        effectiveAt = now;
        reschedule(week, kickoff);
    }

    public void reschedule(LocalDate week, Instant kickoff) {
        weekStart = week;
        matchStartsAt = kickoff;
    }
}
