package com.ipl.backend_ipl_auction.auction.dto;

import lombok.Builder;
import lombok.Data;

/**
 * Event payload for toast/notification when a player is sold or goes unsold.
 * Subscribe to /topic/room/{roomId}/player-sold or /topic/room/{roomId}/player-unsold.
 */
@Data
@Builder
public class PlayerOutcomeEvent {
    private String roomId;
    private String playerId;
    private String playerName;
    /** For sold: winning team name. For unsold: null. */
    private String teamName;
    /** For sold: final price in Cr. For unsold: null. */
    private Double soldPriceCr;
    /** "SOLD" or "UNSOLD" */
    private String outcome;
}
