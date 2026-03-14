package com.ipl.backend_ipl_auction.auction.model;

import lombok.Data;

import java.util.*;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

@Data
public class AuctionRoomState {

    private final String roomId;

    private AuctionStatus auctionStatus = AuctionStatus.NOT_STARTED;
    /**
     * STOMP session id of the auctioneer for this room.
     * Only this session is allowed to perform auctioneer actions.
     * This can be updated if the same auctioneer reconnects (page refresh).
     */
    private String auctioneerSessionId;

    /**
     * Display name of the auctioneer as provided on JOIN.
     * Used to safely re-bind a refreshed WebSocket session to the same auctioneer.
     */
    private String auctioneerName;

    private Player currentPlayer;
    private double currentBid;
    private Long highestBidderTeamId;

    private final List<Player> availablePlayers = new ArrayList<>();
    private final List<Player> unsoldPlayers = new ArrayList<>();
    private final Map<Long, Team> teams = new LinkedHashMap<>();

    private final Map<String, Role> participants = new HashMap<>();

    private final Lock lock = new ReentrantLock();
}

