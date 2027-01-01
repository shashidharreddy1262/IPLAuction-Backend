package com.ipl.backend_ipl_auction.auction.dto;

import com.ipl.backend_ipl_auction.auction.model.AuctionStatus;
import com.ipl.backend_ipl_auction.auction.model.League;
import com.ipl.backend_ipl_auction.auction.model.Player;
import com.ipl.backend_ipl_auction.auction.model.Team;
import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class AuctionStateDto {
    private String roomId;
    private League league;
    private AuctionStatus auctionStatus;
    private Integer participantCount;
    private int minPlayersPerTeam;
    private int maxPlayersPerTeam;
    private Player currentPlayer;
    private double currentBid;
    private Long highestBidderTeamId;
    private List<Player> availablePlayers;
    private List<Player> unsoldPlayers;
    // Send teams as a list so frontend can map over them easily
    private List<Team> teams;
}

