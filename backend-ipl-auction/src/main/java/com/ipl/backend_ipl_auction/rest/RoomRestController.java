package com.ipl.backend_ipl_auction.rest;

import com.ipl.backend_ipl_auction.auction.dto.AuctionStateDto;
import com.ipl.backend_ipl_auction.auction.dto.CreateRoomRequest;
import com.ipl.backend_ipl_auction.auction.dto.PlayerResultDto;
import com.ipl.backend_ipl_auction.auction.dto.RoomResultsDto;
import com.ipl.backend_ipl_auction.auction.dto.TeamResultDto;
import com.ipl.backend_ipl_auction.auction.service.AuctionRoomService;
import com.ipl.backend_ipl_auction.persistence.entity.RoomEntity;
import com.ipl.backend_ipl_auction.persistence.entity.TeamPlayerEntity;
import com.ipl.backend_ipl_auction.persistence.repository.RoomRepository;
import com.ipl.backend_ipl_auction.persistence.repository.TeamPlayerRepository;
import com.ipl.backend_ipl_auction.persistence.repository.TeamRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@CrossOrigin(origins = "*")
@RequestMapping("/api/rooms")
@RequiredArgsConstructor
public class RoomRestController {

    private final AuctionRoomService auctionRoomService;
    private final RoomRepository roomRepository;
    private final TeamRepository teamRepository;
    private final TeamPlayerRepository teamPlayerRepository;

    @PostMapping
    public ResponseEntity<String> createRoom(@RequestBody(required = false) CreateRoomRequest request) {
        String roomId = auctionRoomService.createRoom(request);
        return ResponseEntity.ok(roomId);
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

    @GetMapping("/{roomId}/results")
    public ResponseEntity<RoomResultsDto> getRoomResults(@PathVariable String roomId) {
        RoomEntity room = roomRepository.findByRoomCode(roomId)
                .orElse(null);
        if (room == null) {
            return ResponseEntity.notFound().build();
        }

        var teamEntities = teamRepository.findAll().stream()
                .filter(t -> t.getRoom() != null && t.getRoom().getId().equals(room.getId()))
                .toList();

        var teamResults = teamEntities.stream()
                .map(team -> {
                    var players = teamPlayerRepository.findAll().stream()
                            .filter(p -> p.getTeam() != null && p.getTeam().getId().equals(team.getId()))
                            .map(this::toPlayerResult)
                            .toList();
                    return TeamResultDto.builder()
                            .id(team.getId())
                            .name(team.getName())
                            .purseRemainingCr(team.getPurseRemaining())
                            .players(players)
                            .build();
                })
                .toList();

        RoomResultsDto dto = RoomResultsDto.builder()
                .roomId(roomId)
                .teams(teamResults)
                .build();

        return ResponseEntity.ok(dto);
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

