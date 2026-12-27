package com.ipl.backend_ipl_auction.auction.model;

public enum League {
    IPL(20, 25), WPL(8, 18);

    public final int minimum;
    public final int maximum;

    League(int minimum, int maximum) {
        this.minimum = minimum;
        this.maximum = maximum;
    }
}
