package com.ipl.backend_ipl_auction.auction.service;

import com.ipl.backend_ipl_auction.auction.model.*;
import com.ipl.backend_ipl_auction.persistence.entity.TeamPlayerEntity;
import com.ipl.backend_ipl_auction.persistence.entity.TradeOfferEntity;
import com.ipl.backend_ipl_auction.persistence.entity.TradeOfferEntity.Status;
import com.ipl.backend_ipl_auction.persistence.repository.TeamPlayerRepository;
import com.ipl.backend_ipl_auction.persistence.repository.TradeOfferRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;

@Service
@Slf4j
@RequiredArgsConstructor
public class TradeService {
    private final AuctionRoomService rooms;
    private final TradeOfferRepository offers;
    private final TeamPlayerRepository purchases;
    private final TransactionTemplate transactions;
    private final TradeWindows windows;
    private final ApplicationEventPublisher events;

    public record Proposal(Long recipientId, List<String> offeredPlayerIds, List<String> requestedPlayerIds) {}
    public enum Action { ACCEPT, DECLINE, WITHDRAW, APPROVE, REJECT }
    public record Decision(Long offerId, Action action) {}
    public record Changed(String room, boolean squadsChanged) {}
    public record Board(TradeWindows.Window window, int eligible, int required, List<Offer> offers) {}
    public record Offer(Long id, Long senderId, Long recipientId, List<String> offeredPlayerIds,
                        List<String> requestedPlayerIds, Status status, Instant deadline, boolean voting,
                        int approvals, int rejections, int automaticApprovals, Boolean myVote) {}

    private record Seat(AuctionRoomState state, Long team, Instant now) {
        String room() { return state.getRoomId(); }
        Long participant() {
            if (team == null) throw new IllegalStateException("Rejoin as a participant to trade.");
            return team;
        }
    }

    // Resolve both owners and voters from their authenticated socket, never from the payload.
    private <T> T withSeat(String room, String session, Function<Seat, T> operation) {
        var state = rooms.requireRoom(room);
        state.getLock().lock();
        try {
            if (state.getAuctionStatus() != AuctionStatus.ENDED) {
                throw new IllegalStateException("Trading opens after the auction ends.");
            }
            Long actor = state.getTeamSessions().entrySet().stream()
                    .filter(entry -> entry.getValue().equals(session))
                    .map(Map.Entry::getKey).findFirst().orElse(null);
            if (actor == null) rooms.ensureAuctioneer(state, session);
            var now = windows.now();
            settleDue(state, now);
            return operation.apply(new Seat(state, actor, now));
        } finally {
            state.getLock().unlock();
        }
    }

    public void scheduleTrading(String room, String session, TradeWindows.Schedule schedule) {
        withSeat(room, session, seat -> {
            rooms.ensureAuctioneer(seat.state(), session);
            transactions.executeWithoutResult(tx -> windows.configure(seat.room(), schedule, seat.now()));
            events.publishEvent(new Changed(seat.room(), false));
            return null;
        });
    }

    public void openMidseason(String room, String session) {
        withSeat(room, session, seat -> {
            rooms.ensureAuctioneer(seat.state(), session);
            transactions.executeWithoutResult(tx -> windows.confirmFinish(seat.room(), seat.now()));
            events.publishEvent(new Changed(seat.room(), false));
            return null;
        });
    }

    public Board list(String room, String session) {
        return withSeat(room, session, seat -> {
            int eligible = Math.max(0, seat.state().getTeams().size() - 2);
            var visible = offers.findByRoomCodeOrderByIdDesc(seat.room()).stream()
                    .filter(t -> t.getVotes() != null || owner(t, seat.team()))
                    .map(t -> view(t, seat.team())).toList();
            return new Board(windows.current(seat.room(), seat.now()), eligible, majority(eligible), visible);
        });
    }

    private static Offer view(TradeOfferEntity t, Long actor) {
        Map<String, Boolean> votes = t.getVotes() == null ? Map.of() : t.getVotes();
        int yes = Collections.frequency(votes.values(), true);
        int automatic = Objects.requireNonNullElse(t.getAutomaticApprovals(), 0);
        return new Offer(t.getId(), t.getSenderId(), t.getRecipientId(), t.offered(), t.requested(), t.getStatus(),
                t.getDeadline(), t.getVotes() != null, yes + automatic, votes.size() - yes,
                automatic, votes.get(String.valueOf(actor)));
    }

