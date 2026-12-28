package dev.syncbridge.platform.api;

/**
 * Liveness of the hub's polling loops (ALR-16, RB-05). A loop beats after every tick and after every unit of work
 * inside a long drain, so a loop that has stopped or hangs stands out by the age of its last beat.
 */
public interface LoopHeartbeats {

    /** Records that {@code loop} is alive now. */
    void beat(String loop);

    /** {@code tick} wrapped so that each run beats when it ends, also when it throws. */
    default Runnable beating(String loop, Runnable tick) {
        return () -> {
            try {
                tick.run();
            } finally {
                beat(loop);
            }
        };
    }

    /** For tests and tools that build a loop by hand. */
    LoopHeartbeats NONE = loop -> { };
}
