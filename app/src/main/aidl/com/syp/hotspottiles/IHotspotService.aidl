package com.syp.hotspottiles;

interface IHotspotService {
    String getStatus();
    String getCapabilities();
    String togglePreset(int preset);
    String stopHotspot();
    void destroy();
}
