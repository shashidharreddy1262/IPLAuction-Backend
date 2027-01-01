package com.ipl.backend_ipl_auction.persistence.repository;

import com.ipl.backend_ipl_auction.auction.model.League;
import com.ipl.backend_ipl_auction.persistence.entity.PlayerEntity;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;

import javax.sql.DataSource;
import java.util.Collection;
import java.util.List;

// The existing wpl_players table is read-only. Keep its rows outside the IPL JPA identity map.
public class LeagueCatalogImpl implements LeagueCatalog {
    private final JdbcClient jdbc;
    private static final BeanPropertyRowMapper<PlayerEntity> PLAYER = new BeanPropertyRowMapper<>(PlayerEntity.class);
    private static final String AVAILABLE = """
            from %1$s where status = 'AVAILABLE'
            and coalesce(season, 0) = (select coalesce(max(season), 0) from %1$s)
            """;

    public LeagueCatalogImpl(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public Availability availability(League league) {
        String table = switch (league) {
            case IPL -> "players";
            case WPL -> "wpl_players";
        };
        return jdbc.sql("select max(season), count(*) " + AVAILABLE.formatted(table))
                .query((rs, row) -> new Availability(league, rs.getObject(1, Integer.class), rs.getLong(2))).single();
    }

    @Override
    public List<PlayerEntity> wplPool() {
        return jdbc.sql("select * " + AVAILABLE.formatted("wpl_players") + " order by set_number, set_position, id")
                .query(PLAYER).list();
    }

    @Override
    public List<PlayerEntity> wplPlayers(Collection<String> ids) {
        if (ids.isEmpty()) return List.of();
        return jdbc.sql("select * from wpl_players where id in (:ids)")
                .param("ids", ids).query(PLAYER).list();
    }
}
