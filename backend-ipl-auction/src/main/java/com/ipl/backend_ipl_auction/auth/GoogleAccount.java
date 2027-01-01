package com.ipl.backend_ipl_auction.auth;

/** Created only from a verified Google ID token, never from a room request. */
public record GoogleAccount(String subject, String email) {
    @Override public String toString() { return "GoogleAccount[redacted]"; }
}
