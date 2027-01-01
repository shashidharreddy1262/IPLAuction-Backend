package com.ipl.backend_ipl_auction.persistence.repository;

import com.ipl.backend_ipl_auction.auction.model.League;
import com.ipl.backend_ipl_auction.persistence.entity.PlayerEntity;

import java.util.Collection;
import java.util.List;

public interface LeagueCatalog {
    record Availability(League league, Integer season, long playerCount) {}

    Availability availability(League league);
    List<PlayerEntity> wplPool();
    List<PlayerEntity> wplPlayers(Collection<String> ids);
}
