package com.ipl.backend_ipl_auction.persistence.repository;

import com.ipl.backend_ipl_auction.auction.model.League;
import com.ipl.backend_ipl_auction.persistence.entity.PlayerEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;

public interface PlayerRepository extends JpaRepository<PlayerEntity, String>, LeagueCatalog {

    default List<PlayerEntity> auctionPool(League league) {
        return league == League.WPL ? wplPool() : findAuctionPool();
    }

    default List<PlayerEntity> playersById(League league, Collection<String> ids) {
        return league == League.WPL ? wplPlayers(ids) : findAllById(ids);
    }

    // New rooms use the latest imported season. Old rooms restore their exact IDs via findAllById.
    @Query("""
            select p from PlayerEntity p
            where p.status = com.ipl.backend_ipl_auction.auction.model.PlayerStatus.AVAILABLE
              and coalesce(p.season, 0) = (select coalesce(max(c.season), 0) from PlayerEntity c)
            order by p.setNumber, p.setPosition, p.id
            """)
    List<PlayerEntity> findAuctionPool();
}

