package com.fongmi.android.tv.download;

import java.util.ArrayList;
import java.util.List;

public class HlsPlaylist {
    public String mediaUrl;
    public String mapUrl;
    public List<HlsSegment> segments = new ArrayList<>();

    public String extension() {
        return mapUrl == null || mapUrl.isEmpty() ? ".ts" : ".mp4";
    }
}