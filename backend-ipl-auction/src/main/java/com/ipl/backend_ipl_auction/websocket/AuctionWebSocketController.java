package com.ipl.backend_ipl_auction.websocket;

import com.ipl.backend_ipl_auction.auction.dto.*;
import com.ipl.backend_ipl_auction.auction.model.AuctionRoomState;
import com.ipl.backend_ipl_auction.auction.service.AuctionRoomService.SoldResult;
import com.ipl.backend_ipl_auction.auction.service.AuctionRoomService.UnsoldResult;
import com.ipl.backend_ipl_auction.auction.service.AuctionRoomService;
import com.ipl.backend_ipl_auction.auction.service.AuctionRoomService.BidResult;
import lombok.RequiredArgsConstructor;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Controller;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Controller
@RequiredArgsConstructor
public class AuctionWebSocketController {

    private static final Logger log = LoggerFactory.getLogger(AuctionWebSocketController.class);

    private final AuctionRoomService auctionRoomService;
    private final SimpMessagingTemplate messagingTemplate;

    @MessageMapping("/rooms/{roomId}/join")
    public void joinRoom(@DestinationVariable String roomId,
                         @Header("simpSessionId") String sessionId,
                         @Payload JoinRoomMessage message) {
        auctionRoomService.registerTeam(roomId, sessionId, message.getDisplayName(), message.getRole());
        AuctionRoomState state = auctionRoomService.requireRoom(roomId);
        messagingTemplate.convertAndSend("/topic/room/" + roomId + "/state", auctionRoomService.toDto(state));
    }

    @MessageMapping("/rooms/{roomId}/start")
    public void startAuction(@DestinationVariable String roomId,
                             @Header("simpSessionId") String sessionId) {
        try {
            auctionRoomService.startAuction(roomId, sessionId);
            broadcastState(roomId);
        } catch (IllegalStateException ignored) {
            // Non-auctioneer tried to start; ignore for now
        }
    }

    @MessageMapping("/rooms/{roomId}/select-player")
    public void selectPlayer(@DestinationVariable String roomId,
                             @Header("simpSessionId") String sessionId,
                             @Payload PlayerSelectedMessage message) {
        try {
            if (message == null || message.getPlayerId() == null) {
                log.warn("select-player: missing playerId for room {}", roomId);
                return;
            }
            auctionRoomService.selectNextPlayer(roomId, sessionId, message.getPlayerId());
            broadcastState(roomId);
        } catch (IllegalStateException e) {
            log.debug("select-player: only auctioneer can select player");
        } catch (IllegalArgumentException e) {
            log.warn("select-player failed for room {}: {}", roomId, e.getMessage());
        }
    }

    @MessageMapping("/rooms/{roomId}/place-bid")
    public void placeBid(@DestinationVariable String roomId, @Payload PlaceBidMessage message) {
        BidResult result = auctionRoomService.placeBid(roomId, message.getTeamId(), message.getBidAmount());
        if (!result.accepted()) {
            return;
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
        try {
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
        } catch (IllegalStateException ignored) {
            // Only auctioneer or invalid state
        }
    }

    @MessageMapping("/rooms/{roomId}/unsell-player")
    public void unsellPlayer(@DestinationVariable String roomId,
                             @Header("simpSessionId") String sessionId) {
        try {
            UnsoldResult result = auctionRoomService.markPlayerUnsold(roomId, sessionId);
            broadcastState(roomId);
            PlayerOutcomeEvent event = PlayerOutcomeEvent.builder()
                    .roomId(roomId)
                    .playerId(result.playerId())
                    .playerName(result.playerName())
                    .outcome("UNSOLD")
                    .build();
            messagingTemplate.convertAndSend("/topic/room/" + roomId + "/player-unsold", event);
        } catch (IllegalStateException ignored) {
            // Only auctioneer or invalid state
        }
    }

    @MessageMapping("/rooms/{roomId}/add-back-to-pool")
    public void addBackToPool(@DestinationVariable String roomId,
                              @Header("simpSessionId") String sessionId,
                              @Payload AddBackToPoolMessage message) {
        try {
            if (message == null || message.getPlayerId() == null) {
                log.warn("add-back-to-pool: missing playerId for room {}", roomId);
                return;
            }
            auctionRoomService.addPlayerBackToPool(roomId, sessionId, message.getPlayerId());
            broadcastState(roomId);
        } catch (IllegalStateException e) {
            log.debug("add-back-to-pool: only auctioneer can add back to pool");
        } catch (IllegalArgumentException e) {
            log.warn("add-back-to-pool failed for room {}: {}", roomId, e.getMessage());
        }
    }

    @MessageMapping("/rooms/{roomId}/end")
    public void endAuction(@DestinationVariable String roomId,
                           @Header("simpSessionId") String sessionId) {
        try {
            auctionRoomService.endAuction(roomId, sessionId);
            broadcastState(roomId);
        } catch (IllegalStateException ignored) {
            // Only auctioneer can end
        }
    }

    /** Broadcasts the same room state to every subscriber (auctioneer and participants). Single source of truth. */
    private void broadcastState(String roomId) {
        AuctionRoomState state = auctionRoomService.requireRoom(roomId);
        messagingTemplate.convertAndSend("/topic/room/" + roomId + "/state", auctionRoomService.toDto(state));
    }
}

