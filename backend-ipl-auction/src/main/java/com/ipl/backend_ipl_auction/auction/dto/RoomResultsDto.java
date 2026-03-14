package com.ipl.backend_ipl_auction.auction.dto;

import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class RoomResultsDto {
    private String roomId;
    private List<TeamResultDto> teams;
}

