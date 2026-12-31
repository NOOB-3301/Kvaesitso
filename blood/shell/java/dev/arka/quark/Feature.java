package dev.arka.quark;

import android.content.Intent;
import android.graphics.Bitmap;

/** The Java half of one Blood feature. Methods run on a worker thread unless noted. */
abstract class Feature {
    final Home home;

    Feature(Home home) { this.home = home; }

    /** A message with this feature's hundreds digit. */
    void receive(int code, Bridge.In in) throws Exception {}

    /** Opens an item if its key belongs to this feature (UI thread). */
    boolean open(String key, String data) { return false; }

    /** Draws a picture whose key has one of this feature's schemes; null leaves the key to the others. */
    Bitmap picture(String key, int widthPx, int heightPx) throws Exception { return null; }

    // Activity events, all on the UI thread.
    void create() {}
    void start() {}
    void resume() {}
    void pause() {}
    void stop() {}
    void destroy() {}
    /** True if the result was this feature's. Use request codes from the feature's own hundreds. */
    boolean result(int request, int result, Intent data) { return false; }
    /** Permissions, locale, colors or time changed. */
    void systemChanged() {}
}
