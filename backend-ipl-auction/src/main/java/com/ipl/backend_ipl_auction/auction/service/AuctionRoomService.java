package com.ipl.backend_ipl_auction.auction.service;

import com.ipl.backend_ipl_auction.auction.dto.AuctionStateDto;
import com.ipl.backend_ipl_auction.auction.model.*;
import com.ipl.backend_ipl_auction.persistence.entity.PlayerEntity;
import com.ipl.backend_ipl_auction.persistence.entity.RoomEntity;
import com.ipl.backend_ipl_auction.persistence.entity.TeamEntity;
import com.ipl.backend_ipl_auction.persistence.entity.TeamPlayerEntity;
import com.ipl.backend_ipl_auction.persistence.repository.PlayerRepository;
import com.ipl.backend_ipl_auction.persistence.repository.RoomRepository;
import com.ipl.backend_ipl_auction.persistence.repository.TeamPlayerRepository;
import com.ipl.backend_ipl_auction.persistence.repository.TeamRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class AuctionRoomService {

    private static final Logger log = LoggerFactory.getLogger(AuctionRoomService.class);
    private static final double DEFAULT_TEAM_PURSE = 120.0;
    private static final int MAX_PARTICIPANTS_PER_ROOM = 10;

    /** Single in-memory state per room. REST and WebSocket both read this; same state for auctioneer and all participants. */
    private final Map<String, AuctionRoomState> rooms = new ConcurrentHashMap<>();
    private final PlayerRepository playerRepository;
    private final RoomRepository roomRepository;
    private final TeamRepository teamRepository;
    private final TeamPlayerRepository teamPlayerRepository;

    public AuctionRoomService(
            PlayerRepository playerRepository,
            RoomRepository roomRepository,
            TeamRepository teamRepository,
            TeamPlayerRepository teamPlayerRepository
    ) {
        this.playerRepository = playerRepository;
        this.roomRepository = roomRepository;
        this.teamRepository = teamRepository;
        this.teamPlayerRepository = teamPlayerRepository;
    }

    public String createRoom() {
        String roomId = UUID.randomUUID().toString().substring(0, 8);
        RoomEntity roomEntity = new RoomEntity();
        roomEntity.setRoomCode(roomId);
        roomRepository.save(roomEntity);

        AuctionRoomState state = new AuctionRoomState(roomId);
        List<PlayerEntity> availablePlayers;
        try {
            availablePlayers = playerRepository.findByStatus(PlayerStatus.AVAILABLE);
        } catch (Exception e) {
            log.warn("Could not load available players (table may be empty or missing). Room will start with no players.", e);
            availablePlayers = Collections.emptyList();
        }
        availablePlayers.stream()
                .map(this::toModel)
                .forEach(state.getAvailablePlayers()::add);
        rooms.put(roomId, state);
        return roomId;
    }

    public Optional<AuctionRoomState> getRoom(String roomId) {
        return Optional.ofNullable(rooms.get(roomId));
    }

    public AuctionRoomState requireRoom(String roomId) {
        return getRoom(roomId).orElseThrow(() -> new IllegalArgumentException("Room not found: " + roomId));
    }

    public AuctionStateDto toDto(AuctionRoomState state) {
        return AuctionStateDto.builder()
                .roomId(state.getRoomId())
                .auctionStatus(state.getAuctionStatus())
                .currentPlayer(state.getCurrentPlayer())
                .currentBid(state.getCurrentBid())
                .highestBidderTeamId(state.getHighestBidderTeamId())
                .availablePlayers(state.getAvailablePlayers())
                .unsoldPlayers(state.getUnsoldPlayers())
                .teams(state.getTeams().values().stream().toList())
                .build();
    }

    public void startAuction(String roomId, String sessionId) {
        AuctionRoomState state = requireRoom(roomId);
        ensureAuctioneer(state, sessionId);
        state.getLock().lock();
        try {
            state.setAuctionStatus(AuctionStatus.RUNNING);
        } finally {
            state.getLock().unlock();
        }
    }

    public Team registerTeam(String roomId, String sessionId, String teamName, Role role) {
        AuctionRoomState state = requireRoom(roomId);

        state.getLock().lock();
        try {
            // record participant role by session
            state.getParticipants().put(sessionId, role);

            // If this participant is auctioneer, allow only one per room
            if (role == Role.AUCTIONEER) {
                String existingAuctioneerName = state.getAuctioneerName();
                String existingSession = state.getAuctioneerSessionId();

                if (existingAuctioneerName == null && existingSession == null) {
                    // First time an auctioneer joins this room
                    state.setAuctioneerName(teamName);
                    state.setAuctioneerSessionId(sessionId);
                } else if (existingAuctioneerName != null && existingAuctioneerName.equals(teamName)) {
                    // Same auctioneer reconnecting (e.g. after refresh) -> re-bind session id
                    state.setAuctioneerSessionId(sessionId);
                } else if (!sessionId.equals(existingSession)) {
                    // Different name trying to become auctioneer for this room
                    throw new IllegalStateException("Auctioneer already registered for this room");
                }
                // Auctioneer does not become a bidding team by default
                return null;
            }

            // Participants are teams that can bid
            if (role == Role.PARTICIPANT && state.getTeams().size() >= MAX_PARTICIPANTS_PER_ROOM) {
                throw new IllegalStateException("Room is full. Maximum " + MAX_PARTICIPANTS_PER_ROOM + " participants allowed.");
            }

            RoomEntity roomEntity = roomRepository.findByRoomCode(roomId)
                    .orElseThrow(() -> new IllegalArgumentException("Room entity not found for code " + roomId));

            TeamEntity teamEntity = teamRepository.findByRoomAndName(roomEntity, teamName)
                    .orElseGet(() -> {
                        TeamEntity t = new TeamEntity();
                        t.setName(teamName);
                        t.setPurseRemaining(DEFAULT_TEAM_PURSE);
                        t.setRoom(roomEntity);
                        return teamRepository.save(t);
                    });

            Team team = state.getTeams().get(teamEntity.getId());
            if (team == null) {
                team = new Team();
                team.setId(teamEntity.getId());
                team.setName(teamEntity.getName());
                team.setBudgetCr(DEFAULT_TEAM_PURSE);
                team.setPurseRemaining(teamEntity.getPurseRemaining());
                state.getTeams().put(team.getId(), team);
            }
            return team;
        } finally {
            state.getLock().unlock();
        }
    }

    public void endAuction(String roomId, String sessionId) {
        AuctionRoomState state = requireRoom(roomId);
        ensureAuctioneer(state, sessionId);
        state.getLock().lock();
        try {
            state.setAuctionStatus(AuctionStatus.ENDED);
        } finally {
            state.getLock().unlock();
        }
    }

    public void selectNextPlayer(String roomId, String sessionId, String playerId) {
        String id = playerId != null ? String.valueOf(playerId).trim() : null;
        if (id == null || id.isEmpty()) {
            throw new IllegalArgumentException("playerId is required");
        }
        AuctionRoomState state = requireRoom(roomId);
        ensureAuctioneer(state, sessionId);
        state.getLock().lock();
        try {
            Player player = state.getAvailablePlayers().stream()
                    .filter(p -> id.equals(p.getId()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Player not available: " + id));
            player.setStatus(PlayerStatus.IN_AUCTION);
            state.setCurrentPlayer(player);
            state.setCurrentBid(player.getBasePriceCr());
            state.setHighestBidderTeamId(null);
            state.getAvailablePlayers().removeIf(p -> id.equals(p.getId()));
        } finally {
            state.getLock().unlock();
        }
    }

    public BidResult placeBid(String roomId, Long teamId, double bidAmount) {
        AuctionRoomState state = requireRoom(roomId);
        state.getLock().lock();
        try {
            if (state.getAuctionStatus() != AuctionStatus.RUNNING) {
                return BidResult.rejected("Auction not in progress");
            }
            if (state.getCurrentPlayer() == null || state.getCurrentPlayer().getStatus() != PlayerStatus.IN_AUCTION) {
                return BidResult.rejected("No player in auction");
            }
            if (!state.getTeams().containsKey(teamId)) {
                return BidResult.rejected("Unknown team");
            }
            // First bid (no bidder yet) must be exactly base price; subsequent bids must be higher than current
            if (state.getHighestBidderTeamId() == null) {
                if (bidAmount != state.getCurrentBid()) {
                    return BidResult.rejected("First bid must be exactly base price");
                }
            } else {
                if (bidAmount <= state.getCurrentBid()) {
                    return BidResult.rejected("Bid must be higher than current bid");
                }
            }
            Team team = state.getTeams().get(teamId);
            if (bidAmount > team.getPurseRemaining()) {
                return BidResult.rejected("Insufficient purse");
            }

            state.setCurrentBid(bidAmount);
            state.setHighestBidderTeamId(teamId);

            return BidResult.accepted(state.getCurrentPlayer(), state.getCurrentBid(), team);
        } finally {
            state.getLock().unlock();
        }
    }

    /** Result of marking a player sold, for broadcasting a toast event. */
    public record SoldResult(String playerId, String playerName, String teamName, double soldPriceCr) {}

    public SoldResult markPlayerSold(String roomId, String sessionId) {
        AuctionRoomState state = requireRoom(roomId);
        ensureAuctioneer(state, sessionId);
        state.getLock().lock();
        try {
            Player player = state.getCurrentPlayer();
            if (player == null) {
                throw new IllegalStateException("No current player");
            }
            Long teamId = state.getHighestBidderTeamId();
            if (teamId == null) {
                throw new IllegalStateException("No highest bidder");
            }
            Team team = state.getTeams().get(teamId);
            if (team == null) {
                throw new IllegalStateException("Team not found");
            }

            double price = state.getCurrentBid();
            if (price > team.getPurseRemaining()) {
                throw new IllegalStateException("Team cannot afford player");
            }

            team.setPurseRemaining(team.getPurseRemaining() - price);
            player.setSoldPriceCr(price);
            team.getPlayers().add(player);
            player.setStatus(PlayerStatus.SOLD);
            state.getAvailablePlayers().removeIf(p -> p.getId().equals(player.getId()));

            // persist purchase in DB
            TeamEntity teamEntity = teamRepository.findById(teamId)
                    .orElseThrow(() -> new IllegalStateException("Team entity not found for id " + teamId));
            teamEntity.setPurseRemaining(team.getPurseRemaining());

            TeamPlayerEntity teamPlayerEntity = new TeamPlayerEntity();
            teamPlayerEntity.setPlayerId(player.getId());
            teamPlayerEntity.setPlayerName(player.getName());
            teamPlayerEntity.setPlayerRole(player.getRole());
            teamPlayerEntity.setPrice(price);
            teamPlayerEntity.setTeam(teamEntity);

            teamPlayerRepository.save(teamPlayerEntity);
            teamRepository.save(teamEntity);

            state.setCurrentPlayer(null);
            state.setCurrentBid(0);
            state.setHighestBidderTeamId(null);

            return new SoldResult(player.getId(), player.getName(), team.getName(), price);
        } finally {
            state.getLock().unlock();
        }
    }

    /** Result of marking a player unsold, for broadcasting a toast event. */
    public record UnsoldResult(String playerId, String playerName) {}

    public UnsoldResult markPlayerUnsold(String roomId, String sessionId) {
        AuctionRoomState state = requireRoom(roomId);
        ensureAuctioneer(state, sessionId);
        state.getLock().lock();
        try {
            Player player = state.getCurrentPlayer();
            if (player == null) {
                throw new IllegalStateException("No current player");
            }
            player.setStatus(PlayerStatus.UNSOLD);
            state.getUnsoldPlayers().add(player);
            state.getAvailablePlayers().removeIf(p -> p.getId().equals(player.getId()));

            state.setCurrentPlayer(null);
            state.setCurrentBid(0);
            state.setHighestBidderTeamId(null);

            return new UnsoldResult(player.getId(), player.getName());
        } finally {
            state.getLock().unlock();
        }
    }

    /**
     * Re-auction: move a player from unsold back to available pool so they can be sent to auction again.
     * Only the auctioneer can do this. The player's setId is set to "reauction" so the frontend can show them in the re-auction set.
     */
    public void addPlayerBackToPool(String roomId, String sessionId, String playerId) {
        String id = playerId != null ? String.valueOf(playerId).trim() : null;
        if (id == null || id.isEmpty()) {
            throw new IllegalArgumentException("playerId is required");
        }
        AuctionRoomState state = requireRoom(roomId);
        ensureAuctioneer(state, sessionId);
        state.getLock().lock();
        try {
            Player player = state.getUnsoldPlayers().stream()
                    .filter(p -> id.equals(p.getId()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Player not found in unsold list: " + id));
            state.getUnsoldPlayers().removeIf(p -> id.equals(p.getId()));
            player.setStatus(PlayerStatus.AVAILABLE);
            player.setSetId("reauction"); // so frontend can show in "Re-auction (Unsold)" set
            state.getAvailablePlayers().add(player);
        } finally {
            state.getLock().unlock();
        }
    }

    private Player toModel(PlayerEntity e) {
        return Player.builder()
                .id(e.getId())
                .name(e.getName())
                .role(e.getRole())
                .country(e.getCountry())
                .basePriceCr(e.getBasePriceCr())
                .status(e.getStatus())
                .setId(e.getSetId())
                .setNumber(e.getSetNumber())
                .setContains(e.getSetContains())
                .franchise(e.getFranchise())
                .capped(e.isCapped())
                .build();
    }

    public record BidResult(boolean accepted, String reason, Player player, double bid, Team team) {
        public static BidResult accepted(Player player, double bid, Team team) {
            return new BidResult(true, null, player, bid, team);
        }

        public static BidResult rejected(String reason) {
            return new BidResult(false, reason, null, 0, null);
        }
    }

    private void ensureAuctioneer(AuctionRoomState state, String sessionId) {
        String auctioneerSessionId = state.getAuctioneerSessionId();
        if (auctioneerSessionId == null || !auctioneerSessionId.equals(sessionId)) {
            throw new IllegalStateException("Only the auctioneer can perform this action");
        }
    }
}

