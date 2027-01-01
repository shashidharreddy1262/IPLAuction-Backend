package com.ipl.backend_ipl_auction.auction.dto;

import lombok.Data;

@Data
public class PlaceBidMessage {
    private String roomId;
    private Long teamId;
    private String playerId;
    private double bidAmount;
}

