package com.ipl.backend_ipl_auction.auction.model;

import lombok.Builder;
import lombok.Data;
import lombok.extern.jackson.Jacksonized;

import java.math.BigDecimal;

@Data
@Jacksonized
@Builder(toBuilder = true)
public class Player {
    private String id;
    private String name;
    private String role;
    private String country;
    private double basePriceCr;
    private BigDecimal contractPriceCr;
    private Integer season;
    // Final sold price in Cr (used by frontend as soldPriceCr)
    private Double soldPriceCr;
    private PlayerStatus status;
    /** Set identifier, e.g. "set1", "set2", "set3". */
    private String setId;
    /** Numeric set order (1, 2, 3) for sorting. */
    private Integer setNumber;
    /** Set category/label, e.g. "marquee", "set 1", "set 2". */
    private String setContains;
    private String franchise;
    private boolean capped;
}

