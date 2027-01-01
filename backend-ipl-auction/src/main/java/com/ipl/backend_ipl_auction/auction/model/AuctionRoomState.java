package com.ipl.backend_ipl_auction.auction.model;

import lombok.Data;

import java.util.*;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

@Data
public class AuctionRoomState {

    private final String roomId;
    private League league = League.IPL;

    private AuctionStatus auctionStatus = AuctionStatus.NOT_STARTED;
    /**
     * STOMP session id of the auctioneer for this room.
     * Only this session is allowed to perform auctioneer actions.
     * This can be updated if the same auctioneer reconnects (page refresh).
     */
    private String auctioneerSessionId;

    // Only a connected session owns the seat. Disconnecting keeps the team and its squad.
    private final Map<Long, String> teamSessions = new HashMap<>();

    private Integer participantCount;
    private int minPlayersPerTeam;
    private int maxPlayersPerTeam;
    private Player currentPlayer;
    private double currentBid;
    private Long highestBidderTeamId;

    private final Map<String, Player> playerOverrides = new HashMap<>();
    private final List<Player> availablePlayers = new ArrayList<>();
    private final List<Player> unsoldPlayers = new ArrayList<>();
    private final Map<Long, Team> teams = new LinkedHashMap<>();

    private final Lock lock = new ReentrantLock();
}

