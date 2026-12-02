package com.gtltagger.tracking;

import java.util.List;

/** Plain-language statement of exactly what tracking collects, stores and sends. Shown before opt-in. */
public final class Disclosure {

    private Disclosure() {
    }

    public static List<String> lines() {
        return List.of(
                "GTLTagger gameplay tracking is ON by default. It records statistics about your own fights for GlobalTierlist.",
                "Collected data can include your Minecraft UUID and name, opponent UUID/name, fight events, timestamps, detected gamemode, tier snapshots, and play-session activity.",
                "The mod does not collect chat messages, passwords, files, coordinates, server addresses, or your Minecraft access token.",
                "Tracking is client-side; events may be missed or misattributed and are not independently verified by the server.",
                "Premium and cracked/offline accounts are supported. Cracked UUIDs are the UUID supplied by the Minecraft server.",
                "Turn tracking off any time: /gtltagger tracking off. Turn it back on: /gtltagger tracking on.",
                "Manage local queued data: /gtltagger tracking clear. Request deletion of uploaded data: /gtltagger tracking delete.");
    }
}