package com.flute.engine;

/** Bridge so the proven InnerTube/NewPipe code logs into the lab panel. */
final class DiagnosticsLog {
    private DiagnosticsLog() {}
    static void log(String tag, String msg) {
        EngineLog.INSTANCE.log(tag, msg);
    }
}
