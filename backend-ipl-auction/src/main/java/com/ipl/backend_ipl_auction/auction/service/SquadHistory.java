package com.ipl.backend_ipl_auction.auction.service;

import com.ipl.backend_ipl_auction.persistence.entity.RoomEntity;
import com.ipl.backend_ipl_auction.persistence.entity.ReplacementEntity;
import com.ipl.backend_ipl_auction.persistence.entity.TradeOfferEntity;
import com.ipl.backend_ipl_auction.persistence.entity.TradeOfferEntity.Status;
import com.ipl.backend_ipl_auction.persistence.repository.ReplacementRepository;
import com.ipl.backend_ipl_auction.persistence.repository.TradeOfferRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;
import java.util.function.Function;

@Service
@RequiredArgsConstructor
public class SquadHistory {
    private final TradeOfferRepository offers;
    private final ReplacementRepository replacements;

    private record Change(Instant at, Runnable undo) {}

    public record Snapshot(Map<Long, Set<String>> squads, Map<String, String> countries, Map<String, Double> prices) {}

    public Map<Long, Set<String>> at(RoomEntity room, Instant when) {
        return snapshotAt(room, when).squads();
    }

    public Snapshot snapshotAt(RoomEntity room, Instant when) {
        return timeline(room).apply(when);
    }

    // Fetch changes once per room, even if a season contains many matches.
    public Function<Instant, Snapshot> timeline(RoomEntity room) {
        var trades = offers.findByRoomCodeAndStatus(room.getRoomCode(), Status.ACCEPTED);
        var changes = replacements.findByRoomCodeOrderByIdAsc(room.getRoomCode());
        return when -> snapshot(room, when, trades, changes);
    }

    // Undo changes in reverse order. A replacement inherits the original purchase price.
    private Snapshot snapshot(RoomEntity room, Instant when,
                              List<TradeOfferEntity> trades, List<ReplacementEntity> replacements) {
        Map<Long, Set<String>> squads = new HashMap<>();
        Map<String, String> countries = new HashMap<>();
        Map<String, Double> prices = new HashMap<>();
        for (var team : room.getTeams()) {
            var ids = new HashSet<String>();
            team.getPlayers().forEach(player -> {
                ids.add(player.getPlayerId());
                prices.put(player.getPlayerId(), player.getPrice());
                if (player.getPlayerCountry() != null) countries.put(player.getPlayerId(), player.getPlayerCountry());
            });
            squads.put(team.getId(), ids);
        }
        List<Change> changes = new ArrayList<>();
        for (var offer : trades) {
            if (offer.getDecidedAt().isAfter(when)) {
                changes.add(new Change(offer.getDecidedAt(), () -> {
                    var sender = squads.get(offer.getSenderId());
                    var recipient = squads.get(offer.getRecipientId());
                    sender.removeAll(offer.requested());
                    sender.addAll(offer.offered());
                    recipient.removeAll(offer.offered());
                    recipient.addAll(offer.requested());
                }));
            }
        }
        for (var change : replacements) {
            if (change.getChangedAt().isAfter(when)) {
                changes.add(new Change(change.getChangedAt(), () -> {
                    var team = squads.get(change.getTeamId());
                    team.remove(change.getIncomingId());
                    team.add(change.getOutgoingId());
                    prices.put(change.getOutgoingId(), prices.remove(change.getIncomingId()));
                    countries.remove(change.getIncomingId());
                    if (change.getOutgoingCountry() != null) {
                        countries.put(change.getOutgoingId(), change.getOutgoingCountry());
                    }
                }));
            }
        }
        changes.sort(Comparator.comparing(Change::at).reversed());
        changes.forEach(change -> change.undo().run());
        return new Snapshot(squads, countries, prices);
    }
}
