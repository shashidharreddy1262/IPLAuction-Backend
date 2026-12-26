package com.ipl.backend_ipl_auction.auction.service;

import com.ipl.backend_ipl_auction.auction.model.*;
import com.ipl.backend_ipl_auction.persistence.entity.TeamPlayerEntity;
import com.ipl.backend_ipl_auction.persistence.entity.TradeOfferEntity;
import com.ipl.backend_ipl_auction.persistence.entity.TradeOfferEntity.Status;
import com.ipl.backend_ipl_auction.persistence.repository.TeamPlayerRepository;
import com.ipl.backend_ipl_auction.persistence.repository.TradeOfferRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;

@Service
@RequiredArgsConstructor
public class TradeService {
    private final AuctionRoomService rooms;
    private final TradeOfferRepository offers;
    private final TeamPlayerRepository purchases;
    private final TransactionTemplate transactions;

    public record Proposal(Long recipientId, String offeredPlayerId, String requestedPlayerId) {}
    public enum Action { ACCEPT, DECLINE, WITHDRAW }
    public record Decision(Long offerId, Action action) {}

    // The socket identifies the acting team. Never trust a client-provided sender.
    private <T> T withSeat(String room, String session, BiFunction<AuctionRoomState, Long, T> operation) {
        var state = rooms.requireRoom(room);
        state.getLock().lock();
        try {
            if (state.getAuctionStatus() != AuctionStatus.ENDED) {
                throw new IllegalStateException("Trading opens after the auction ends.");
            }
            Long actor = state.getTeamSessions().entrySet().stream()
                    .filter(entry -> entry.getValue().equals(session))
                    .map(entry -> entry.getKey()).findFirst()
                    .orElseThrow(() -> new IllegalStateException("Rejoin as a participant to trade."));
            return operation.apply(state, actor);
        } finally {
            state.getLock().unlock();
        }
    }

    public List<TradeOfferEntity> list(String room, String session) {
        return withSeat(room, session, (state, actor) -> offers.forTeam(state.getRoomId(), actor));
    }

    public Long propose(String room, String session, Proposal proposal) {
        return withSeat(room, session, (state, actor) -> {
            Long other = proposal.recipientId();
            if (actor.equals(other) || !state.getTeams().containsKey(other)) {
                throw new IllegalArgumentException("Choose another team in this room.");
            }
            String give = proposal.offeredPlayerId();
            String get = proposal.requestedPlayerId();
            owned(state.getTeams().get(actor), give);
            owned(state.getTeams().get(other), get);
            for (var existing : offers.findByRoomCodeAndStatus(state.getRoomId(), Status.PENDING)) {
                if (involves(existing, give) && involves(existing, get)) {
                    throw new IllegalStateException("This swap already has a pending offer.");
                }
            }
            var offer = new TradeOfferEntity();
            offer.setRoomCode(state.getRoomId());
            offer.setSenderId(actor);
            offer.setRecipientId(other);
            offer.setOfferedPlayerId(give);
            offer.setRequestedPlayerId(get);
            return offers.save(offer).getId();
        });
    }

    public void decide(String room, String session, Decision decision) {
        if (decision.offerId() == null || decision.action() == null) {
            throw new IllegalArgumentException("Choose an offer and an action.");
        }
        withSeat(room, session, (state, actor) -> {
            // Keep the room locked through commit. Never expose a half-applied swap to the UI.
            var swap = transactions.execute(tx -> {
                var offer = offers.findByRoomCodeAndId(state.getRoomId(), decision.offerId())
                        .orElseThrow(() -> new IllegalArgumentException("Offer not found in this room."));
                Long allowed = decision.action() == Action.WITHDRAW ? offer.getSenderId() : offer.getRecipientId();
                if (!actor.equals(allowed)) throw new IllegalStateException("You cannot make that decision.");
                if (offer.getStatus() != Status.PENDING) throw new IllegalStateException("This offer is closed.");

                offer.setDecidedAt(Instant.now());
                offer.setStatus(switch (decision.action()) {
                    case ACCEPT -> Status.ACCEPTED;
                    case DECLINE -> Status.DECLINED;
                    case WITHDRAW -> Status.WITHDRAWN;
                });
                if (decision.action() != Action.ACCEPT) return null;
                return exchange(state, offer);
            });
            if (swap != null) swap.apply();
            return null;
        });
    }

    private record Swap(Team sender, Player offered, Team recipient, Player requested) {
        void apply() {
            sender.getPlayers().set(sender.getPlayers().indexOf(offered), requested);
            recipient.getPlayers().set(recipient.getPlayers().indexOf(requested), offered);
        }
    }

    private Swap exchange(AuctionRoomState state, TradeOfferEntity offer) {
        Team sender = state.getTeams().get(offer.getSenderId());
        Team recipient = state.getTeams().get(offer.getRecipientId());
        Player give = owned(sender, offer.getOfferedPlayerId());
        Player get = owned(recipient, offer.getRequestedPlayerId());
        var first = purchase(sender, give);
        var second = purchase(recipient, get);
        var original = first.getTeam();
        if (first.getOriginalTeamId() == null) first.setOriginalTeamId(sender.getId());
        if (second.getOriginalTeamId() == null) second.setOriginalTeamId(recipient.getId());
        first.setTeam(second.getTeam());
        second.setTeam(original);
        expirePending(state.getRoomId(), Set.of(give.getId(), get.getId()), offer.getDecidedAt());
        return new Swap(sender, give, recipient, get);
    }

    void expirePending(String roomId, Set<String> playerIds, Instant at) {
        for (var pending : offers.findByRoomCodeAndStatus(roomId, Status.PENDING)) {
            if (playerIds.stream().anyMatch(id -> involves(pending, id))) {
                pending.setStatus(Status.EXPIRED);
                pending.setDecidedAt(at);
            }
        }
    }

    private static boolean involves(TradeOfferEntity offer, String playerId) {
        return playerId.equals(offer.getOfferedPlayerId()) || playerId.equals(offer.getRequestedPlayerId());
    }

    private static Player owned(Team team, String playerId) {
        return team.getPlayers().stream().filter(player -> player.getId().equals(playerId))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Check the current squads and choose again."));
    }

    private TeamPlayerEntity purchase(Team team, Player player) {
        return purchases.findByTeamIdAndPlayerId(team.getId(), player.getId())
                .orElseThrow(() -> new IllegalStateException("Ownership changed. Please refresh the room."));
    }
}
