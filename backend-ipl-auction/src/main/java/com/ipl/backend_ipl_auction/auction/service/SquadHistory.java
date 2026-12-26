package com.ipl.backend_ipl_auction.auction.service;

import com.ipl.backend_ipl_auction.persistence.entity.RoomEntity;
import com.ipl.backend_ipl_auction.persistence.entity.TradeOfferEntity.Status;
import com.ipl.backend_ipl_auction.persistence.repository.ReplacementRepository;
import com.ipl.backend_ipl_auction.persistence.repository.TradeOfferRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

@Service
@RequiredArgsConstructor
public class SquadHistory {
    private final TradeOfferRepository offers;
    private final ReplacementRepository replacements;

    private record Change(Instant at, Runnable undo) {}

    // Start with current ownership and undo only changes made after the requested instant.
    // Trades and injury replacements can be interleaved, even for the same player.
    public Map<Long, Set<String>> at(RoomEntity room, Instant when) {
        Map<Long, Set<String>> squads = new HashMap<>();
        for (var team : room.getTeams()) {
            var ids = new HashSet<String>();
            team.getPlayers().forEach(player -> ids.add(player.getPlayerId()));
            squads.put(team.getId(), ids);
        }
        List<Change> changes = new ArrayList<>();
        for (var offer : offers.findByRoomCodeAndStatus(room.getRoomCode(), Status.ACCEPTED)) {
            if (offer.getDecidedAt().isAfter(when)) {
                changes.add(new Change(offer.getDecidedAt(), () -> {
                    var sender = squads.get(offer.getSenderId());
                    var recipient = squads.get(offer.getRecipientId());
                    sender.remove(offer.getRequestedPlayerId());
                    sender.add(offer.getOfferedPlayerId());
                    recipient.remove(offer.getOfferedPlayerId());
                    recipient.add(offer.getRequestedPlayerId());
                }));
            }
        }
        for (var change : replacements.findByRoomCodeOrderByIdAsc(room.getRoomCode())) {
            if (change.getChangedAt().isAfter(when)) {
                changes.add(new Change(change.getChangedAt(), () -> {
                    var team = squads.get(change.getTeamId());
                    team.remove(change.getIncomingId());
                    team.add(change.getOutgoingId());
                }));
            }
        }
        changes.sort(Comparator.comparing(Change::at).reversed());
        changes.forEach(change -> change.undo().run());
        return squads;
    }
}
