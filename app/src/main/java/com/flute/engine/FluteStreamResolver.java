package com.flute.engine;

/**
 * Lab-local stand-in for the format-class helpers InnerTubeClient was
 * copied with. In Flute these live in FluteStreamResolver alongside the
 * dead-format health tracking; the lab has no health tracking (that is
 * part of what the speed test is isolating), so isFormatDead is always
 * false here and ranking falls through to formatRank/bitrate.
 */
final class FluteStreamResolver {
    static final String FORMAT_OPUS = "opus";
    static final String FORMAT_M4A = "m4a";

    private FluteStreamResolver() {}

    /** Classify an audio format as "opus", "m4a", or "" (unknown). */
    static String formatClassOf(int itag, String mimeType, String url) {
        if (itag == 251 || itag == 250 || itag == 249) return FORMAT_OPUS;
        if (itag == 140 || itag == 139) return FORMAT_M4A;
        String mime = mimeType == null ? "" : mimeType.toLowerCase(java.util.Locale.ROOT);
        if (mime.contains("opus")) return FORMAT_OPUS;
        if (mime.contains("mp4") || mime.contains("m4a") || mime.contains("aac")) return FORMAT_M4A;
        return "";
    }

    /** No dead-format tracking in the lab: nothing is marked dead. */
    static boolean isFormatDead(String videoId, String formatClass) {
        return false;
    }
}
