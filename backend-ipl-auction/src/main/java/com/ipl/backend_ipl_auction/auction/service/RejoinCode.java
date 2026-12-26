package com.ipl.backend_ipl_auction.auction.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/** High-entropy bearer codes are returned privately. Only the digest is persisted. */
final class RejoinCode {
    private RejoinCode() {}

    static String issue() {
        return UUID.randomUUID().toString();
    }

    static String hash(String code) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Cannot verify rejoin code", e);
        }
    }

    static void verify(String code, String expected, String message) {
        if (code == null || expected == null || !hash(code.trim()).equals(expected)) {
            throw new IllegalArgumentException(message);
        }
    }
}
