package com.ipl.backend_ipl_auction.persistence.entity;

import jakarta.persistence.*;
import lombok.Getter;

import java.time.LocalDateTime;

@Entity
@Getter
@Table(name = "ipl_fixtures", uniqueConstraints = @UniqueConstraint(
        name = "fixture_season_match", columnNames = {"season", "match_number"}))
public class IplFixtureEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(nullable = false)
    private int season;
    @Column(name = "match_number", nullable = false)
    private int matchNumber;
    @Column(nullable = false, length = 24)
    private String stage;
    @Column(name = "team_one", nullable = false, length = 4)
    private String teamOne;
    @Column(name = "team_two", nullable = false, length = 4)
    private String teamTwo;
    @Column(name = "starts_at_ist", nullable = false)
    private LocalDateTime startsAtIst;
    @Column(nullable = false, length = 100)
    private String venue;
    @Column(name = "is_dummy", nullable = false)
    private boolean dummy;
}
