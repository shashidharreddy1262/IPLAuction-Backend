package com.ipl.backend_ipl_auction.auction.dto;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class PlayerResultDto {
    private String id;
    private String name;
    private String role;
    private Long originalTeamId;
    private Double basePriceCr;
    private double soldPriceCr;
}

