package com.ipl.backend_ipl_auction.auction.dto;

import com.ipl.backend_ipl_auction.auction.model.Role;
import lombok.Data;

@Data
public class JoinRoomMessage {
    private String roomId;
    private String displayName;
    private Role role;
    @lombok.ToString.Exclude
    private String rejoinCode;
}

