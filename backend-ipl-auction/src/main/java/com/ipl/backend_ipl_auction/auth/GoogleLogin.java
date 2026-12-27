package com.ipl.backend_ipl_auction.auth;

import jakarta.servlet.http.HttpSessionBindingEvent;
import jakarta.servlet.http.HttpSessionBindingListener;
import java.util.UUID;

/** Copied to SockJS at handshake. Seat access also requires the matching session key. */
public final class GoogleLogin implements HttpSessionBindingListener {
    public static final String ATTRIBUTE = GoogleLogin.class.getName();
    public static final String IN_USE = ATTRIBUTE + ".inUse";
    private final GoogleAccount account;
    private final String key = UUID.randomUUID().toString();
    private volatile boolean active = true;

    GoogleLogin(GoogleAccount account) { this.account = account; }

    String key() { return key; }
    public boolean active() { return active; }

    public static GoogleAccount require(Object value, String suppliedKey) {
        if (value instanceof GoogleLogin login && login.active && login.key.equals(suppliedKey)) {
            return login.account;
        }
        throw new IllegalStateException("Google session expired. Reload and sign in again.");
    }

    @Override public void valueUnbound(HttpSessionBindingEvent event) {
        active = false;
    }
}
