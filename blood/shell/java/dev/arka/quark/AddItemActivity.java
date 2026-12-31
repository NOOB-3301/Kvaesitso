package dev.arka.quark;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.LauncherApps;
import android.os.Bundle;

/** Another app asks to pin a shortcut: it becomes a favorite. */
public final class AddItemActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LauncherApps.PinItemRequest r = getSystemService(LauncherApps.class).getPinItemRequest(getIntent());
        Home home = Bridge.home;
        if (r != null && r.isValid() && r.getRequestType() == LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT && home != null && r.accept()) {
            home.feature(Items.class).pinned(r.getShortcutInfo());
        }
        startActivity(new Intent(this, Home.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
    }
}
