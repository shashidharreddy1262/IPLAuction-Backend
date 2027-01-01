package com.ipl.backend_ipl_auction.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import java.time.LocalDateTime;

/** Only additions and overrides are stored. The room's match number stays stable on rescheduling. */
@Embeddable
public record RoomFixture(
        @Column(nullable = false) int season,
        @Column(nullable = false, length = 24) String stage,
        @Column(name = "team_one", nullable = false, length = 4) String teamOne,
        @Column(name = "team_two", nullable = false, length = 4) String teamTwo,
        @Column(name = "starts_at_ist", nullable = false) LocalDateTime startsAtIst,
        @Column(nullable = false, length = 100) String venue) {}
