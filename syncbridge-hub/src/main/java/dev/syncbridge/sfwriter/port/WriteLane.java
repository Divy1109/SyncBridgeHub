package dev.syncbridge.sfwriter.port;

/** Governor lane of a write (ADR-0011); a coalesced request keeps the higher-priority lane. */
public enum WriteLane {
    LIVE, REPAIR, BACKFILL
}
