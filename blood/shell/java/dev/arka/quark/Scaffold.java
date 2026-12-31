package dev.arka.quark;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.os.Build;
import android.view.HapticFeedbackConstants;
import android.view.SurfaceControl;
import android.view.SurfaceView;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

/** Gestures' global actions, wallpaper blur, system bars, screen rotation (codes 100 to 199). */
final class Scaffold extends Feature {
    private static final int LOOK = 101, ACTION = 102, HAPTIC = 103;

    private boolean paused;
    private final Runnable back = () -> { if (!paused) alpha(1); };
    /** Android fades home out over the recent apps, which leaves its text on top of them: go at once instead.
     *  The pause comes only after that animation. Without one the button led nowhere, and home comes back. */
    private final BroadcastReceiver buttons = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (paused) return;
            home.layer.removeCallbacks(back);
            if ("recentapps".equals(i.getStringExtra("reason"))) { alpha(0); home.layer.postDelayed(back, 1000); } else alpha(1);
        }
    };

    Scaffold(Home home) { super(home); }

    @Override void create() {
        IntentFilter f = new IntentFilter(Intent.ACTION_CLOSE_SYSTEM_DIALOGS);
        if (Build.VERSION.SDK_INT >= 33) home.registerReceiver(buttons, f, Context.RECEIVER_NOT_EXPORTED); else home.registerReceiver(buttons, f);
    }

    @Override void destroy() { home.unregisterReceiver(buttons); }
    @Override void pause() { paused = true; }
    /** Again a little later, in case Android was just replacing the surface. */
    @Override void resume() { paused = false; home.layer.removeCallbacks(back); alpha(1); home.layer.postDelayed(back, 300); }

    /** Blood's surface itself, because the alpha of its view or window changes only after the animation began. */
    private void alpha(float to) {
        home.layer.setAlpha(to);
        if (Build.VERSION.SDK_INT < 29) return;
        SurfaceControl s = ((SurfaceView) home.view.getChildAt(0)).getSurfaceControl();
        if (s != null && s.isValid()) new SurfaceControl.Transaction().setAlpha(s, to).apply();
    }

    @Override void receive(int code, Bridge.In in) {
        if (code == LOOK) {
            int blur = in.u32(), flags = in.u32();
            home.runOnUiThread(() -> look(blur, flags));
        } else if (code == ACTION) {
            String name = in.text(), feed = in.text();
            home.runOnUiThread(() -> act(name, feed));
        } else if (code == HAPTIC) {
            home.runOnUiThread(() -> home.view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK));
        }
    }

    private void look(int blur, int flags) {
        Window w = home.getWindow();
        if (Build.VERSION.SDK_INT >= 31) {
            WindowManager.LayoutParams p = w.getAttributes();
            // Behind the window, not its background: that would smear Blood's surface too.
            p.setBlurBehindRadius(Math.round(blur * home.getResources().getDisplayMetrics().density));
            if (blur > 0) p.flags |= WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
            else p.flags &= ~WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
            w.setAttributes(p);
        }
        boolean darkStatus = (flags & 1) != 0, darkNav = (flags & 2) != 0, hideStatus = (flags & 4) != 0, hideNav = (flags & 8) != 0;
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = w.getInsetsController();
            if (c != null) {
                int s = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS, n = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance((darkStatus ? s : 0) | (darkNav ? n : 0), s | n);
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                if (hideStatus) c.hide(WindowInsets.Type.statusBars()); else c.show(WindowInsets.Type.statusBars());
                if (hideNav) c.hide(WindowInsets.Type.navigationBars()); else c.show(WindowInsets.Type.navigationBars());
            }
        } else {
            int v = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            if (darkStatus) v |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (darkNav) v |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            if (hideStatus) v |= View.SYSTEM_UI_FLAG_FULLSCREEN;
            if (hideNav) v |= View.SYSTEM_UI_FLAG_HIDE_NAVIGATION;
            w.getDecorView().setSystemUiVisibility(v);
        }
        int turn = (flags & 16) != 0 ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT : ActivityInfo.SCREEN_ORIENTATION_USER;
        if (home.getRequestedOrientation() != turn) home.setRequestedOrientation(turn);
    }

    private void act(String name, String feed) {
        switch (name) {
            case "notifications": panel("expandNotificationsPanel"); break;
            case "quick_settings": panel("expandSettingsPanel"); break;
            case "feed": {
                Intent i = feed.isEmpty() ? null : home.getPackageManager().getLaunchIntentForPackage(feed);
                if (i != null) home.launch(i);
                break;
            }
        }
    }

    private void panel(String method) {
        try { Class.forName("android.app.StatusBarManager").getMethod(method).invoke(home.getSystemService("statusbar")); }
        catch (ReflectiveOperationException e) { android.util.Log.w("quark", e); }
    }
}
