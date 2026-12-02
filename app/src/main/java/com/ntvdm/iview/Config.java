package com.ntvdm.iview;

/** Backend settings. Same idea as notPipe: a pool of public instances, random start, failover. */
final class Config {
    /**
     * notPipe's own instance list (the URL from its README). It is loaded once per app start
     * and its Invidious / YtAPILegacy entries are added to the pool. Set to "" to disable.
     */
    static final String INSTANCE_LIST_URL = "http://144.31.189.129/notPipe.json";

    /**
     * Your own extra Invidious instances: base URL including the scheme, no trailing slash.
     * Used for search and for the audio-only AAC stream (api/v1/videos -> adaptiveFormats).
     *
     * Empty on purpose: public instances like yewtu.be, inv.nadeko.net and
     * invidious.nerdvpn.de answered 401/403/HTML to API requests from the app.
     */
    static final String[] INVIDIOUS_INSTANCES = {
    };

    /**
     * Your own extra YtAPILegacy instances (get_search_videos.php, direct_url). They only
     * serve a combined video stream, so the audio of that stream is played.
     */
    static final String[] YTAPILEGACY_INSTANCES = {
    };

    /** Quality parameter for YtAPILegacy direct_url (the lowest one notPipe offers is 360). */
    static final String LEGACY_QUALITY = "360";

    /** Preferred audio bitrate for Invidious (itag 140 is about 128 kbit/s AAC). */
    static final int AUDIO_TARGET_BITRATE = 128000;

    /**
     * Like notPipe's SSLDisabler: skip certificate and hostname checks for https instances.
     * Old Android root stores miss newer CAs (e.g. Let's Encrypt), so https would fail
     * otherwise. Only public search/stream data goes over these connections.
     */
    static final boolean TRUST_ALL_CERTS = true;

    private Config() {
    }
}
