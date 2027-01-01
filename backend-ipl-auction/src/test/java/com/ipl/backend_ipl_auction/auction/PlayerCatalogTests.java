package com.ipl.backend_ipl_auction.auction;

import com.ipl.backend_ipl_auction.auction.model.Player;
import com.ipl.backend_ipl_auction.auction.model.League;
import com.ipl.backend_ipl_auction.auction.model.PlayerStatus;
import com.ipl.backend_ipl_auction.auction.model.Role;
import com.ipl.backend_ipl_auction.auction.service.AuctionRoomService;
import com.ipl.backend_ipl_auction.persistence.entity.PlayerEntity;
import com.ipl.backend_ipl_auction.persistence.repository.*;
import com.ipl.backend_ipl_auction.rest.PlayerRestController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;

import static com.ipl.backend_ipl_auction.auction.RoomAccounts.*;
import static java.util.stream.Collectors.counting;
import static java.util.stream.Collectors.groupingBy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest(showSql = false, properties = {
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect", "spring.jpa.hibernate.ddl-auto=create-drop"
})
class PlayerCatalogTests {
    @Autowired DataSource dataSource;
    @Autowired PlayerRepository players;
    @Autowired RoomRepository rooms;
    @Autowired RoomStateRepository states;
    @Autowired TeamRepository teams;
    @Autowired TeamPlayerRepository purchases;
    @Autowired BidRepository bids;
    @Autowired TransactionTemplate transactions;

    private AuctionRoomService restart() {
        return new AuctionRoomService(players, rooms, states, teams, purchases, bids, transactions);
    }

    @Test
    void wplUsesItsOwnPoolEvenWithOverlappingIdsAndAfterRestart() {
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("create table if not exists wpl_players as select * from players where 1=0");
        var auction = restart();
        var request = roomRequest("League host");
        request.setLeague(League.WPL);
        long before = rooms.count();
        assertThatThrownBy(() -> auction.createRoom(request, account("League host"))).hasMessageContaining("No WPL players");
        assertThat(rooms.count()).isEqualTo(before);
        jdbc.update("""
                insert into players (id,name,base_price_cr,capped,status,season)
                values ('overlap-id','IPL player',2,true,'AVAILABLE',2042)
                """);
        jdbc.update("""
                insert into wpl_players (id,name,base_price_cr,capped,status,season,set_number,set_position)
                values ('overlap-id','Smriti Mandhana',0.5,true,'AVAILABLE',2027,1,2),
                       ('p2','Jemimah Rodrigues',0.5,false,'AVAILABLE',2027,1,1),
                       ('p3','Past season',1,false,'AVAILABLE',2026,1,1),
                       ('p4','Sold',1,false,'SOLD',2027,1,1)
                """);
        var controller = new PlayerRestController(players);
        assertThat(controller.leagues()).extracting("playerCount").containsExactly(1L, 2L);
        assertThat(controller.getAvailablePlayers(League.IPL)).extracting(Player::getName).containsExactly("IPL player");
        var id = auction.createRoom(request, account("League host")).roomId();
        var state = auction.toDto(auction.requireRoom(id));
        assertThat(state.getLeague()).isEqualTo(League.WPL);
        assertThat(state.getMinPlayersPerTeam()).isEqualTo(8);
        assertThat(state.getAvailablePlayers()).extracting(Player::getName)
                .containsExactly("Jemimah Rodrigues", "Smriti Mandhana");
        assertThat(state.getAvailablePlayers().getLast().getBasePriceCr()).isEqualTo(0.5);
        jdbc.update("update wpl_players set season=2028 where id='p3'");
        var restored = restart().requireRoom(id);
        assertThat(restored.getLeague()).isEqualTo(League.WPL);
        assertThat(restored.getAvailablePlayers()).containsExactlyElementsOf(state.getAvailablePlayers());
        assertThat(auction.squadBasePrices(League.WPL, List.of("overlap-id"), null, List.of())).containsEntry("overlap-id", 0.5);
        assertThat(rooms.findAccountRooms(account("League host").subject()).getFirst().getLeague()).isEqualTo(League.WPL);
    }

