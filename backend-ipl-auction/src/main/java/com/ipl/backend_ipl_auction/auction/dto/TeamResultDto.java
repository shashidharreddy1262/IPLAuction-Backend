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
    private double amountSpentCr;
    private List<PlayerResultDto> players;
    private int playersBidFor;
    private int playersBought;
    private int playersMissed;
    private List<MissedPlayer> missedPlayers;

    public record MissedPlayer(String id, String name, double highestBidCr, Double winningBidCr, boolean runnerUp) {}
}

