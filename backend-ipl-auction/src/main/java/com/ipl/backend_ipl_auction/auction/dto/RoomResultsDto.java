package com.ipl.backend_ipl_auction.auction.dto;

import com.ipl.backend_ipl_auction.auction.model.League;
import com.ipl.backend_ipl_auction.persistence.entity.RoomWeek;
import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class RoomResultsDto {
    private String roomId;
    private League league;
    private String auctionStatus;
    private List<RoomWeek> weeks;
    private List<TeamResultDto> teams;
}

