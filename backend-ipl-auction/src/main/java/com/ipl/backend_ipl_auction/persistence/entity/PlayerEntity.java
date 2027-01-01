package com.ipl.backend_ipl_auction.persistence.entity;

import com.ipl.backend_ipl_auction.auction.model.PlayerStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.math.BigDecimal;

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

    // Unversioned rows remain addressable by saved rooms after importing a new season.
    private Integer season;

    @Column(name = "set_position")
    private Integer setPosition;

    /** IPL salary or winning bid, separate from this app's opening bid. */
    @Column(name = "contract_price_cr", precision = 6, scale = 2)
    private BigDecimal contractPriceCr;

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

