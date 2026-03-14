package com.ipl.backend_ipl_auction.auction.model;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
public class Team {
    private Long id;
    private String name;
    // Total budget for the team in Cr (frontend uses budgetCr)
    private double budgetCr;
    // Remaining purse in Cr (internal; frontend derives remaining from budgetCr - sum(soldPriceCr))
    private double purseRemaining;
    private List<Player> players = new ArrayList<>();
}

