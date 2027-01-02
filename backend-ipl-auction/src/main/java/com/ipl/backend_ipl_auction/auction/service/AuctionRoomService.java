package com.ipl.backend_ipl_auction.auction.service;

import com.ipl.backend_ipl_auction.auction.dto.AuctionStateDto;
import com.ipl.backend_ipl_auction.auction.dto.CreateRoomRequest;
import com.ipl.backend_ipl_auction.auction.model.*;
import com.ipl.backend_ipl_auction.auth.GoogleAccount;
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
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.dao.DataAccessException;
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

    public record CreatedRoom(String roomId) {}

    public CreatedRoom createRoom(CreateRoomRequest request, GoogleAccount account) {
        requireAccount(account);
        if (request == null) throw new IllegalArgumentException("Enter room details.");
        League league = request.getLeague();
        if (league == null) throw new IllegalArgumentException("Choose IPL or WPL.");
        Integer participantCount = request.getParticipantCount();
        if (participantCount != null && (participantCount < 1 || participantCount > MAX_PARTICIPANTS_PER_ROOM)) {
            throw new IllegalArgumentException("Choose between 1 and " + MAX_PARTICIPANTS_PER_ROOM + " participants.");
        }
        String roomId = UUID.randomUUID().toString().substring(0, 8);
        RoomEntity roomEntity = new RoomEntity();
        roomEntity.setRoomCode(roomId);
        roomEntity.setLeague(league);
        roomEntity.setParticipantCount(participantCount);
        roomEntity.setAuctioneerName(cleanName(request.getAuctioneerName()));
        roomEntity.setAuctioneerGoogleSubject(account.subject());
        roomEntity.setAuctioneerGoogleEmail(account.email());
        roomEntity.setTradeSetupPending(true);
        roomEntity.setMaxPlayersPerTeam(request.getMaxPlayersPerTeam() != null ? request.getMaxPlayersPerTeam() : league.maximum);
        if (roomMaxPlayers(roomEntity) < 1) throw new IllegalArgumentException("Choose a positive squad size.");
        int minimum = request.getMinPlayersPerTeam() != null
                ? request.getMinPlayersPerTeam() : Math.min(league.minimum, roomMaxPlayers(roomEntity));
        if (minimum < 1 || minimum > roomMaxPlayers(roomEntity)) {
            throw new IllegalArgumentException("Choose a positive minimum no greater than the maximum.");
        }
        roomEntity.setMinPlayersPerTeam(minimum);
        roomEntity.setAuctioneerEmail(contactEmail(request.getAuctioneerEmail(), account));
        roomEntity.setBudgetCrPerTeam(request.getBudgetCrPerTeam() != null ? request.getBudgetCrPerTeam() : 120.0);
        if (!Double.isFinite(roomEntity.getBudgetCrPerTeam()) || roomEntity.getBudgetCrPerTeam() <= 0) {
            throw new IllegalArgumentException("Enter a positive purse per team.");
        }
        List<PlayerEntity> availablePlayers;
        try {
            availablePlayers = playerRepository.auctionPool(league);
        } catch (DataAccessException e) {
            log.warn("Cannot load the {} catalog", league, e);
            throw new IllegalArgumentException("The " + league + " player catalog is unavailable. Please try again later.");
        }
        if (league == League.WPL && availablePlayers.isEmpty()) {
            throw new IllegalArgumentException("No WPL players are available for this season.");
        }
        if (participantCount != null && (long) minimum * participantCount > availablePlayers.size()) {
            throw new IllegalArgumentException("Only " + availablePlayers.size() + " players are available. "
                    + "Reduce the minimum squad size or the participant count.");
        }
        roomRepository.save(roomEntity);

        AuctionRoomState state = new AuctionRoomState(roomId);
        state.setLeague(league);
        state.setParticipantCount(participantCount);
        state.setMinPlayersPerTeam(roomEntity.getMinPlayersPerTeam());
        state.setMaxPlayersPerTeam(roomMaxPlayers(roomEntity));
        availablePlayers.stream()
                .map(this::toModel)
                .forEach(state.getAvailablePlayers()::add);
        persistRoomState(state);
        rooms.put(roomId, state);
        return new CreatedRoom(roomId);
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
                    .league(state.getLeague())
                    .auctionStatus(state.getAuctionStatus())
                    .participantCount(state.getParticipantCount())
                    .minPlayersPerTeam(state.getMinPlayersPerTeam())
                    .maxPlayersPerTeam(state.getMaxPlayersPerTeam())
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

    public record JoinResult(Long teamId) {}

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

    private static String optionalEmail(String input) {
        if (input == null || input.isBlank()) return null;
        String value = input.strip();
        if (value.length() <= 254 && input.indexOf('\r') < 0 && input.indexOf('\n') < 0) {
            try {
                var address = new InternetAddress(value, true);
                address.validate();
                if (!address.isGroup() && value.equals(address.getAddress())) return value;
            } catch (AddressException ignored) {
                // Never include a submitted address in a validation error.
            }
        }
        throw new IllegalArgumentException("Enter one valid email address or leave it blank.");
    }

    public static class AuctionEndedException extends IllegalStateException {
        AuctionEndedException() {
            super("This auction has ended. Open room results to view squads and the leaderboard.");
        }
    }

    private static String contactEmail(String input, GoogleAccount account) {
        String contact = optionalEmail(input);
        if (contact != null && !account.email().equalsIgnoreCase(contact)) {
            throw new IllegalArgumentException("Use the signed-in email for leaderboard updates.");
        }
        return contact;
    }

    private static void requireAccount(GoogleAccount account) {
        if (account == null) throw new IllegalArgumentException("Sign in with Google to enter the auction.");
    }

    private static void verifyOwner(String subject, GoogleAccount account) {
        if (subject == null || !subject.equals(account.subject())) {
            throw new IllegalArgumentException("This seat does not belong to your Google account.");
        }
    }

    // Claims run under the room lock, so different rooms can share accounts independently.
    private void checkIdentityAvailable(RoomEntity room, boolean host, Long ownTeam, GoogleAccount account) {
        if (!host) checkOtherSeat(account, room.getAuctioneerGoogleSubject(),
                room.getAuctioneerGoogleEmail(), room.getAuctioneerEmail());
        for (var team : teamRepository.findByRoomId(room.getId())) {
            if (!team.getId().equals(ownTeam)) {
                checkOtherSeat(account, team.getGoogleSubject(), team.getGoogleEmail(), team.getLeaderboardEmail());
            }
        }
    }

    private static void checkOtherSeat(GoogleAccount account, String subject, String email, String contact) {
        if (account.subject().equals(subject)
                || account.email().equalsIgnoreCase(email) || account.email().equalsIgnoreCase(contact)) {
            throw new IllegalArgumentException("This account or email already has a seat in this room.");
        }
    }

    public JoinResult claimSeat(String roomId, String sessionId, String displayName, Role role,
                                String email, boolean results, GoogleAccount account) {
        requireAccount(account);
        AuctionRoomState state = requireRoom(roomId);
        if (role == null) throw new IllegalArgumentException("Choose a role.");
        String name = cleanName(displayName);
        state.getLock().lock();
        try {
            if (state.getAuctionStatus() == AuctionStatus.ENDED) {
                if (!results) throw new AuctionEndedException();
            } else if (results) {
                throw new IllegalStateException("Use the auction room until the auction ends.");
            }
            RoomEntity room = roomRepository.findByRoomCode(state.getRoomId())
                    .orElseThrow(() -> new IllegalArgumentException("Room not found."));
            if (role == Role.AUCTIONEER) {
                verifyOwner(room.getAuctioneerGoogleSubject(), account);
                checkVacant(state.getAuctioneerSessionId(), sessionId, "The auctioneer");
                if (state.getTeamSessions().containsValue(sessionId)) {
                    throw new IllegalStateException("You already joined as a participant.");
                }
                if (!name.equalsIgnoreCase(room.getAuctioneerName())) {
                    throw new IllegalArgumentException("Use the original auctioneer name for this room.");
                }
                if (!account.email().equals(room.getAuctioneerGoogleEmail())) {
                    checkIdentityAvailable(room, true, null, account);
                    room.setAuctioneerGoogleEmail(account.email());
                    if (room.getAuctioneerEmail() != null) room.setAuctioneerEmail(account.email());
                    roomRepository.save(room);
                }
                state.setAuctioneerSessionId(sessionId);
                return new JoinResult(null);
            }

            if (name.equalsIgnoreCase(room.getAuctioneerName())) {
                throw new IllegalArgumentException("That name belongs to the auctioneer. Choose a different team name.");
            }
            if (sessionId.equals(state.getAuctioneerSessionId()) || state.getTeamSessions().containsValue(sessionId)) {
                throw new IllegalStateException("This connection has already joined the room.");
            }

            // A returning owner doesn't take a new seat, even when every team is registered.
            String contact = contactEmail(email, account);
            var existing = teamRepository.findByRoomAndNameIgnoreCase(room, name);
            TeamEntity saved;
            if (existing.isPresent()) {
                saved = existing.get();
                verifyOwner(saved.getGoogleSubject(), account);
                checkVacant(state.getTeamSessions().get(saved.getId()), sessionId, "This team");
                if (!account.email().equals(saved.getGoogleEmail())
                        || (contact != null && !contact.equals(saved.getLeaderboardEmail()))) {
                    checkIdentityAvailable(room, false, saved.getId(), account);
                    saved.setGoogleEmail(account.email());
                    if (contact != null || saved.getLeaderboardEmail() != null) saved.setLeaderboardEmail(account.email());
                    teamRepository.save(saved);
                }
            } else {
                int capacity = state.getParticipantCount() == null ? MAX_PARTICIPANTS_PER_ROOM : state.getParticipantCount();
                if (state.getTeams().size() >= capacity) {
                    throw new IllegalStateException("Room full. Existing teams can rejoin with their original Google account.");
                }
                if (state.getAuctionStatus() != AuctionStatus.NOT_STARTED) {
                    throw new IllegalStateException("Registration closed when the auction started. Only the original teams can rejoin.");
                }
                checkIdentityAvailable(room, false, null, account);
                TeamEntity entity = new TeamEntity();
                entity.setName(name);
                entity.setLeaderboardEmail(contact);
                entity.setGoogleSubject(account.subject());
                entity.setGoogleEmail(account.email());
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
            return new JoinResult(saved.getId());
        } finally {
            state.getLock().unlock();
        }
    }

    public void startAuction(String roomId, String sessionId) {
        startAuction(roomId, sessionId, null);
    }

    public record SquadLimits(Integer minPlayersPerTeam, Integer maxPlayersPerTeam) {}

    public void startAuction(String roomId, String sessionId, SquadLimits limits) {
        var state = requireRoom(roomId);
        state.getLock().lock();
        try {
            ensureAuctioneer(state, sessionId);
            if (state.getAuctionStatus() != AuctionStatus.NOT_STARTED) {
                throw new IllegalStateException("Auction has already started.");
            }
            Integer required = state.getParticipantCount();
            if (required != null && state.getTeams().size() != required) {
                throw new IllegalStateException("Wait for all participants to join. "
                        + state.getTeams().size() + "/" + required + " registered.");
            }
            if (state.getTeams().isEmpty()) {
                throw new IllegalStateException("Wait for at least one team before locking registration.");
            }
            int min = limits == null || limits.minPlayersPerTeam() == null
                    ? state.getMinPlayersPerTeam() : limits.minPlayersPerTeam();
            int max = limits == null || limits.maxPlayersPerTeam() == null
                    ? state.getMaxPlayersPerTeam() : limits.maxPlayersPerTeam();
            if (min < 1 || min > max) {
                throw new IllegalArgumentException("Choose a positive minimum no greater than the maximum.");
            }
            if ((long) min * state.getTeams().size() > state.getAvailablePlayers().size()) {
                throw new IllegalArgumentException("Too few players. Lower the minimum or add more players.");
            }
            double cheapest = state.getAvailablePlayers().stream().mapToDouble(Player::getBasePriceCr)
                    .sorted().limit(min).sum();
            if (state.getTeams().values().stream().anyMatch(t -> t.getPurseRemaining() + 1e-8 < cheapest)) {
                throw new IllegalArgumentException("The purse cannot cover the minimum squad size.");
            }
            state.setAuctionStatus(AuctionStatus.RUNNING);
            try {
                transactions.executeWithoutResult(tx -> {
                    var room = roomRepository.findByRoomCode(state.getRoomId()).orElseThrow();
                    room.setMinPlayersPerTeam(min);
                    room.setMaxPlayersPerTeam(max);
                    persistRoomState(state);
                });
            } catch (RuntimeException error) {
                state.setAuctionStatus(AuctionStatus.NOT_STARTED);
                throw error;
            }
            state.setMinPlayersPerTeam(min);
            state.setMaxPlayersPerTeam(max);
            state.getTeams().values().forEach(team -> team.setMaxPlayers(max));
        } finally {
            state.getLock().unlock();
        }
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
            if (to == AuctionStatus.ENDED) {
                if (state.getCurrentPlayer() != null) {
                    throw new IllegalStateException("Finish the current player before ending the auction.");
                }
                var shortTeams = state.getTeams().values().stream()
                        .filter(team -> team.getPlayers().size() < state.getMinPlayersPerTeam())
                        .map(Team::getName).toList();
                if (!shortTeams.isEmpty()) {
                    throw new IllegalStateException("Minimum squad size is " + state.getMinPlayersPerTeam()
                            + ". Still below minimum: " + String.join(", ", shortTeams));
                }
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

    private static void requireSnapshot(int updated) {
        if (updated != 1) throw new IllegalStateException("Auction recovery snapshot missing");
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
            String available = state.getAvailablePlayers().stream().map(Player::getId)
                    .filter(other -> !id.equals(other)).collect(Collectors.joining(","));
            String reauction = state.getAvailablePlayers().stream().filter(p -> "reauction".equals(p.getSetId()))
                    .map(Player::getId).filter(other -> !id.equals(other)).collect(Collectors.joining(","));
            transactions.executeWithoutResult(tx -> requireSnapshot(roomStateRepository.openLot(
                    state.getRoomId(), id, player.getBasePriceCr(), available, reauction)));
            player.setStatus(PlayerStatus.IN_AUCTION);
            state.setCurrentPlayer(player);
            state.setCurrentBid(player.getBasePriceCr());
            state.setHighestBidderTeamId(null);
            state.getAvailablePlayers().removeIf(p -> id.equals(p.getId()));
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

            int min = state.getMinPlayersPerTeam();
            int needed = state.getTeams().values().stream()
                    .mapToInt(t -> Math.max(0, min - t.getPlayers().size() - (t == team ? 1 : 0))).sum();
            if (needed > state.getAvailablePlayers().size() + state.getUnsoldPlayers().size()) {
                return BidResult.rejected("Remaining players are needed for other teams to reach the minimum.");
            }
            int slots = min - team.getPlayers().size() - 1;
            if (slots > 0) {
                double reserve = java.util.stream.Stream.concat(state.getAvailablePlayers().stream(),
                                state.getUnsoldPlayers().stream()).mapToDouble(Player::getBasePriceCr)
                        .sorted().limit(slots).sum();
                if (bidAmount + reserve > team.getPurseRemaining() + 1e-8) {
                    return BidResult.rejected("Keep enough purse to reach the minimum squad size.");
                }
            }

            // Commit history and the recovery snapshot together before exposing the new leader.
            transactions.executeWithoutResult(tx -> {
                bids.save(new BidEntity(state.getRoomId(), teamId, playerId, state.getCurrentPlayer().getName(), bidAmount));
                requireSnapshot(roomStateRepository.updateLot(state.getRoomId(), playerId, bidAmount, teamId));
            });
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

            double remaining = team.getPurseRemaining() - price;
            transactions.executeWithoutResult(tx -> {
                TeamEntity teamEntity = teamRepository.findById(teamId)
                        .orElseThrow(() -> new IllegalStateException("Team entity not found for id " + teamId));
                teamEntity.setPurseRemaining(remaining);

                TeamPlayerEntity teamPlayerEntity = new TeamPlayerEntity();
                teamPlayerEntity.setPlayerId(player.getId());
                teamPlayerEntity.setPlayerName(player.getName());
                teamPlayerEntity.setPlayerRole(player.getRole());
                teamPlayerEntity.setPlayerCountry(player.getCountry());
                teamPlayerEntity.setPlayerFranchise(player.getFranchise());
                teamPlayerEntity.setPrice(price);
                teamPlayerEntity.setTeam(teamEntity);

                teamPlayerRepository.save(teamPlayerEntity);
                requireSnapshot(roomStateRepository.updateLot(state.getRoomId(), null, 0, null));
            });
            team.setPurseRemaining(remaining);
            player.setSoldPriceCr(price);
            team.getPlayers().add(player);
            player.setStatus(PlayerStatus.SOLD);
            state.getAvailablePlayers().removeIf(p -> p.getId().equals(player.getId()));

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
                .contractPriceCr(e.getContractPriceCr())
                .season(e.getSeason())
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
        persistRoomState(state, null);
    }

    void persistRoomState(AuctionRoomState state, String replacementId) {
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
            if (replacementId != null) {
                // An ended room may have only a partial catalog in memory. Preserve other IDs
                // in their original order so they can return if the catalog is repaired.
                entity.setAvailablePlayerIdsJson(withoutId(entity.getAvailablePlayerIdsJson(), replacementId));
                entity.setUnsoldPlayerIdsJson(withoutId(entity.getUnsoldPlayerIdsJson(), replacementId));
                entity.setReauctionPlayerIds(withoutId(entity.getReauctionPlayerIds(), replacementId));
                roomStateRepository.save(entity);
                return;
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
        state.setLeague(roomEntity.getLeague());
        state.setParticipantCount(roomEntity.getParticipantCount());
        state.setAuctionStatus(AuctionStatus.valueOf(stateEntity.getAuctionStatus()));
        state.setMaxPlayersPerTeam(roomMaxPlayers(roomEntity));
        // Old auctions never agreed on a minimum. Only set one if they haven't started.
        state.setMinPlayersPerTeam(roomEntity.getMinPlayersPerTeam() != null ? roomEntity.getMinPlayersPerTeam()
                : state.getAuctionStatus() == AuctionStatus.NOT_STARTED ? Math.min(20, roomMaxPlayers(roomEntity)) : 0);
        // Some legacy rooms ended with an unfinished lot. Only recorded purchases belong to a squad.
        boolean ended = state.getAuctionStatus() == AuctionStatus.ENDED;
        String current = null;
        if (!ended) {
            current = stateEntity.getCurrentPlayerId();
            state.setCurrentBid(stateEntity.getCurrentBid() != null ? stateEntity.getCurrentBid() : 0);
            state.setHighestBidderTeamId(stateEntity.getHighestBidderTeamId());
        }

        List<String> availableIds = parseIdList(stateEntity.getAvailablePlayerIdsJson());
        List<String> unsoldIds = parseIdList(stateEntity.getUnsoldPlayerIdsJson());

        var reauctionIds = new HashSet<>(parseIdList(stateEntity.getReauctionPlayerIds()));
        // Fetch the remaining catalog in one query and retain the stored ordering.
        Set<String> ids = new HashSet<>(availableIds);
        ids.addAll(unsoldIds);
        if (current != null && !current.isBlank()) ids.add(current);
        Map<String, Player> players = playerRepository.playersById(roomEntity.getLeague(), ids).stream()
                .collect(Collectors.toMap(PlayerEntity::getId, this::toModel));
        if (stateEntity.getPlayerOverrides() != null) {
            state.getPlayerOverrides().putAll(stateEntity.getPlayerOverrides());
            state.getPlayerOverrides().forEach((id, player) -> {
                if (ids.contains(id)) players.put(id, copy(player));
            });
        }
        // After the auction the remaining pool is only used for optional replacements.
        // A retired catalog entry must not block access to the saved purchases below.
        if (!players.keySet().containsAll(ids)) {
            if (!ended) {
                throw new IllegalStateException("Room players are missing from the catalog. Ask the administrator to restore them.");
            }
            log.warn("Ended room {} has {} unavailable replacement players", roomId,
                    ids.stream().filter(id -> !players.containsKey(id)).count());
        }
        for (String id : availableIds) {
            Player player = players.get(id);
            if (player == null) continue;
            player.setStatus(PlayerStatus.AVAILABLE);
            if (reauctionIds.contains(id)) player.setSetId("reauction");
            state.getAvailablePlayers().add(player);
        }
        for (String id : unsoldIds) {
            Player player = players.get(id);
            if (player == null) continue;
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

        var squad = state.getTeams().values().stream().flatMap(t -> t.getPlayers().stream()).toList();
        if (!squad.isEmpty()) {
            // Purchases from before franchise snapshots still need their team for match previews.
            var missingFranchises = squad.stream()
                    .filter(p -> p.getFranchise() == null || p.getFranchise().isBlank())
                    .collect(Collectors.groupingBy(Player::getId));
            if (!missingFranchises.isEmpty()) {
                for (var entry : playerRepository.playersById(roomEntity.getLeague(), missingFranchises.keySet())) {
                    missingFranchises.get(entry.getId()).forEach(p -> p.setFranchise(entry.getFranchise()));
                }
            }
            var prices = squadBasePrices(roomEntity.getLeague(), squad.stream().map(Player::getId).toList(), stateEntity,
                    bids.findByRoomCodeOrderByIdAsc(roomId));
            squad.forEach(p -> p.setBasePriceCr(prices.getOrDefault(p.getId(), 0.0)));
        }
        return Optional.of(state);
    }

    /** The first accepted bid is required to equal the opening price. It survives catalog changes. */
    public Map<String, Double> squadBasePrices(League league, Collection<String> ids, RoomStateEntity state, List<BidEntity> history) {
        Map<String, Double> prices = new HashMap<>();
        if (state != null && state.getPlayerOverrides() != null) {
            state.getPlayerOverrides().forEach((id, player) -> prices.put(id, player.getBasePriceCr()));
        }
        for (var bid : history) prices.putIfAbsent(bid.getPlayerId(), bid.getAmountCr());

        // Legacy purchases predate bid tracking. Resolve them in one catalog query.
        var missing = ids.stream().filter(id -> !prices.containsKey(id)).toList();
        if (!missing.isEmpty()) {
            playerRepository.playersById(league, missing).forEach(p -> prices.put(p.getId(), p.getBasePriceCr()));
        }
        return prices;
    }

    private static List<String> parseIdList(String csv) {
        if (csv == null || csv.isBlank()) return List.of();
        return Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    private static String withoutId(String csv, String id) {
        if (csv == null) return null;
        return parseIdList(csv).stream().filter(value -> !id.equals(value)).collect(Collectors.joining(","));
    }

    private Player playerFromTeamPlayer(TeamPlayerEntity tpe) {
        return Player.builder()
                .id(tpe.getPlayerId())
                .name(tpe.getPlayerName())
                .role(tpe.getPlayerRole())
                .country(tpe.getPlayerCountry())
                .franchise(tpe.getPlayerFranchise())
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

