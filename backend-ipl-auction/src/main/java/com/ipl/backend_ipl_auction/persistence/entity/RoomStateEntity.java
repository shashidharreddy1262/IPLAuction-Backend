package com.ipl.backend_ipl_auction.persistence.entity;

import com.ipl.backend_ipl_auction.auction.model.Player;
import jakarta.persistence.*;
import lombok.Data;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.Map;

/**
 * Persisted snapshot of live auction state for a room.
 * Used to restore state after server restart or when auctioneer resumes.
 */
@Entity
@Table(name = "room_state")
@Data
public class RoomStateEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "room_id", nullable = false, unique = true)
    private RoomEntity room;

    @Column(name = "auction_status", length = 20)
    private String auctionStatus;

    @Column(name = "current_bid")
    private Double currentBid;

    @Column(name = "highest_bidder_team_id")
    private Long highestBidderTeamId;

    @Column(name = "current_player_id", length = 50)
    private String currentPlayerId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "player_overrides")
    private Map<String, Player> playerOverrides;

    /** JSON array of player ids still available in this room, e.g. ["p1","p2"] */
    @Column(name = "available_player_ids", columnDefinition = "TEXT")
    private String availablePlayerIdsJson;

    /** JSON array of player ids marked unsold in this room */
    @Column(name = "unsold_player_ids", columnDefinition = "TEXT")
    private String unsoldPlayerIdsJson;

    @Column(name = "reauction_player_ids", columnDefinition = "TEXT")
    private String reauctionPlayerIds;
}
