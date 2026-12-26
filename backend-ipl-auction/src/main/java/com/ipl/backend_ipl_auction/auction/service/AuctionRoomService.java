package com.ipl.backend_ipl_auction.auction.service;

import com.ipl.backend_ipl_auction.auction.dto.AuctionStateDto;
import com.ipl.backend_ipl_auction.auction.dto.CreateRoomRequest;
import com.ipl.backend_ipl_auction.auction.model.*;
import com.ipl.backend_ipl_auction.persistence.entity.BidEntity;
import com.ipl.backend_ipl_auction.persistence.entity.PlayerEntity;
import com.ipl.backend_ipl_auction.persistence.entity.RoomEntity;
import com.ipl.backend_ipl_auction.persistence.entity.RoomStateEntity;
import com.ipl.backend_ipl_auction.persistence.entity.TeamEntity;
import com.ipl.backend_ipl_auction.persistence.entity.TeamPlayerEntity;
import com.ipl.backend_ipl_auction.persistence.repository.BidRepository;
import com.ipl.backend_ipl_auction.persistence.repository.PlayerRepository;
import com.ipl.backend_ipl_auction.persistence.repository.RoomRepository;
import com.ipl.backend_ipl_auction.persistence.repository.RoomStateRepository;
import com.ipl.backend_ipl_auction.persistence.repository.TeamPlayerRepository;
import com.ipl.backend_ipl_auction.persistence.repository.TeamRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AuctionRoomService {

    private static final Logger log = LoggerFactory.getLogger(AuctionRoomService.class);
    private static final double DEFAULT_TEAM_PURSE = 120.0;
    private static final int MAX_PARTICIPANTS_PER_ROOM = 10;

    /** Single in-memory state per room. REST and WebSocket both read this; same state for auctioneer and all participants. */
    private final Map<String, AuctionRoomState> rooms = new ConcurrentHashMap<>();
    private final PlayerRepository playerRepository;
    private final RoomRepository roomRepository;
    private final RoomStateRepository roomStateRepository;
    private final TeamRepository teamRepository;
    private final TeamPlayerRepository teamPlayerRepository;
    private final BidRepository bids;
    private final TransactionTemplate transactions;

    public record CreatedRoom(String roomId, String code) {}

    public CreatedRoom createRoom(CreateRoomRequest request) {
        String roomId = UUID.randomUUID().toString().substring(0, 8);
        RoomEntity roomEntity = new RoomEntity();
        roomEntity.setRoomCode(roomId);
        if (request != null && request.getAuctioneerName() != null) {
            roomEntity.setAuctioneerName(cleanName(request.getAuctioneerName()));
        }
        String code = RejoinCode.issue();
        roomEntity.setAuctioneerCodeHash(RejoinCode.hash(code));
        roomEntity.setMaxPlayersPerTeam(request != null && request.getMaxPlayersPerTeam() != null ? request.getMaxPlayersPerTeam() : 25);
        roomEntity.setBudgetCrPerTeam(request != null && request.getBudgetCrPerTeam() != null ? request.getBudgetCrPerTeam() : 120.0);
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
        persistRoomState(state);
        rooms.put(roomId, state);
        return new CreatedRoom(roomId, code);
    }

    public Optional<AuctionRoomState> getRoom(String roomId) {
        // MySQL may compare codes case-insensitively. Keep a single key and lock per room.
        String canonicalId = roomId.toLowerCase(Locale.ROOT);
        return Optional.ofNullable(rooms.computeIfAbsent(canonicalId, id -> restoreRoomFromDb(id).orElse(null)));
    }

    public AuctionRoomState requireRoom(String roomId) {
        return getRoom(roomId).orElseThrow(() -> new IllegalArgumentException("Room not found: " + roomId));
    }

    public AuctionStateDto toDto(AuctionRoomState state) {
        state.getLock().lock();
        try {
            return AuctionStateDto.builder()
                    .roomId(state.getRoomId())
                    .auctionStatus(state.getAuctionStatus())
                    .currentPlayer(state.getCurrentPlayer() == null ? null : copy(state.getCurrentPlayer()))
                    .currentBid(state.getCurrentBid())
                    .highestBidderTeamId(state.getHighestBidderTeamId())
                    .availablePlayers(state.getAvailablePlayers().stream().map(this::copy).toList())
                    .unsoldPlayers(state.getUnsoldPlayers().stream().map(this::copy).toList())
                    .teams(state.getTeams().values().stream().map(this::copy).toList())
                    .build();
        } finally {
            state.getLock().unlock();
        }
    }

    private Player copy(Player player) {
        return player.toBuilder().build();
    }

    private Team copy(Team team) {
        Team snapshot = new Team();
        snapshot.setId(team.getId());
        snapshot.setName(team.getName());
        snapshot.setBudgetCr(team.getBudgetCr());
        snapshot.setMaxPlayers(team.getMaxPlayers());
        snapshot.setPurseRemaining(team.getPurseRemaining());
        snapshot.getPlayers().addAll(team.getPlayers());
        return snapshot;
    }

    public record JoinResult(Long teamId, String issuedCode) {}

    public static class SeatOccupiedException extends IllegalStateException {
        SeatOccupiedException(String seat) {
            super(seat + " is already connected. Close the original tab before rejoining here.");
        }
    }

    private static String cleanName(String value) {
        String name = value == null ? "" : value.strip();
        if (name.isBlank() || name.length() > 100) {
            throw new IllegalArgumentException("Enter a name up to 100 characters.");
        }
        return name;
    }

    private static void checkVacant(String current, String sessionId, String seat) {
        if (current != null && !current.equals(sessionId)) {
            throw new SeatOccupiedException(seat);
        }
    }

    public void disconnect(String roomId, String sessionId) {
        var state = rooms.get(roomId.toLowerCase(Locale.ROOT));
        if (state == null) return;
        state.getLock().lock();
        try {
            // A delayed close must never release a replacement session.
            if (sessionId.equals(state.getAuctioneerSessionId())) state.setAuctioneerSessionId(null);
            state.getTeamSessions().values().removeIf(sessionId::equals);
        } finally {
            state.getLock().unlock();
        }
    }

    public JoinResult registerTeam(String roomId, String sessionId, String displayName, Role role, String code) {
        AuctionRoomState state = requireRoom(roomId);
        if (role == null) throw new IllegalArgumentException("Choose a role.");
        String name = cleanName(displayName);
        state.getLock().lock();
        try {
            RoomEntity room = roomRepository.findByRoomCode(state.getRoomId())
                    .orElseThrow(() -> new IllegalArgumentException("Room not found."));
            if (role == Role.AUCTIONEER) {
                RejoinCode.verify(code, room.getAuctioneerCodeHash(),
                        "Enter your private auctioneer code. For older rooms, ask the server administrator.");
                checkVacant(state.getAuctioneerSessionId(), sessionId, "The auctioneer");
                if (state.getTeamSessions().containsValue(sessionId)) {
                    throw new IllegalStateException("You already joined as a participant.");
                }
                if (room.getAuctioneerName() == null) {
                    if (teamRepository.findByRoomAndNameIgnoreCase(room, name).isPresent()) {
                        throw new IllegalArgumentException("A team already uses this name. Choose another auctioneer name.");
                    }
                    room.setAuctioneerName(name);
                    roomRepository.save(room);
                } else if (!name.equalsIgnoreCase(room.getAuctioneerName())) {
                    throw new IllegalArgumentException("Use the original auctioneer name for this room.");
                }
                state.setAuctioneerSessionId(sessionId);
                return new JoinResult(null, null);
            }

            if (name.equalsIgnoreCase(room.getAuctioneerName())) {
                throw new IllegalArgumentException("That name belongs to the auctioneer. Choose a different team name.");
            }
            if (sessionId.equals(state.getAuctioneerSessionId()) || state.getTeamSessions().containsValue(sessionId)) {
                throw new IllegalStateException("This connection has already joined the room.");
            }

            // A returning owner doesn't take a new seat, even when every team is registered.
            var existing = teamRepository.findByRoomAndNameIgnoreCase(room, name);
            TeamEntity saved;
            String issued = null;
            if (existing.isPresent()) {
                saved = existing.get();
                RejoinCode.verify(code, saved.getRejoinCodeHash(),
                        "This team already exists. Enter its private code or ask the auctioneer to reset it.");
                checkVacant(state.getTeamSessions().get(saved.getId()), sessionId, "This team");
            } else {
                if (code != null && !code.isBlank()) {
                    throw new IllegalArgumentException("Check your room and team name before rejoining.");
                }
                if (state.getTeams().size() >= MAX_PARTICIPANTS_PER_ROOM) {
                    throw new IllegalStateException("Room full. Existing teams can rejoin with their original team name and code.");
                }
                if (state.getAuctionStatus() != AuctionStatus.NOT_STARTED) {
                    throw new IllegalStateException("Registration closed when the auction started. Only the original teams can rejoin.");
                }
                issued = RejoinCode.issue();
                TeamEntity entity = new TeamEntity();
                entity.setName(name);
                entity.setRejoinCodeHash(RejoinCode.hash(issued));
                entity.setPurseRemaining(roomBudgetCr(room));
                entity.setRoom(room);
                saved = teamRepository.save(entity);
                Team team = new Team();
                team.setId(saved.getId());
                team.setName(saved.getName());
                team.setBudgetCr(roomBudgetCr(room));
                team.setPurseRemaining(saved.getPurseRemaining());
                team.setMaxPlayers(roomMaxPlayers(room));
                state.getTeams().put(team.getId(), team);
            }
            state.getTeamSessions().put(saved.getId(), sessionId);
            return new JoinResult(saved.getId(), issued);
        } finally {
            state.getLock().unlock();
        }
    }

    public record CodeReset(String code, String revokedSession) {}

    public CodeReset resetTeamCode(String roomId, String sessionId, Long teamId) {
        AuctionRoomState state = requireRoom(roomId);
        state.getLock().lock();
        try {
            ensureAuctioneer(state, sessionId);
            if (!state.getTeams().containsKey(teamId)) {
                throw new IllegalArgumentException("Team not found in this room.");
            }
            var entity = teamRepository.findById(teamId).orElseThrow();
            String code = RejoinCode.issue();
            entity.setRejoinCodeHash(RejoinCode.hash(code));
            teamRepository.save(entity);
            return new CodeReset(code, state.getTeamSessions().remove(teamId));
        } finally {
            state.getLock().unlock();
        }
    }

    public void startAuction(String roomId, String sessionId) {
        transition(roomId, sessionId, AuctionStatus.NOT_STARTED, AuctionStatus.RUNNING);
    }

    public void pauseAuction(String roomId, String sessionId) {
        transition(roomId, sessionId, AuctionStatus.RUNNING, AuctionStatus.PAUSED);
    }

    public void resumeAuction(String roomId, String sessionId) {
        transition(roomId, sessionId, AuctionStatus.PAUSED, AuctionStatus.RUNNING);
    }

    public void endAuction(String roomId, String sessionId) {
        transition(roomId, sessionId, AuctionStatus.RUNNING, AuctionStatus.ENDED);
    }

    private void transition(String roomId, String sessionId, AuctionStatus from, AuctionStatus to) {
        AuctionRoomState state = requireRoom(roomId);
        state.getLock().lock();
        try {
            ensureAuctioneer(state, sessionId);
            if (state.getAuctionStatus() != from) {
                throw new IllegalStateException("Auction is " + state.getAuctionStatus() + ". Check the room status.");
            }
            if (from == AuctionStatus.NOT_STARTED && state.getTeams().isEmpty()) {
                throw new IllegalStateException("Wait for at least one team before locking registration.");
            }
            state.setAuctionStatus(to);
            try {
                persistRoomState(state);
            } catch (RuntimeException error) {
                state.setAuctionStatus(from);
                throw error;
            }
        } finally {
            state.getLock().unlock();
        }
    }

    private void requireRunningAuctioneer(AuctionRoomState state, String sessionId) {
        ensureAuctioneer(state, sessionId);
        if (state.getAuctionStatus() != AuctionStatus.RUNNING) {
            throw new IllegalStateException("The auction must be running for this action.");
        }
    }

    public void selectNextPlayer(String roomId, String sessionId, String playerId) {
        String id = playerId != null ? String.valueOf(playerId).trim() : null;
        if (id == null || id.isEmpty()) {
            throw new IllegalArgumentException("playerId is required");
        }
        AuctionRoomState state = requireRoom(roomId);
        state.getLock().lock();
        try {
            requireRunningAuctioneer(state, sessionId);
            if (state.getCurrentPlayer() != null) {
                throw new IllegalStateException("Finish the current player before selecting another.");
            }
            Player player = state.getAvailablePlayers().stream()
                    .filter(p -> id.equals(p.getId()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Player not available: " + id));
            player.setStatus(PlayerStatus.IN_AUCTION);
            state.setCurrentPlayer(player);
            state.setCurrentBid(player.getBasePriceCr());
            state.setHighestBidderTeamId(null);
            state.getAvailablePlayers().removeIf(p -> id.equals(p.getId()));
            persistRoomState(state);
        } finally {
            state.getLock().unlock();
        }
    }

    public BidResult placeBid(String roomId, String sessionId, Long teamId, String playerId, double bidAmount) {
        AuctionRoomState state = requireRoom(roomId);
        state.getLock().lock();
        try {
            if (state.getAuctionStatus() != AuctionStatus.RUNNING) {
                return BidResult.rejected("Auction not in progress");
            }
            if (state.getCurrentPlayer() == null || state.getCurrentPlayer().getStatus() != PlayerStatus.IN_AUCTION) {
                return BidResult.rejected("No player in auction");
            }
            if (!state.getCurrentPlayer().getId().equals(playerId)) {
                return BidResult.rejected("Player changed. Check the current player before bidding.");
            }
            if (teamId == null || !sessionId.equals(state.getTeamSessions().get(teamId))) {
                return BidResult.rejected("This session no longer owns the team. Please rejoin.");
            }
            if (!Double.isFinite(bidAmount) || bidAmount < 0) {
                return BidResult.rejected("Invalid bid amount");
            }
            if (teamId.equals(state.getHighestBidderTeamId())) {
                return BidResult.rejected("You are already leading.");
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
            if (team.getPlayers().size() >= team.getMaxPlayers()) {
                return BidResult.rejected("Squad full");
            }
            if (bidAmount > team.getPurseRemaining()) {
                return BidResult.rejected("Insufficient purse");
            }

            double previous = state.getCurrentBid();
            Long leader = state.getHighestBidderTeamId();
            state.setCurrentBid(bidAmount);
            state.setHighestBidderTeamId(teamId);
            try {
                transactions.executeWithoutResult(tx -> {
                    bids.save(new BidEntity(state.getRoomId(), teamId, playerId, state.getCurrentPlayer().getName(), bidAmount));
                    persistRoomState(state);
                });
            } catch (RuntimeException error) {
                state.setCurrentBid(previous);
                state.setHighestBidderTeamId(leader);
                throw error;
            }
            return BidResult.accepted(state.getCurrentPlayer(), state.getCurrentBid(), team);
        } finally {
            state.getLock().unlock();
        }
    }

    /** Result of marking a player sold, for broadcasting a toast event. */
    public record SoldResult(String playerId, String playerName, String teamName, double soldPriceCr) {}

    public SoldResult markPlayerSold(String roomId, String sessionId) {
        AuctionRoomState state = requireRoom(roomId);
        state.getLock().lock();
        try {
            requireRunningAuctioneer(state, sessionId);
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
            if (team.getPlayers().size() >= team.getMaxPlayers()) {
                throw new IllegalStateException("Squad full");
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
            persistRoomState(state);
            return new SoldResult(player.getId(), player.getName(), team.getName(), price);
        } finally {
            state.getLock().unlock();
        }
    }

    /** Result of marking a player unsold, for broadcasting a toast event. */
    public record UnsoldResult(String playerId, String playerName) {}

    public UnsoldResult markPlayerUnsold(String roomId, String sessionId) {
        AuctionRoomState state = requireRoom(roomId);
        state.getLock().lock();
        try {
            requireRunningAuctioneer(state, sessionId);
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
            persistRoomState(state);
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
        state.getLock().lock();
        try {
            requireRunningAuctioneer(state, sessionId);
            Player player = state.getUnsoldPlayers().stream()
                    .filter(p -> id.equals(p.getId()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Player not found in unsold list: " + id));
            state.getUnsoldPlayers().removeIf(p -> id.equals(p.getId()));
            player.setStatus(PlayerStatus.AVAILABLE);
            player.setSetId("reauction"); // so frontend can show in "Re-auction (Unsold)" set
            state.getAvailablePlayers().add(player);
            persistRoomState(state);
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

    void ensureAuctioneer(AuctionRoomState state, String sessionId) {
        String auctioneerSessionId = state.getAuctioneerSessionId();
        if (auctioneerSessionId == null || !auctioneerSessionId.equals(sessionId)) {
            throw new IllegalStateException("Only the auctioneer can perform this action");
        }
    }

    /** Persist current in-memory room state to DB so it can be restored after restart. */
    void persistRoomState(AuctionRoomState state) {
        RoomEntity roomEntity = roomRepository.findByRoomCode(state.getRoomId()).orElseThrow();
        state.getLock().lock();
        try {
            RoomStateEntity entity = roomStateRepository.findByRoom_Id(roomEntity.getId())
                    .orElseGet(() -> {
                        RoomStateEntity e = new RoomStateEntity();
                        e.setRoom(roomEntity);
                        return e;
                    });
            if (!state.getPlayerOverrides().isEmpty() || entity.getPlayerOverrides() != null) {
                entity.setPlayerOverrides(new HashMap<>(state.getPlayerOverrides()));
            }
            entity.setAuctionStatus(state.getAuctionStatus().name());
            entity.setCurrentBid(state.getCurrentBid());
            entity.setHighestBidderTeamId(state.getHighestBidderTeamId());
            entity.setCurrentPlayerId(state.getCurrentPlayer() != null ? state.getCurrentPlayer().getId() : null);
            entity.setAvailablePlayerIdsJson(state.getAvailablePlayers().stream().map(Player::getId).collect(Collectors.joining(",")));
            entity.setUnsoldPlayerIdsJson(state.getUnsoldPlayers().stream().map(Player::getId).collect(Collectors.joining(",")));
            entity.setReauctionPlayerIds(state.getAvailablePlayers().stream()
                    .filter(player -> "reauction".equals(player.getSetId()))
                    .map(Player::getId).collect(Collectors.joining(",")));
            roomStateRepository.save(entity);
        } finally {
            state.getLock().unlock();
        }
    }

    /** Restore room state from DB when not in memory (e.g. after server restart). Puts state in map and returns it. */
    private Optional<AuctionRoomState> restoreRoomFromDb(String roomId) {
        RoomEntity roomEntity = roomRepository.findByRoomCode(roomId).orElse(null);
        if (roomEntity == null) return Optional.empty();
        RoomStateEntity stateEntity = roomStateRepository.findByRoom_Id(roomEntity.getId()).orElse(null);
        if (stateEntity == null) return Optional.empty();

        AuctionRoomState state = new AuctionRoomState(roomId);
        state.setAuctionStatus(AuctionStatus.valueOf(stateEntity.getAuctionStatus()));
        state.setCurrentBid(stateEntity.getCurrentBid() != null ? stateEntity.getCurrentBid() : 0);
        state.setHighestBidderTeamId(stateEntity.getHighestBidderTeamId());

        List<String> availableIds = parseIdList(stateEntity.getAvailablePlayerIdsJson());
        List<String> unsoldIds = parseIdList(stateEntity.getUnsoldPlayerIdsJson());

        var reauctionIds = new HashSet<>(parseIdList(stateEntity.getReauctionPlayerIds()));
        // Fetch the remaining catalog in one query and retain the stored ordering.
        Set<String> ids = new HashSet<>(availableIds);
        ids.addAll(unsoldIds);
        String current = stateEntity.getCurrentPlayerId();
        if (current != null && !current.isBlank()) ids.add(current);
        Map<String, Player> players = playerRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(PlayerEntity::getId, this::toModel));
        if (stateEntity.getPlayerOverrides() != null) {
            state.getPlayerOverrides().putAll(stateEntity.getPlayerOverrides());
            state.getPlayerOverrides().forEach((id, player) -> {
                if (ids.contains(id)) players.put(id, copy(player));
            });
        }
        if (!players.keySet().containsAll(ids)) {
            throw new IllegalStateException("Room players are missing from the catalog. Ask the administrator to restore them.");
        }
        for (String id : availableIds) {
            Player player = players.get(id);
            player.setStatus(PlayerStatus.AVAILABLE);
            if (reauctionIds.contains(id)) player.setSetId("reauction");
            state.getAvailablePlayers().add(player);
        }
        for (String id : unsoldIds) {
            Player player = players.get(id);
            player.setStatus(PlayerStatus.UNSOLD);
            state.getUnsoldPlayers().add(player);
        }
        if (current != null && !current.isBlank()) {
            Player player = players.get(current);
            player.setStatus(PlayerStatus.IN_AUCTION);
            state.setCurrentPlayer(player);
        }

        double budgetCr = roomBudgetCr(roomEntity);
        int maxPlayers = roomMaxPlayers(roomEntity);
        List<TeamEntity> teamEntities = teamRepository.findByRoomId(roomEntity.getId());
        for (TeamEntity te : teamEntities) {
            Team team = new Team();
            team.setId(te.getId());
            team.setName(te.getName());
            team.setBudgetCr(budgetCr);
            team.setMaxPlayers(maxPlayers);
            team.setPurseRemaining(te.getPurseRemaining());
            for (TeamPlayerEntity tpe : teamPlayerRepository.findByTeamId(te.getId())) {
                Player override = state.getPlayerOverrides().get(tpe.getPlayerId());
                Player sold = override == null ? playerFromTeamPlayer(tpe)
                        : override.toBuilder().status(PlayerStatus.SOLD).soldPriceCr(tpe.getPrice()).build();
                team.getPlayers().add(sold);
            }
            state.getTeams().put(team.getId(), team);
        }

        return Optional.of(state);
    }

    private static List<String> parseIdList(String csv) {
        if (csv == null || csv.isBlank()) return List.of();
        return Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    private Player playerFromTeamPlayer(TeamPlayerEntity tpe) {
        return Player.builder()
                .id(tpe.getPlayerId())
                .name(tpe.getPlayerName())
                .role(tpe.getPlayerRole())
                .soldPriceCr(tpe.getPrice())
                .status(PlayerStatus.SOLD)
                .build();
    }

    private static double roomBudgetCr(RoomEntity room) {
        return room.getBudgetCrPerTeam() != null ? room.getBudgetCrPerTeam() : DEFAULT_TEAM_PURSE;
    }

    private static int roomMaxPlayers(RoomEntity room) {
        return room.getMaxPlayersPerTeam() != null ? room.getMaxPlayersPerTeam() : 25;
    }
}

