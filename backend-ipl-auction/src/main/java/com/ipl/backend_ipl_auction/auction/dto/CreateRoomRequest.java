package com.ipl.backend_ipl_auction.auction.dto;

import lombok.Data;

/**
 * Optional body for POST /api/rooms.
 * If not provided, defaults (maxPlayersPerTeam=25, budgetCrPerTeam=120) are used.
 */
@Data
public class CreateRoomRequest {
    private String auctioneerName;

    /** Max players per team (default 25). */
    private Integer maxPlayersPerTeam;

    /** Budget in Cr per team (default 120). */
    private Double budgetCrPerTeam;
}
