package dev.syncbridge.platform.api;

import java.util.UUID;

/** Creates time-ordered UUIDv7 identifiers for business objects, correlation IDs and command IDs (docs/10 §1). */
public interface IdGenerator {

    UUID newId();
}
