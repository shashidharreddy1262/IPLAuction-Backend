package com.ipl.backend_ipl_auction.rest;

import com.ipl.backend_ipl_auction.auction.dto.AuctionStateDto;
import com.ipl.backend_ipl_auction.auction.dto.CreateRoomRequest;
import com.ipl.backend_ipl_auction.auction.dto.PlayerResultDto;
import com.ipl.backend_ipl_auction.auction.dto.RoomResultsDto;
import com.ipl.backend_ipl_auction.auction.dto.TeamResultDto.MissedPlayer;
import com.ipl.backend_ipl_auction.auction.dto.TeamResultDto;
import com.ipl.backend_ipl_auction.auction.service.AuctionRoomService;
import com.ipl.backend_ipl_auction.auction.service.SquadHistory;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.*;

@RestController
@CrossOrigin(origins = "*", exposedHeaders = "X-Auctioneer-Code")
@RequestMapping("/api/rooms")
@RequiredArgsConstructor
public class RoomRestController {

    private final AuctionRoomService auctionRoomService;
    private final RoomRepository roomRepository;
    private final RoomStateRepository roomStates;
    private final BidRepository bids;
    private final SquadHistory history;

    @PostMapping
    public ResponseEntity<String> createRoom(@RequestBody(required = false) CreateRoomRequest request) {
        var room = auctionRoomService.createRoom(request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("X-Auctioneer-Code", room.code()).body(room.roomId());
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
        Map<Long, Map<String, MissedPlayer>> missedByTeam = new HashMap<>();
        for (var bid : bids.findByRoomCodeOrderByIdAsc(room.getRoomCode())) {
            if (!purchased.get(bid.getTeamId()).contains(bid.getPlayerId())) {
                var missed = new MissedPlayer(bid.getPlayerId(), bid.getPlayerName(), bid.getAmountCr());
                missedByTeam.computeIfAbsent(bid.getTeamId(), key -> new LinkedHashMap<>())
                        .merge(bid.getPlayerId(), missed, (a, b) -> a.highestBidCr() >= b.highestBidCr() ? a : b);
            }
        }
        var teamResults = room.getTeams().stream()
                .map(team -> {
                    var missed = List.copyOf(missedByTeam.getOrDefault(team.getId(), Map.of()).values());
                    int bought = purchased.get(team.getId()).size();
                    var players = team.getPlayers().stream()
                            .map(this::toPlayerResult)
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
                .auctionStatus(roomStates.findByRoom_Id(room.getId()).map(state -> state.getAuctionStatus()).orElse(null))
                .teams(teamResults)
                .build();

        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dto);
    }

    private PlayerResultDto toPlayerResult(TeamPlayerEntity e) {
        return PlayerResultDto.builder()
                .id(e.getPlayerId())
                .name(e.getPlayerName())
                .role(e.getPlayerRole())
                .basePriceCr(null) // could be populated via PlayerRepository if needed
                .soldPriceCr(e.getPrice())
                .build();
    }
}

