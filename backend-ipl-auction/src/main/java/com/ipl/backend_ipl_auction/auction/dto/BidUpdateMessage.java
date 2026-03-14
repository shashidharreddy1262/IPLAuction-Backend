package com.ipl.backend_ipl_auction.auction.dto;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class BidUpdateMessage {
    private String roomId;
    private String playerId;
    private double currentBid;
    /** Leading team id (primary). */
    private Long highestBidderTeamId;
    /** Alias for highestBidderTeamId so clients can use either teamId or highestBidderTeamId. */
    private Long teamId;
    private String highestBidderTeamName;
}

