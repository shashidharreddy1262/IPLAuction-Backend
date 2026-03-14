package com.ipl.backend_ipl_auction.rest;

import com.ipl.backend_ipl_auction.auction.model.Player;
import com.ipl.backend_ipl_auction.auction.model.PlayerStatus;
import com.ipl.backend_ipl_auction.persistence.entity.PlayerEntity;
import com.ipl.backend_ipl_auction.persistence.repository.PlayerRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@CrossOrigin(origins = "*")
@RequestMapping("/api/players")
@RequiredArgsConstructor
public class PlayerRestController {

    private final PlayerRepository playerRepository;

    @GetMapping
    public List<Player> getAvailablePlayers() {
        System.out.println("Entered to fetch players");
        List<PlayerEntity> entities = playerRepository.findByStatus(PlayerStatus.AVAILABLE);
        return entities.stream().map(this::toModel).toList();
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
}

