package com.ipl.backend_ipl_auction.auction.dto;

import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class TeamResultDto {
    private Long id;
    private String name;
    private double purseRemainingCr;
    private List<PlayerResultDto> players;
}

