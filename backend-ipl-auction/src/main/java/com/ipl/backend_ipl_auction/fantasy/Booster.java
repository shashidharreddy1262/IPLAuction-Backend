package com.ipl.backend_ipl_auction.fantasy;

import java.util.Locale;

public enum Booster {
    DOUBLE_POWER, INDIAN_WARRIOR, OVERSEAS_STARS;

    public boolean appliesTo(String country) {
        if (this == DOUBLE_POWER) return true;
        if (country == null || country.isBlank()) return false;
        return switch (country.strip().toLowerCase(Locale.ROOT)) {
            case "india", "ind", "indian" -> this == INDIAN_WARRIOR;
            case "unknown", "n/a", "-", "tbd" -> false;
            default -> this == OVERSEAS_STARS;
        };
    }
}
