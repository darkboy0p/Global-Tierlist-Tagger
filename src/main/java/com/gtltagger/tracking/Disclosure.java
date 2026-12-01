package com.gtltagger.tracking;

import java.util.List;

/** Plain-language statement of exactly what tracking collects, stores and sends. Shown before opt-in. */
public final class Disclosure {

    private Disclosure() {
    }

    public static List<String> lines() {
        return List.of(
                "GTLTagger tracking (OPT-IN, off by default) records statistics about YOUR OWN fights so they can be shown on GlobalTierlist.",
                "Only events YOU take part in are recorded: your kills, your deaths, fights you are in, opponents you fight, and your play sessions.",
                "Each event contains: Minecraft UUID + name of you and your opponent, time, detected gamemode (or none), each player's GTL tier at that moment, and how sure the mod is (DETECTED or INFERRED).",
                "NOT collected: chat, passwords, files, coordinates, server address, hardware/system info, or anything about players who did not fight you.",
                "Your opponent never opted in by your choice: they only appear as a UUID, name and tier inside YOUR events; no statistics profile is built for them.",
                "The mod is client-side, so nothing is server-verified. Kills/deaths can be missed or mis-attributed; uncertain ones are labelled INFERRED.",
                "Data is queued on this computer (config/gtltagger-tracking-queue.jsonl) and uploaded to the GlobalTierlist API after you prove ownership of your premium account via Mojang. Your Minecraft access token is never sent to GlobalTierlist.",
                "Offline/cracked accounts cannot upload.",
                "Turn it off any time: /gtltagger tracking off. Remove local data: /gtltagger tracking clear. Delete what you already uploaded: /gtltagger tracking delete.");
    }
}
