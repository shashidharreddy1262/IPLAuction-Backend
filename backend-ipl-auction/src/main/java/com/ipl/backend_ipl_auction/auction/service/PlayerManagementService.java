package com.ipl.backend_ipl_auction.auction.service;

import com.ipl.backend_ipl_auction.auction.model.*;
import com.ipl.backend_ipl_auction.persistence.entity.ReplacementEntity;
import com.ipl.backend_ipl_auction.persistence.repository.ReplacementRepository;
import com.ipl.backend_ipl_auction.persistence.repository.TeamPlayerRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
public class PlayerManagementService {
    private final AuctionRoomService rooms;
    private final TeamPlayerRepository purchases;
    private final ReplacementRepository replacements;
    private final TradeService trades;
    private final TransactionTemplate transactions;

    public enum Action { ADD, EDIT, REMOVE, REPLACE }
    public record Change(Action action, Long teamId, String outgoingId, String existingId, Player player) {}

    public String change(String room, String session, Change request) {
        var state = rooms.requireRoom(room);
        state.getLock().lock();
        try {
            rooms.ensureAuctioneer(state, session);
            if (request.action() == null) throw new IllegalArgumentException("Choose a player action.");
            if (state.getAuctionStatus() == AuctionStatus.NOT_STARTED) {
                return editPool(state, request);
            }
            if (state.getAuctionStatus() == AuctionStatus.ENDED && request.action() == Action.REPLACE) {
                trades.settleDue(state);
                return replaceSold(state, request);
            }
            throw new IllegalStateException("Edit sets before the auction or replace a squad player after it ends.");
        } finally {
            state.getLock().unlock();
        }
    }

    private String editPool(AuctionRoomState state, Change request) {
        var available = state.getAvailablePlayers();
        var action = request.action();
        var old = action == Action.ADD ? null : find(available, request.outgoingId());
        var next = action == Action.REMOVE ? null : validate(state, request.player(), action == Action.EDIT ? old : null);
        updatePool(state, null, () -> {
            if (old != null) {
                state.getPlayerOverrides().remove(old.getId());
                available.remove(old);
            }
            if (next != null) {
                state.getPlayerOverrides().put(next.getId(), next);
                available.add(next.toBuilder().build());
            }
        });
        return switch (action) {
            case REMOVE -> "Removed " + old.getName() + " from this room.";
            case REPLACE -> "Replaced " + old.getName() + " with " + next.getName() + ".";
            default -> "Saved " + next.getName() + " in set " + next.getSetNumber() + ".";
        };
    }

    private String replaceSold(AuctionRoomState state, Change request) {
        Team team = state.getTeams().get(request.teamId());
        if (team == null) throw new IllegalArgumentException("Choose a team in this room.");
        Player old = find(team.getPlayers(), request.outgoingId());
        Player incoming = request.existingId() == null ? validate(state, request.player(), null)
                : find(Stream.concat(state.getAvailablePlayers().stream(), state.getUnsoldPlayers().stream()).toList(),
                       request.existingId());
        Player next = incoming.toBuilder().status(PlayerStatus.SOLD).soldPriceCr(old.getSoldPriceCr()).build();
        var change = new ReplacementEntity();
        change.setRoomCode(state.getRoomId());
        change.setTeamId(team.getId());
        change.setOutgoingId(old.getId());
        change.setOutgoingName(old.getName());
        change.setOutgoingCountry(old.getCountry());
        change.setIncomingId(next.getId());
        change.setChangedAt(Instant.now());
        updatePool(state, next.getId(), () -> {
            var purchase = purchases.findByTeamIdAndPlayerId(team.getId(), old.getId())
                    .orElseThrow(() -> new IllegalStateException("Ownership changed. Refresh the room."));
            purchase.setPlayerId(next.getId());
            // A replacement inherits the price, but starts its own trade history.
            purchase.setOriginalTeamId(null);
            purchase.setPlayerName(next.getName());
            purchase.setPlayerRole(next.getRole());
            purchase.setPlayerCountry(next.getCountry());
            purchase.setPlayerFranchise(next.getFranchise());
            replacements.save(change);
            trades.expirePending(state.getRoomId(), Set.of(old.getId()), change.getChangedAt());
            state.getAvailablePlayers().remove(incoming);
            state.getUnsoldPlayers().remove(incoming);
            state.getPlayerOverrides().remove(old.getId());
            state.getPlayerOverrides().put(next.getId(), next);
        });
        team.getPlayers().set(team.getPlayers().indexOf(old), next);
        return "Replaced " + old.getName() + " with " + next.getName() + " for " + team.getName() + ".";
    }

