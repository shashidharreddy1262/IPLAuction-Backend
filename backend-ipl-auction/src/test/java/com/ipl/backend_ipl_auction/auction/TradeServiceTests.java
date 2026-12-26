package com.ipl.backend_ipl_auction.auction;

import com.ipl.backend_ipl_auction.auction.model.PlayerStatus;
import com.ipl.backend_ipl_auction.auction.model.Role;
import com.ipl.backend_ipl_auction.auction.service.AuctionRoomService;
import com.ipl.backend_ipl_auction.auction.service.TradeService;
import com.ipl.backend_ipl_auction.auction.service.TradeService.*;
import com.ipl.backend_ipl_auction.persistence.entity.PlayerEntity;
import com.ipl.backend_ipl_auction.persistence.entity.TradeOfferEntity;
import com.ipl.backend_ipl_auction.persistence.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import static com.ipl.backend_ipl_auction.persistence.entity.TradeOfferEntity.Status.*;
import static org.assertj.core.api.Assertions.*;

@DataJpaTest(showSql = false, properties = {
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect", "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class TradeServiceTests {
    @Autowired BidRepository bids;
    @Autowired PlayerRepository players;
    @Autowired RoomRepository rooms;
    @Autowired RoomStateRepository states;
    @Autowired TeamRepository teams;
    @Autowired TeamPlayerRepository purchases;
    @Autowired TradeOfferRepository offers;
    @Autowired PlatformTransactionManager manager;
    private AuctionRoomService auction;
    private TradeService trades;
    private String room;
    private AuctionRoomService.JoinResult bunty;
    private AuctionRoomService.JoinResult shunis;
    private Proposal proposal;

    private void restart() {
        auction = new AuctionRoomService(players, rooms, states, teams, purchases, bids, new TransactionTemplate(manager));
        trades = new TradeService(auction, offers, purchases, new TransactionTemplate(manager));
    }

    @BeforeEach
    void setup() {
        restart();
        addPlayer("head", 2);
        addPlayer("rao", 0.5);
        addPlayer("henry", 1);
        var created = auction.createRoom(null);
        room = created.roomId();
        auction.registerTeam(room, "host", "Host", Role.AUCTIONEER, created.code());
        bunty = auction.registerTeam(room, "a", "Bunty", Role.PARTICIPANT, null);
        shunis = auction.registerTeam(room, "b", "Shunis", Role.PARTICIPANT, null);
        var third = auction.registerTeam(room, "c", "Third", Role.PARTICIPANT, null);
        auction.startAuction(room, "host");
        buy("a", bunty.teamId(), "head", 2);
        buy("b", shunis.teamId(), "rao", 0.5);
        buy("c", third.teamId(), "henry", 1);
        proposal = new Proposal(shunis.teamId(), "head", "rao");
    }

    private void addPlayer(String id, double price) {
        var player = new PlayerEntity();
        player.setId(id);
        player.setName(id);
        player.setBasePriceCr(price);
        player.setStatus(PlayerStatus.AVAILABLE);
        players.save(player);
    }

    private void buy(String session, Long team, String id, double price) {
        auction.selectNextPlayer(room, "host", id);
        assertThat(auction.placeBid(room, session, team, id, price).accepted()).isTrue();
        auction.markPlayerSold(room, "host");
    }

    @Test
    void onlyRecipientCanAcceptAndOwnershipSurvivesRestart() {
        assertThatThrownBy(() -> trades.propose(room, "a", proposal)).hasMessageContaining("after");
        auction.endAuction(room, "host");
        long id = trades.propose(room, "a", proposal);
        assertThat(trades.list(room, "c")).isEmpty();
        assertThatThrownBy(() -> trades.propose(room, "a", proposal)).hasMessageContaining("pending");
        assertThatThrownBy(() -> trades.propose(room, "host", proposal)).hasMessageContaining("participant");
        assertThatThrownBy(() -> trades.propose(room, "c", proposal)).hasMessageContaining("squads");
        var accept = new Decision(id, Action.ACCEPT);
        assertThatThrownBy(() -> trades.decide(room, "a", accept)).hasMessageContaining("cannot");
        assertThatThrownBy(() -> trades.decide(room, "c", accept)).hasMessageContaining("cannot");
        long conflict = trades.propose(room, "c", new Proposal(bunty.teamId(), "henry", "head"));
        assertThat(purchases.findByTeamIdAndPlayerId(bunty.teamId(), "head")).isPresent();

        restart();
        auction.registerTeam(room, "b2", "Shunis", Role.PARTICIPANT, shunis.issuedCode());
        assertThat(trades.list(room, "b2")).extracting(TradeOfferEntity::getStatus).containsExactly(PENDING);
        trades.decide(room, "b2", accept);
        assertThatThrownBy(() -> trades.decide(room, "b2", accept)).hasMessageContaining("closed");
        assertThat(offers.findById(conflict).orElseThrow().getStatus()).isEqualTo(EXPIRED);
        assertThat(offers.findById(id).orElseThrow().getStatus()).isEqualTo(ACCEPTED);
        assertThat(auction.requireRoom(room).getTeams().get(bunty.teamId()).getPlayers().getFirst().getId()).isEqualTo("rao");
        restart();
        var squads = auction.requireRoom(room).getTeams();
        assertThat(squads.get(bunty.teamId()).getPurseRemaining()).isEqualTo(118);
        assertThat(squads.get(shunis.teamId()).getPurseRemaining()).isEqualTo(119.5);
        assertThat(squads.get(bunty.teamId()).getPlayers().getFirst().getSoldPriceCr()).isEqualTo(0.5);
        assertThat(squads.get(shunis.teamId()).getPlayers().getFirst().getId()).isEqualTo("head");
        assertThat(purchases.findByTeamIdAndPlayerId(shunis.teamId(), "head").orElseThrow().getOriginalTeamId())
                .isEqualTo(bunty.teamId());
    }

    @Test
    void declineAndWithdrawalPreserveSquads() {
        auction.endAuction(room, "host");
        long id = trades.propose(room, "a", proposal);
        assertThatThrownBy(() -> trades.decide(room, "b", new Decision(id, Action.WITHDRAW))).hasMessageContaining("cannot");
        trades.decide(room, "b", new Decision(id, Action.DECLINE));
        long retry = trades.propose(room, "a", proposal);
        trades.decide(room, "a", new Decision(retry, Action.WITHDRAW));
        assertThat(trades.list(room, "a")).extracting(TradeOfferEntity::getStatus).containsExactly(WITHDRAWN, DECLINED);
        assertThat(purchases.findByTeamIdAndPlayerId(bunty.teamId(), "head")).isPresent();
        assertThat(purchases.findByTeamIdAndPlayerId(shunis.teamId(), "rao")).isPresent();
    }
}
