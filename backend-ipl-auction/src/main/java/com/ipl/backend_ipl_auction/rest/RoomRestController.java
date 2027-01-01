package com.ipl.backend_ipl_auction.rest;

import com.ipl.backend_ipl_auction.auction.dto.AuctionStateDto;
import com.ipl.backend_ipl_auction.auction.dto.PlayerResultDto;
import com.ipl.backend_ipl_auction.auction.dto.RoomResultsDto;
import com.ipl.backend_ipl_auction.auction.dto.TeamResultDto.MissedPlayer;
import com.ipl.backend_ipl_auction.auction.dto.TeamResultDto;
import com.ipl.backend_ipl_auction.auction.service.AuctionRoomService;
import com.ipl.backend_ipl_auction.auction.service.SquadHistory;
import com.ipl.backend_ipl_auction.fantasy.MatchWeeks;
import com.ipl.backend_ipl_auction.persistence.entity.BidEntity;
import com.ipl.backend_ipl_auction.persistence.entity.RoomEntity;
import com.ipl.backend_ipl_auction.persistence.entity.TeamPlayerEntity;
import com.ipl.backend_ipl_auction.persistence.repository.BidRepository;
import com.ipl.backend_ipl_auction.persistence.repository.RoomRepository;
import com.ipl.backend_ipl_auction.persistence.repository.RoomStateRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.*;

@RestController
@CrossOrigin(origins = "*")
@RequestMapping("/api/rooms")
@RequiredArgsConstructor
public class RoomRestController {

    private final AuctionRoomService auctionRoomService;
    private final RoomRepository roomRepository;
    private final RoomStateRepository roomStates;
    private final BidRepository bids;
    private final SquadHistory history;

    @PostMapping
    public ResponseEntity<String> createRoom() {
        return ResponseEntity.status(401).body("Sign in with Google to create a room.");
    }

    /**
     * Returns the current auction state for the room. Same state for all clients (auctioneer and participants).
     * No caching so participants always get the latest state when polling.
     */
    @GetMapping("/{roomId}/state")
    public ResponseEntity<AuctionStateDto> getRoomState(@PathVariable String roomId) {
        return auctionRoomService.getRoom(roomId)
                .map(auctionRoomService::toDto)
                .map(dto -> ResponseEntity.ok()
                        .cacheControl(CacheControl.noStore().mustRevalidate())
                        .body(dto))
                .orElse(ResponseEntity.notFound().build());
    }

    @Transactional(readOnly = true)
    @GetMapping("/{roomId}/results")
    public ResponseEntity<RoomResultsDto> getRoomResults(@PathVariable String roomId) {
        RoomEntity room = roomRepository.findByRoomCode(roomId.toLowerCase(Locale.ROOT))
                .orElse(null);
        if (room == null) {
            return ResponseEntity.notFound().build();
        }

        double budget = room.getBudgetCrPerTeam() == null ? 120.0 : room.getBudgetCrPerTeam();
        var purchased = history.at(room, Instant.MIN);
        var state = roomStates.findByRoom_Id(room.getId()).orElse(null);
        var accepted = bids.findByRoomCodeOrderByIdAsc(room.getRoomCode());
        var squadIds = room.getTeams().stream().flatMap(team -> team.getPlayers().stream())
                .map(TeamPlayerEntity::getPlayerId).toList();
        var prices = auctionRoomService.squadBasePrices(room.getLeague(), squadIds, state, accepted);
        var missedByTeam = missedBids(accepted, purchased);
        var teamResults = room.getTeams().stream()
                .map(team -> {
                    var missed = missedByTeam.getOrDefault(team.getId(), List.of());
                    int bought = purchased.get(team.getId()).size();
                    var players = team.getPlayers().stream()
                            .map(player -> toPlayerResult(player, prices.get(player.getPlayerId())))
                            .toList();
                    return TeamResultDto.builder()
                            .id(team.getId())
                            .name(team.getName())
                            .purseRemainingCr(team.getPurseRemaining())
                            .amountSpentCr(budget - team.getPurseRemaining())
                            .players(players)
                            .playersBidFor(bought + missed.size())
                            .playersBought(bought)
                            .playersMissed(missed.size())
                            .missedPlayers(missed)
                            .build();
                })
                .toList();

        RoomResultsDto dto = RoomResultsDto.builder()
                .roomId(roomId)
                .league(room.getLeague())
                .auctionStatus(state == null ? null : state.getAuctionStatus())
                .weeks(MatchWeeks.forRoom(room))
                .teams(teamResults)
                .build();

        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dto);
    }

    private Map<Long, List<MissedPlayer>> missedBids(List<BidEntity> accepted, Map<Long, Set<String>> purchased) {
        // Keep each team's last (highest) accepted bid in order for each player.
        Map<String, LinkedHashMap<Long, BidEntity>> byPlayer = new LinkedHashMap<>();
        for (var bid : accepted) {
            byPlayer.computeIfAbsent(bid.getPlayerId(), key -> new LinkedHashMap<>())
                    .putLast(bid.getTeamId(), bid);
        }
        Map<Long, List<MissedPlayer>> result = new HashMap<>();
        for (var bidders : byPlayer.values()) {
            var last = bidders.lastEntry().getValue();
            boolean sold = purchased.getOrDefault(last.getTeamId(), Set.of()).contains(last.getPlayerId());
            if (sold) bidders.pollLastEntry();
            for (var bid : bidders.values()) {
                boolean runnerUp = sold && bid.getTeamId().equals(bidders.lastEntry().getKey());
                var missed = new MissedPlayer(bid.getPlayerId(), bid.getPlayerName(), bid.getAmountCr(),
                        sold ? last.getAmountCr() : null, runnerUp);
                result.computeIfAbsent(bid.getTeamId(), key -> new ArrayList<>()).add(missed);
            }
        }
        return result;
    }

    private PlayerResultDto toPlayerResult(TeamPlayerEntity e, Double basePriceCr) {
        return PlayerResultDto.builder()
                .id(e.getPlayerId())
                .name(e.getPlayerName())
                .role(e.getPlayerRole())
                .originalTeamId(e.getOriginalTeamId())
                .basePriceCr(basePriceCr)
                .soldPriceCr(e.getPrice())
                .build();
    }
}