    // Only the pool and overrides are staged under the room lock. Publish the squad after commit.
    private void updatePool(AuctionRoomState state, String replacementId, Runnable edit) {
        var available = new ArrayList<>(state.getAvailablePlayers());
        var unsold = new ArrayList<>(state.getUnsoldPlayers());
        var overrides = new HashMap<>(state.getPlayerOverrides());
        try {
            transactions.executeWithoutResult(tx -> {
                edit.run();
                rooms.persistRoomState(state, replacementId);
            });
        } catch (RuntimeException error) {
            state.getAvailablePlayers().clear();
            state.getAvailablePlayers().addAll(available);
            state.getUnsoldPlayers().clear();
            state.getUnsoldPlayers().addAll(unsold);
            state.getPlayerOverrides().clear();
            state.getPlayerOverrides().putAll(overrides);
            throw error;
        }
    }

    private Player find(List<Player> players, String id) {
        return players.stream().filter(p -> p.getId().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Player unavailable. Check the current list."));
    }

    private Player validate(AuctionRoomState state, Player input, Player editing) {
        if (input == null) throw new IllegalArgumentException("Enter the new player details.");
        String id = editing == null ? clean(input.getId()) : editing.getId();
        if (id.isBlank()) id = UUID.randomUUID().toString();
        if (!id.matches("[A-Za-z0-9_-]{1,50}")) throw new IllegalArgumentException("Invalid player ID.");
        String name = clean(input.getName());
        if (name.isBlank() || clean(input.getRole()).isBlank()) throw new IllegalArgumentException("Enter a name and role.");
        Integer set = input.getSetNumber();
        if (set == null || set < 1 || !Double.isFinite(input.getBasePriceCr()) || input.getBasePriceCr() <= 0) {
            throw new IllegalArgumentException("Enter a positive set number and base price.");
        }
        String playerId = id;
        var pool = Stream.concat(state.getAvailablePlayers().stream(), state.getUnsoldPlayers().stream());
        var sold = state.getTeams().values().stream().flatMap(team -> team.getPlayers().stream());
        var all = Stream.concat(Stream.concat(pool, sold), Stream.ofNullable(state.getCurrentPlayer()));
        if (all.anyMatch(p -> p != editing && (playerId.equalsIgnoreCase(p.getId()) || name.equalsIgnoreCase(p.getName())))) {
            throw new IllegalArgumentException("That player ID or name already exists in this room.");
        }
        if (state.getAuctionStatus() == AuctionStatus.ENDED &&
                replacements.findByRoomCodeOrderByIdAsc(state.getRoomId()).stream()
                        .anyMatch(r -> playerId.equalsIgnoreCase(r.getOutgoingId()) || name.equalsIgnoreCase(r.getOutgoingName()))) {
            throw new IllegalArgumentException("That player was already replaced.");
        }
        String label = state.getAvailablePlayers().stream()
                .filter(p -> p != editing && set.equals(p.getSetNumber()))
                .map(Player::getSetContains).filter(Objects::nonNull).findFirst().orElse(clean(input.getSetContains()));
        return Player.builder().id(id).name(name).role(input.getRole().strip()).country(clean(input.getCountry()))
                .contractPriceCr(editing == null ? null : editing.getContractPriceCr())
                .season(editing == null ? null : editing.getSeason())
                .basePriceCr(input.getBasePriceCr()).status(PlayerStatus.AVAILABLE).setNumber(set).setId("set" + set)
                .setContains(label).franchise(clean(input.getFranchise())).capped(input.isCapped()).build();
    }

    private static String clean(String value) {
        String text = value == null ? "" : value.strip();
        if (text.length() > 100) throw new IllegalArgumentException("Use at most 100 characters per field.");
        return text;
    }
}
