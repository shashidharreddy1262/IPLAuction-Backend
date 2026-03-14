package com.ipl.backend_ipl_auction.auction.dto;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class PlayerSoldMessage {
    private String roomId;
    private Long playerId;
    private Long teamId;
    private double finalPrice;
}

