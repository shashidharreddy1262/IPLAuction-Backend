package com.ipl.backend_ipl_auction.auction.dto;

import com.ipl.backend_ipl_auction.auction.model.League;
import lombok.Data;

/**
 * Auction settings chosen before registration opens.
 */
@Data
public class CreateRoomRequest {
    private League league = League.IPL;
    private String auctioneerName;
    @lombok.ToString.Exclude
    private String auctioneerEmail;
    /** Number of participating teams, excluding the auctioneer. */
    private Integer participantCount;
    private Integer minPlayersPerTeam;

    /** Max players per team (default 25). */
    private Integer maxPlayersPerTeam;

    /** Budget in Cr per team (default 120). */
    private Double budgetCrPerTeam;
}
