package com.ipl.backend_ipl_auction.persistence.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "player_replacements", indexes = @Index(name = "replacement_room", columnList = "room_code"))
@Getter
@Setter
public class ReplacementEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "room_code", nullable = false)
    private String roomCode;
    @Column(nullable = false)
    private Long teamId;
    @Column(nullable = false, length = 50)
    private String outgoingId;
    @Column(nullable = false)
    private String outgoingName;
    @Column(name = "outgoing_country")
    private String outgoingCountry;
    @Column(nullable = false, length = 50)
    private String incomingId;
    @Column(nullable = false)
    private Instant changedAt;
}
