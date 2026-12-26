package com.ipl.backend_ipl_auction.websocket;

import com.ipl.backend_ipl_auction.auction.dto.*;
import com.ipl.backend_ipl_auction.auction.model.AuctionRoomState;
import com.ipl.backend_ipl_auction.auction.service.AuctionRoomService.BidResult;
import com.ipl.backend_ipl_auction.auction.service.AuctionRoomService.SoldResult;
import com.ipl.backend_ipl_auction.auction.service.AuctionRoomService.UnsoldResult;
import com.ipl.backend_ipl_auction.auction.service.AuctionRoomService;
import com.ipl.backend_ipl_auction.auction.service.PlayerManagementService;
import com.ipl.backend_ipl_auction.auction.service.TradeService;
import com.ipl.backend_ipl_auction.fantasy.WeeklyPickService;
import com.ipl.backend_ipl_auction.persistence.entity.TradeOfferEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpAttributesContextHolder;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.annotation.SendToUser;
import org.springframework.stereotype.Controller;

import java.util.List;
import java.util.Map;

@Controller
@RequiredArgsConstructor
public class AuctionWebSocketController {

    private final AuctionRoomService auctionRoomService;
    private final SimpMessagingTemplate messagingTemplate;
    private final TradeService trades;
    private final WeeklyPickService picks;
    private final PlayerManagementService players;

    @MessageMapping("/rooms/{roomId}/picks")
    @SendToUser(value = "/queue/picks", broadcast = false)
    public WeeklyPickService.Schedule picks(@DestinationVariable String roomId, @Header("simpSessionId") String session) {
        return picks.schedule(roomId, session, null);
    }

    @MessageMapping("/rooms/{roomId}/save-picks")
    @SendToUser(value = "/queue/picks", broadcast = false)
    public WeeklyPickService.Schedule savePicks(@DestinationVariable String roomId, @Header("simpSessionId") String session,
                                                @Payload WeeklyPickService.Selection selection) {
        return picks.schedule(roomId, session, selection);
    }

    @MessageMapping("/rooms/{roomId}/manage-player")
    @SendToUser(value = "/queue/players", broadcast = false)
    public Map<String, String> manage(@DestinationVariable String roomId, @Header("simpSessionId") String session,
                                      @Payload PlayerManagementService.Change change) {
        String message = players.change(roomId, session, change);
        broadcastState(roomId);
        if (change.teamId() != null) refreshTrades(roomId);
        return Map.of("message", message);
    }

    @MessageMapping("/rooms/{roomId}/trades")
    @SendToUser(value = "/queue/trades", broadcast = false)
    public List<TradeOfferEntity> trades(@DestinationVariable String roomId, @Header("simpSessionId") String sessionId) {
        return trades.list(roomId, sessionId);
    }

    @MessageMapping("/rooms/{roomId}/trade-offer")
    public void offer(@DestinationVariable String roomId, @Header("simpSessionId") String sessionId,
                      @Payload TradeService.Proposal proposal) {
        trades.propose(roomId, sessionId, proposal);
        refreshTrades(roomId);
    }

    @MessageMapping("/rooms/{roomId}/trade-decision")
    public void decide(@DestinationVariable String roomId, @Header("simpSessionId") String sessionId,
                       @Payload TradeService.Decision decision) {
        trades.decide(roomId, sessionId, decision);
        if (decision.action() == TradeService.Action.ACCEPT) broadcastState(roomId);
        refreshTrades(roomId);
    }

    // Public signal only. Each connected participant retrieves their own private list.
    private void refreshTrades(String roomId) {
        messagingTemplate.convertAndSend("/topic/room/" + roomId + "/trades", "refresh");
    }

    @MessageMapping("/rooms/{roomId}/join")
    @SendToUser(value = "/queue/joined", broadcast = false)
    public AuctionRoomService.JoinResult joinRoom(@DestinationVariable String roomId,
                                                  @Header("simpSessionId") String sessionId,
                                                  @Payload JoinRoomMessage message) {
        var session = SimpAttributesContextHolder.currentAttributes();
        AuctionRoomService.JoinResult result;
        // Register cleanup under the same mutex used by Spring on transport close.
        synchronized (session.getSessionMutex()) {
            session.registerDestructionCallback("auction:" + roomId,
                    () -> auctionRoomService.disconnect(roomId, sessionId));
            result = auctionRoomService.registerTeam(roomId, sessionId, message.getDisplayName(),
                    message.getRole(), message.getRejoinCode());
        }
        broadcastState(roomId);
        return result;
    }

    public record ResetRequest(Long teamId) {}
    public record ResetReply(Long teamId, String code) {}

    @MessageMapping("/rooms/{roomId}/reset-team-code")
    @SendToUser(value = "/queue/reset", broadcast = false)
    public ResetReply reset(@DestinationVariable String roomId, @Header("simpSessionId") String sessionId,
                            @Payload ResetRequest request) {
        var reset = auctionRoomService.resetTeamCode(roomId, sessionId, request.teamId());
        if (reset.revokedSession() != null) {
            var headers = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
            headers.setSessionId(reset.revokedSession());
            headers.setLeaveMutable(true);
            messagingTemplate.convertAndSendToUser(reset.revokedSession(), "/queue/errors",
                    Map.of("code", "REVOKED", "message", "Your team code was reset. Ask the auctioneer for the replacement."),
                    headers.getMessageHeaders());
        }
        return new ResetReply(request.teamId(), reset.code());
    }

