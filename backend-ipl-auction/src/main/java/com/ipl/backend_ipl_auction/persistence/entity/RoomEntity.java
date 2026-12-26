package com.ipl.backend_ipl_auction.persistence.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "rooms")
@Data
public class RoomEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.ToString.Exclude
    @Column(name = "auctioneer_code_hash", length = 64)
    private String auctioneerCodeHash;

    @Column(name = "auctioneer_name", length = 100)
    private String auctioneerName;

    @Column(nullable = false, unique = true)
    private String roomCode;

    private Instant createdAt = Instant.now();

    /** Max players per team for this room (default 25). */
    @Column(name = "max_players_per_team")
    private Integer maxPlayersPerTeam = 25;

    /** Budget in Cr per team for this room (default 120). */
    @Column(name = "budget_cr_per_team")
    private Double budgetCrPerTeam = 120.0;

    @OneToMany(mappedBy = "room", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<TeamEntity> teams = new ArrayList<>();
}

