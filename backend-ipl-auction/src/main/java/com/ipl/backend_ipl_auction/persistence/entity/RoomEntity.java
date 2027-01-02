package com.ipl.backend_ipl_auction.persistence.entity;

import com.ipl.backend_ipl_auction.auction.model.League;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Entity
@Table(name = "rooms")
@Data
public class RoomEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "auctioneer_name", length = 100)
    private String auctioneerName;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.ToString.Exclude
    @Column(name = "auctioneer_email", length = 254)
    private String auctioneerEmail;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.ToString.Exclude
    @Column(name = "auctioneer_google_subject")
    private String auctioneerGoogleSubject;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.ToString.Exclude
    @Column(name = "auctioneer_google_email", length = 254)
    private String auctioneerGoogleEmail;

    @Column(nullable = false, unique = true)
    private String roomCode;

    @Enumerated(EnumType.STRING)
    @Column(length = 8)
    private League league = League.IPL;

    // Rooms created before league selection use the original players table.
    public League getLeague() {
        return league == null ? League.IPL : league;
    }

    private Instant createdAt = Instant.now();

    // Null preserves the flexible registration limit for legacy rooms.
    @Column(name = "participant_count")
    private Integer participantCount;
    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.ToString.Exclude
    @lombok.EqualsAndHashCode.Exclude
    @ElementCollection
    @CollectionTable(name = "room_fantasy_rules", joinColumns = @JoinColumn(name = "room_id"))
    @MapKeyColumn(name = "rule_key", length = 48)
    @Column(name = "rule_value", nullable = false)
    private Map<String, Integer> fantasyRules = new HashMap<>();

    private Integer minPlayersPerTeam;
    private Instant midseasonOpenedAt;
    // Null distinguishes older rooms that use the fixture calendar.
    private Boolean tradeSetupPending;
    // Existing published dates remain readable until this room next adds a window.
    private Instant tradeOpensAt;
    private Instant tradeClosesAt;
    private Instant secondTradeOpensAt;
    private Instant secondTradeClosesAt;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.ToString.Exclude
    @lombok.EqualsAndHashCode.Exclude
    @ElementCollection
    @CollectionTable(name = "room_trade_windows", joinColumns = @JoinColumn(name = "room_id"))
    @OrderColumn(name = "window_index")
    private List<RoomTradeWindow> tradeWindows = new ArrayList<>();

    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.ToString.Exclude
    @lombok.EqualsAndHashCode.Exclude
    @ElementCollection
    @CollectionTable(name = "room_fixtures", joinColumns = @JoinColumn(name = "room_id"))
    @MapKeyColumn(name = "match_number")
    private Map<Integer, RoomFixture> fixtures = new HashMap<>();

    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.ToString.Exclude
    @lombok.EqualsAndHashCode.Exclude
    @ElementCollection
    @CollectionTable(name = "room_weeks", joinColumns = @JoinColumn(name = "room_id"))
    @OrderColumn(name = "week_index")
    private List<RoomWeek> weeks = new ArrayList<>();

    @Column(name = "captain_lock_minutes")
    private Integer captainLockMinutes;

    @Column(name = "booster_lock_minutes")
    private Integer boosterLockMinutes;

    /** Max players per team for this room (default 25). */
    @Column(name = "max_players_per_team")
    private Integer maxPlayersPerTeam = 25;

    /** Budget in Cr per team for this room (default 120). */
    @Column(name = "budget_cr_per_team")
    private Double budgetCrPerTeam = 120.0;

    @OneToMany(mappedBy = "room", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<TeamEntity> teams = new ArrayList<>();
}