    public Long propose(String room, String session, Proposal proposal) {
        return withSeat(room, session, seat -> {
            Long actor = seat.participant();
            var window = windows.current(seat.room(), seat.now());
            window.requireOpen();
            Long other = proposal.recipientId();
            if (actor.equals(other) || !seat.state().getTeams().containsKey(other)) {
                throw new IllegalArgumentException("Choose another team in this room.");
            }
            var give = checkedIds(proposal.offeredPlayerIds());
            var get = checkedIds(proposal.requestedPlayerIds());
            var offer = new TradeOfferEntity();
            offer.setRoomCode(seat.room());
            offer.setSenderId(actor);
            offer.setRecipientId(other);
            offer.setOfferedPlayerId(give.getFirst());
            offer.setRequestedPlayerId(get.getFirst());
            offer.setOfferedPlayerIds(give);
            offer.setRequestedPlayerIds(get);
            offer.setCreatedAt(seat.now());
            offer.setDeadline(window.closesAt());
            if (plan(seat.state(), offer) == null) {
                throw new IllegalArgumentException("Check both squads, ownership and squad size limits.");
            }
            var ids = involved(offer);
            for (var existing : offers.findByRoomCodeAndStatus(seat.room(), Status.PENDING)) {
                if (involved(existing).equals(ids)) {
                    throw new IllegalStateException("This trade already has a pending offer.");
                }
            }
            var saved = offers.save(offer);
            events.publishEvent(new Changed(seat.room(), false));
            return saved.getId();
        });
    }

    private static List<String> checkedIds(List<String> ids) {
        if (ids == null || ids.isEmpty() || ids.stream().anyMatch(id -> id == null || id.isBlank())
                || new HashSet<>(ids).size() != ids.size()) {
            throw new IllegalArgumentException("Choose distinct players on both sides.");
        }
        return List.copyOf(ids);
    }

    private static boolean owner(TradeOfferEntity offer, Long actor) {
        return offer.getSenderId().equals(actor) || offer.getRecipientId().equals(actor);
    }

    public void decide(String room, String session, Decision decision) {
        if (decision.offerId() == null || decision.action() == null) {
            throw new IllegalArgumentException("Choose an offer and an action.");
        }
        withSeat(room, session, seat -> {
            var actor = seat.participant();
            var swap = transactions.execute(tx -> {
                var offer = offers.findByRoomCodeAndId(seat.room(), decision.offerId())
                        .orElseThrow(() -> new IllegalArgumentException("Offer not found in this room."));
                if (offer.getStatus() != Status.PENDING) throw new IllegalStateException("This offer is closed.");
                var action = decision.action();
                if (offer.getVotes() == null) {
                    windows.current(seat.room(), seat.now()).requireOpen();
                    var allowed = action == Action.WITHDRAW ? offer.getSenderId() : offer.getRecipientId();
                    if (!actor.equals(allowed) || action == Action.APPROVE || action == Action.REJECT) {
                        throw new IllegalStateException("You cannot make that decision.");
                    }
                    if (action != Action.ACCEPT) {
                        close(offer, action == Action.DECLINE ? Status.DECLINED : Status.WITHDRAWN, seat.now());
                        return null;
                    }
                    offer.setVotes(new HashMap<>());
                    offer.setDeadline(seat.now().plus(Duration.ofHours(6)));
                } else {
                    if (owner(offer, actor) || (action != Action.APPROVE && action != Action.REJECT)) {
                        throw new IllegalStateException("Only other teams can vote on this trade.");
                    }
                    var votes = new HashMap<>(offer.getVotes());
                    if (votes.putIfAbsent(actor.toString(), action == Action.APPROVE) != null) {
                        throw new IllegalStateException("Your vote has already been counted.");
                    }
                    offer.setVotes(votes);
                }
                return resolve(seat.state(), offer, seat.now());
            });
            if (swap != null) swap.apply();
            events.publishEvent(new Changed(seat.room(), swap != null));
            return null;
        });
    }

    private static int majority(int eligible) {
        return eligible == 0 ? 0 : eligible / 2 + 1;
    }

    private Swap resolve(AuctionRoomState state, TradeOfferEntity offer, Instant now) {
        int eligible = state.getTeams().size() - 2;
        int required = majority(eligible);
        var votes = offer.getVotes();
        int yes = Collections.frequency(votes.values(), true);
        if (!now.isBefore(offer.getDeadline())) {
            offer.setAutomaticApprovals(eligible - votes.size());
            yes += offer.getAutomaticApprovals();
        } else if (yes < required && yes + eligible - votes.size() >= required) {
            return null;
        }
        if (yes < required) {
            close(offer, Status.DECLINED, now);
            return null;
        }
        var swap = plan(state, offer);
        if (swap == null) {
            close(offer, Status.EXPIRED, now);
            return null;
        }
        close(offer, Status.ACCEPTED, now);
        var sent = purchasesOf(swap.sender(), swap.offered());
        var received = purchasesOf(swap.recipient(), swap.requested());
        var sender = sent.getFirst().getTeam();
        var recipient = received.getFirst().getTeam();
        sent.forEach(p -> p.setTeam(recipient));
        received.forEach(p -> p.setTeam(sender));
        expirePending(state.getRoomId(), involved(offer), now);
        return swap;
    }

