package com.flute.engine;

/** Plain result holder for NewPipeFallback (lab copy, no Flute types). */
final class EngineAudioResult {
    public String url = "";
    public long bitrate = 0;
    public String mimeType = "";
    public String formatName = "";
    public String audioTrackName = "";
    public String audioTrackType = "";
    public String formatClass = "";
    public int itag = 0;
    public long durationSec = 0;
    public String alternateUrl = "";
    public long alternateBitrate = 0;
    public String alternateMimeType = "";
    public String alternateFormatName = "";
    public String alternateFormatClass = "";
    public int alternateItag = 0;
    public boolean freshExtraction = false;
    public long mintedAtMs = 0;
    public String userAgent = "";
    public String source = "";
    public String error = "";
}
