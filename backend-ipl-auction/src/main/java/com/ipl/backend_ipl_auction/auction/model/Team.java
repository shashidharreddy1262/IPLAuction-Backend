package com.ipl.backend_ipl_auction.auction.model;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
public class Team {
    private Long id;
    private String name;
    /** Total budget for the team in Cr (frontend uses budgetCr). */
    private double budgetCr;
    /** Remaining purse in Cr. */
    private double purseRemaining;
    /** Max squad size for this room (frontend uses for "X / maxPlayers" and squad-full checks). */
    private int maxPlayers = 25;
    private List<Player> players = new ArrayList<>();
}

