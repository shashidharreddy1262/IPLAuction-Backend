package com.ipl.backend_ipl_auction.persistence.entity;

import com.ipl.backend_ipl_auction.auction.model.PlayerStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

@Entity
@Table(name = "players")
@Data
public class PlayerEntity {

    @Id
    @Column(length = 50)
    private String id; // e.g. "p1"

    @Column(nullable = false)
    private String name;

    private String role;

    private String country;

    private double basePriceCr;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PlayerStatus status;

    /** Set identifier for auction sheet, e.g. "set1", "set2", "set3". Use this instead of legacy "marquee". */
    @Column(name = "set_id", length = 20)
    private String setId;

    /** Numeric set order (1, 2, 3...) for sorting and display. */
    @Column(name = "set_number")
    private Integer setNumber;

    /** Set category/label from DB, e.g. "marquee", "set 1", "set 2". */
    @Column(name = "set_contains", length = 50)
    private String setContains;

    private String franchise;

    private boolean capped;
}

