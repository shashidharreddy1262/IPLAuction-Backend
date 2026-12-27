package com.ipl.backend_ipl_auction.auction;

import com.ipl.backend_ipl_auction.auction.dto.CreateRoomRequest;
import com.ipl.backend_ipl_auction.auction.model.Role;
import com.ipl.backend_ipl_auction.auction.service.AuctionRoomService;
import com.ipl.backend_ipl_auction.auth.GoogleAccount;

import java.util.Locale;

public final class RoomAccounts {
    private RoomAccounts() {}

    public static GoogleAccount account(String name) {
        String id = name.strip().toLowerCase(Locale.ROOT).replace(" ", "-");
        return new GoogleAccount(id, id + "@example.invalid");
    }

    public static CreateRoomRequest roomRequest(String host) {
        var request = new CreateRoomRequest();
        request.setAuctioneerName(host);
        return request;
    }

    public static AuctionRoomService.CreatedRoom create(AuctionRoomService service, String host) {
        return service.createRoom(roomRequest(host), account(host));
    }

    public static AuctionRoomService.JoinResult join(AuctionRoomService service, String room, String session,
                                                     String name, Role role) {
        return service.claimSeat(room, session, name, role, null, false, account(name));
    }

    public static AuctionRoomService.JoinResult results(AuctionRoomService service, String room, String session,
                                                        String name, Role role) {
        return service.claimSeat(room, session, name, role, null, true, account(name));
    }
}