    private static void close(TradeOfferEntity offer, Status status, Instant at) {
        offer.setStatus(status);
        offer.setDecidedAt(at);
    }

    private record Swap(Team sender, List<Player> offered, Team recipient, List<Player> requested) {
        void apply() {
            sender.getPlayers().removeAll(offered);
            recipient.getPlayers().removeAll(requested);
            sender.getPlayers().addAll(requested);
            recipient.getPlayers().addAll(offered);
        }
    }

    // Check again at settlement since other deals can change either team's size in the meantime.
    private Swap plan(AuctionRoomState state, TradeOfferEntity offer) {
        Team sender = state.getTeams().get(offer.getSenderId());
        Team recipient = state.getTeams().get(offer.getRecipientId());
        var give = sender.getPlayers().stream().filter(p -> offer.offered().contains(p.getId())).toList();
        var get = recipient.getPlayers().stream().filter(p -> offer.requested().contains(p.getId())).toList();
        int delta = get.size() - give.size();
        if (give.size() != offer.offered().size() || get.size() != offer.requested().size()
                || !fits(sender, delta, state.getMinPlayersPerTeam())
                || !fits(recipient, -delta, state.getMinPlayersPerTeam())) return null;
        return new Swap(sender, give, recipient, get);
    }

    private static boolean fits(Team team, int delta, int min) {
        int size = team.getPlayers().size() + delta;
        return size >= min && size <= team.getMaxPlayers();
    }

    private List<TeamPlayerEntity> purchasesOf(Team team, List<Player> players) {
        return players.stream().map(player -> {
            var purchase = purchases.findByTeamIdAndPlayerId(team.getId(), player.getId())
                    .orElseThrow(() -> new IllegalStateException("Ownership changed. Please refresh the room."));
            if (purchase.getOriginalTeamId() == null) purchase.setOriginalTeamId(team.getId());
            return purchase;
        }).toList();
    }

    private static Set<String> involved(TradeOfferEntity offer) {
        var ids = new HashSet<>(offer.offered());
        ids.addAll(offer.requested());
        return ids;
    }

    void expirePending(String roomId, Set<String> playerIds, Instant at) {
        for (var pending : offers.findByRoomCodeAndStatus(roomId, Status.PENDING)) {
            if (!Collections.disjoint(involved(pending), playerIds)) close(pending, Status.EXPIRED, at);
        }
    }

    @Scheduled(fixedDelay = 30000)
    public void settleExpired() {
        for (String room : offers.dueRooms(Status.PENDING, windows.now())) {
            try {
                var state = rooms.requireRoom(room);
                state.getLock().lock();
                try {
                    settleDue(state, windows.now());
                } finally {
                    state.getLock().unlock();
                }
            } catch (RuntimeException error) {
                log.error("Could not settle trades in room {}", room, error);
            }
        }
    }

    void settleDue(AuctionRoomState state) {
        settleDue(state, windows.now());
    }

    // Process in deadline order even after downtime. Publish each swap only after its transaction commits.
    private void settleDue(AuctionRoomState state, Instant now) {
        String room = state.getRoomId();
        for (var due : offers.due(room, Status.PENDING, now)) {
            var swap = transactions.execute(tx -> {
                var offer = offers.findByRoomCodeAndId(room, due.getId()).orElseThrow();
                if (offer.getStatus() != Status.PENDING) return null;
                if (offer.getVotes() == null) {
                    // An offer predating the upgrade can finish in the first window only.
                    if (offer.getDeadline() == null) {
                        var window = windows.current(room, now);
                        if (window.phase() == TradeWindows.Phase.PRE_SEASON) {
                            offer.setDeadline(window.closesAt());
                            return null;
                        }
                    }
                    close(offer, Status.EXPIRED, Objects.requireNonNullElse(offer.getDeadline(), now));
                    return null;
                }
                return resolve(state, offer, offer.getDeadline());
            });
            if (swap != null) swap.apply();
            events.publishEvent(new Changed(room, swap != null));
        }
    }
}
