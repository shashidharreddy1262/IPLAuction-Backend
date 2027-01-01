package com.ipl.backend_ipl_auction.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import java.time.LocalDate;

/** Inclusive match dates in India. A playoff round can span any number of days. */
@Embeddable
public record RoomWeek(
        @Column(name = "starts_on", nullable = false) LocalDate start,
        @Column(name = "ends_on", nullable = false) LocalDate end,
        @Column(nullable = false) boolean playoffs) {
    public boolean contains(LocalDate date) {
        return !date.isBefore(start) && !date.isAfter(end);
    }
}
