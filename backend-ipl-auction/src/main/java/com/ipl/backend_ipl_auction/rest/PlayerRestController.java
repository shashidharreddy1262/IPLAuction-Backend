package com.ipl.backend_ipl_auction.rest;

import com.ipl.backend_ipl_auction.auction.model.League;
import com.ipl.backend_ipl_auction.auction.model.Player;
import com.ipl.backend_ipl_auction.persistence.repository.LeagueCatalog.Availability;
import org.springframework.dao.DataAccessException;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import com.ipl.backend_ipl_auction.persistence.entity.PlayerEntity;
import com.ipl.backend_ipl_auction.persistence.repository.PlayerRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.List;

@RestController
@CrossOrigin(origins = "*")
@RequestMapping("/api/players")
@RequiredArgsConstructor
public class PlayerRestController {

    private final PlayerRepository playerRepository;

    @GetMapping("/leagues")
    public List<Availability> leagues() {
        return Arrays.stream(League.values()).map(league -> {
            try {
                return playerRepository.availability(league);
            } catch (DataAccessException unavailable) {
                // An installation without the WPL table can still host IPL auctions.
                return new Availability(league, null, 0);
            }
        }).toList();
    }

    @GetMapping
    public List<Player> getAvailablePlayers(@RequestParam(defaultValue = "IPL") League league) {
        try {
            return playerRepository.auctionPool(league).stream().map(this::toModel).toList();
        } catch (DataAccessException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Player catalog unavailable");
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
}

