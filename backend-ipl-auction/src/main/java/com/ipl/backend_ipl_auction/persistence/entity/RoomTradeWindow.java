package com.ipl.backend_ipl_auction.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import java.time.Instant;

@Embeddable
public record RoomTradeWindow(
        @Column(name = "opens_at", nullable = false) Instant opensAt,
        @Column(name = "closes_at", nullable = false) Instant closesAt) {}