    @MessageExceptionHandler({IllegalArgumentException.class, IllegalStateException.class})
    @SendToUser(value = "/queue/errors", broadcast = false)
    public Map<String, String> rejected(RuntimeException error) {
        if (error instanceof AuctionRoomService.SeatOccupiedException) {
            return Map.of("code", "OCCUPIED", "message", error.getMessage());
        }
        return Map.of("message", error.getMessage());
    }

    @MessageExceptionHandler(Exception.class)
    @SendToUser(value = "/queue/errors", broadcast = false)
    public Map<String, String> failed(Exception error) {
        return Map.of("message", "Unable to process this action. Reconnect and check the room state.");
    }

    @MessageMapping("/rooms/{roomId}/start")
    public void startAuction(@DestinationVariable String roomId, @Header("simpSessionId") String sessionId) {
        auctionRoomService.startAuction(roomId, sessionId);
        broadcastState(roomId);
    }

    @MessageMapping("/rooms/{roomId}/pause")
    public void pauseAuction(@DestinationVariable String roomId, @Header("simpSessionId") String sessionId) {
        auctionRoomService.pauseAuction(roomId, sessionId);
        broadcastState(roomId);
    }

    @MessageMapping("/rooms/{roomId}/resume")
    public void resumeAuction(@DestinationVariable String roomId, @Header("simpSessionId") String sessionId) {
        auctionRoomService.resumeAuction(roomId, sessionId);
        broadcastState(roomId);
    }

    @MessageMapping("/rooms/{roomId}/select-player")
    public void selectPlayer(@DestinationVariable String roomId, @Header("simpSessionId") String sessionId,
                             @Payload PlayerSelectedMessage message) {
        auctionRoomService.selectNextPlayer(roomId, sessionId, message.getPlayerId());
        broadcastState(roomId);
    }

    @MessageMapping("/rooms/{roomId}/place-bid")
    public void placeBid(@DestinationVariable String roomId, @Header("simpSessionId") String sessionId,
                         @Payload PlaceBidMessage message) {
        BidResult result = auctionRoomService.placeBid(roomId, sessionId, message.getTeamId(),
                message.getPlayerId(), message.getBidAmount());
        if (!result.accepted()) {
            throw new IllegalStateException(result.reason());
        }

        Long teamId = result.team().getId();
        BidUpdateMessage update = BidUpdateMessage.builder()
                .roomId(roomId)
                .playerId(result.player().getId())
                .currentBid(result.bid())
                .highestBidderTeamId(teamId)
                .teamId(teamId)
                .highestBidderTeamName(result.team().getName())
                .build();

        messagingTemplate.convertAndSend("/topic/room/" + roomId + "/bid", update);
        // Broadcast full room state so all clients (and pollers) see currentBid and highestBidderTeamId
        broadcastState(roomId);
    }

    @MessageMapping("/rooms/{roomId}/sell-player")
    public void sellPlayer(@DestinationVariable String roomId,
                           @Header("simpSessionId") String sessionId) {
        SoldResult result = auctionRoomService.markPlayerSold(roomId, sessionId);
        broadcastState(roomId);
        PlayerOutcomeEvent event = PlayerOutcomeEvent.builder()
                .roomId(roomId)
                .playerId(result.playerId())
                .playerName(result.playerName())
                .teamName(result.teamName())
                .soldPriceCr(result.soldPriceCr())
                .outcome("SOLD")
                .build();
        messagingTemplate.convertAndSend("/topic/room/" + roomId + "/player-sold", event);
    }

    @MessageMapping("/rooms/{roomId}/unsell-player")
    public void unsellPlayer(@DestinationVariable String roomId,
                             @Header("simpSessionId") String sessionId) {
        UnsoldResult result = auctionRoomService.markPlayerUnsold(roomId, sessionId);
        broadcastState(roomId);
        PlayerOutcomeEvent event = PlayerOutcomeEvent.builder()
                .roomId(roomId)
                .playerId(result.playerId())
                .playerName(result.playerName())
                .outcome("UNSOLD")
                .build();
        messagingTemplate.convertAndSend("/topic/room/" + roomId + "/player-unsold", event);
    }

    @MessageMapping("/rooms/{roomId}/add-back-to-pool")
    public void addBackToPool(@DestinationVariable String roomId,
                              @Header("simpSessionId") String sessionId,
                              @Payload AddBackToPoolMessage message) {
        auctionRoomService.addPlayerBackToPool(roomId, sessionId, message.getPlayerId());
        broadcastState(roomId);
    }

    @MessageMapping("/rooms/{roomId}/end")
    public void endAuction(@DestinationVariable String roomId, @Header("simpSessionId") String sessionId) {
        auctionRoomService.endAuction(roomId, sessionId);
        broadcastState(roomId);
    }

    /** Broadcasts the same room state to every subscriber (auctioneer and participants). Single source of truth. */
    private void broadcastState(String roomId) {
        AuctionRoomState state = auctionRoomService.requireRoom(roomId);
        messagingTemplate.convertAndSend("/topic/room/" + roomId + "/state", auctionRoomService.toDto(state));
    }
}

