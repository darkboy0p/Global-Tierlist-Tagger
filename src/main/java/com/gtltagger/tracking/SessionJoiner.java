package com.gtltagger.tracking;

/**
 * Supplies the local player's active server identity for tracking uploads.
 * Implementations prefer the UUID/name assigned by the connected server so
 * offline/cracked servers are supported without a Mojang session challenge.
 */
public interface SessionJoiner {
    /** Active server player UUID (dashed), or null when unavailable. */
    String uuid();
    String name();

    /** Legacy compatibility hook; automatic tracking authentication never calls it. */
    default void join(String serverId) throws Exception {
        // Intentionally unused.
    }
}
