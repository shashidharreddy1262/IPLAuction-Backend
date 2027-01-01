package com.ipl.backend_ipl_auction.persistence.entity;

import jakarta.persistence.*;
import lombok.Data;

@Entity
@Table(name = "team_players")
@Data
public class TeamPlayerEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 50)
    private String playerId;

    @Column(nullable = false)
    private String playerName;

    private String playerRole;

    @Column(name = "player_country")
    private String playerCountry;

    @Column(name = "player_franchise")
    private String playerFranchise;

    private double price;

    // Null until the first swap. The original auction price stays with the player.
    private Long originalTeamId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "team_id")
    private TeamEntity team;
}

