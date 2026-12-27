package com.ipl.backend_ipl_auction.auction.dto;

import com.ipl.backend_ipl_auction.auction.model.League;
import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class RoomResultsDto {
    private String roomId;
    private League league;
    private String auctionStatus;
    private List<TeamResultDto> teams;
}