    @Test
    void pausedAuctionMustStillRestoreItsEntirePool() {
        var player = new PlayerEntity();
        player.setId("missing");
        player.setName("Missing");
        player.setStatus(PlayerStatus.AVAILABLE);
        player.setBasePriceCr(1);
        players.saveAndFlush(player);
        var auction = restart();
        var created = create(auction, "Host");
        var room = created.roomId();
        join(auction, room, "host", "Host", Role.AUCTIONEER);
        join(auction, room, "a", "Bunty", Role.PARTICIPANT);
        auction.startAuction(room, "host", new AuctionRoomService.SquadLimits(1, 2));
        auction.pauseAuction(room, "host");
        players.deleteById("missing");
        players.flush();

        assertThatThrownBy(() -> restart().requireRoom(room)).hasMessageContaining("missing from the catalog");
    }

    @Test
    void importOnlyChangesThePoolForNewRooms() {
        var legacy = new PlayerEntity();
        legacy.setId("legacy-id");
        legacy.setName("Existing player");
        legacy.setStatus(PlayerStatus.AVAILABLE);
        legacy.setBasePriceCr(2);
        players.saveAndFlush(legacy);
        var oldRoom = create(restart(), "Host");
        new ResourceDatabasePopulator(new ClassPathResource("db/ipl-2027-players.sql")).execute(dataSource);
        List<Player> pool = new PlayerRestController(players).getAvailablePlayers(League.IPL);
        assertThat(pool).hasSize(249);
        assertThat(pool).extracting(Player::getName).doesNotHaveDuplicates().doesNotContain("Existing player");
        assertThat(pool).extracting(Player::getId).doesNotHaveDuplicates();
        assertThat(pool).allSatisfy(p -> {
            assertThat(p.getSeason()).isEqualTo(2027);
            assertThat(p.getSetId()).isEqualTo("set" + p.getSetNumber());
            assertThat(p.getCountry()).isNotBlank();
            assertThat(p.getBasePriceCr()).isPositive().isLessThanOrEqualTo(p.getContractPriceCr().doubleValue());
        });
        var grouped = pool.stream().collect(groupingBy(Player::getSetNumber));
        assertThat(grouped).hasSize(25);
        for (int set = 1; set <= 25; set++) {
            var members = grouped.get(set);
            assertThat(members).hasSize(set == 25 ? 9 : 10);
            assertThat(members).extracting(Player::getSetContains).containsOnly(members.getFirst().getSetContains());
            if (set <= 3) assertThat(members.getFirst().getSetContains()).startsWith("Marquee");
        }
        assertThat(grouped.get(4)).extracting(Player::getRole).containsOnly("Wicket Keeper");
        assertThat(grouped.get(6)).allMatch(p -> "All-Rounder".equals(p.getRole()) && !"India".equals(p.getCountry()));
        assertThat(pool.stream().collect(groupingBy(Player::getFranchise, counting()))).isEqualTo(Map.of(
                "MI", 24L, "CSK", 25L, "GT", 25L, "RCB", 25L, "PBKS", 25L, "SRH", 25L,
                "LSG", 25L, "KKR", 25L, "RR", 25L, "DC", 25L));
        assertThat(pool.stream().filter(p -> !"India".equals(p.getCountry()))).hasSize(73);
        assertThat(pool.getFirst().getName()).isEqualTo("Virat Kohli");
        assertThat(pool.getFirst().getContractPriceCr()).isEqualByComparingTo("21");
        assertThat(pool.getFirst().getBasePriceCr()).isEqualTo(2);
        var newRoom = create(restart(), "Host");
        var restored = restart();
        assertThat(restored.requireRoom(newRoom.roomId()).getAvailablePlayers()).containsExactlyElementsOf(pool);
        assertThat(restored.requireRoom(oldRoom.roomId()).getAvailablePlayers())
                .extracting(Player::getId).contains("legacy-id").doesNotContain("ipl27-virat-kohli");
    }
}
