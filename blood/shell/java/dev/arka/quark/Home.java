package dev.arka.quark;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Region;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.bloodlang.ui.BloodView;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** The home screen. Blood draws it; the features pass Android's data through. */
public final class Home extends Activity {
    static { System.loadLibrary("quark"); }

    private static final int HOME = 7;

    private final ExecutorService work = Executors.newSingleThreadExecutor(), slow = Executors.newFixedThreadPool(4), web = Executors.newCachedThreadPool();
    /** Indexed by the hundreds digit of a message code. */
    private final Feature[] features = {
        new Core(this), new Scaffold(this), new Items(this), new Local(this), new Online(this),
        new Tools(this), new Widgets(this), new Weather(this), new SettingsHost(this),
    };
    BloodView view;
    /** Above Blood's surface; hosted widgets go here. */
    FrameLayout layer;

    /** False once another app covers home; the home button then returns here instead of being a gesture. */
    private boolean shown;

    interface Job { void run() throws Exception; }

    @SuppressWarnings("unchecked") <T extends Feature> T feature(Class<T> type) {
        for (Feature f : features) if (type.isInstance(f)) return (T) f;
        throw new IllegalArgumentException(type.getName());
    }

    /** Runs in order on one worker thread. */
    Future<?> work(Job job) { return submit(work, job); }

    /** Runs beside other slow jobs: queries, pictures. */
    Future<?> workSlow(Job job) { return submit(slow, job); }

    /** For jobs that mostly wait for the network, so that they never hold up the others. */
    Future<?> workWeb(Job job) { return submit(web, job); }

    private static Future<?> submit(ExecutorService on, Job job) {
        if (on.isShutdown()) return java.util.concurrent.CompletableFuture.completedFuture(null);
        return on.submit((Callable<Void>) () -> {
            try { job.run(); } catch (Exception e) { android.util.Log.w("quark", e); }
            return null;
        });
    }

    void send(int code, Bridge.Out data) { view.postEvent(code, data.toByteArray()); }

    void receive(int code, Bridge.In in) {
        int f = code / 100;
        if (f < features.length) work(() -> features[f].receive(code, in));
    }

    void open(String key, String data) {
        for (Feature f : features) if (f.open(key, data)) return;
        Toast.makeText(this, key, Toast.LENGTH_SHORT).show();
    }

    boolean launch(Intent i) {
        try { startActivity(i); return true; }
        catch (ActivityNotFoundException | SecurityException e) {
            int id = getResources().getIdentifier("error_activity_not_found", "string", getPackageName());
            Toast.makeText(this, id != 0 ? getString(id) : e.getMessage(), Toast.LENGTH_SHORT).show();
            return false;
        }
    }

    Bitmap picture(String key, int w, int h) throws Exception {
        for (Feature f : features) { Bitmap b = f.picture(key, w, h); if (b != null) return b; }
        return null;
    }

    void systemChanged() { for (Feature f : features) f.systemChanged(); }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Bridge.home = this;
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        else getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        view = new BloodView(this, BloodView.Blending.SRGB, BloodView.SurfaceMode.TRANSLUCENT);
        view.setId(1);
        FrameLayout root = new FrameLayout(this) {
            // Android works this out from layout positions, so a widget moved by translation would be cut off.
            @Override public boolean gatherTransparentRegion(Region region) {
                if (region != null) region.setEmpty();
                return false;
            }
        };
        root.addView(view);
        layer = new FrameLayout(this);
        root.addView(layer);
        setContentView(root);
        for (Feature f : features) f.create();
        if (state == null) opened(getIntent());
    }

    @Override protected void onStart() { super.onStart(); for (Feature f : features) f.start(); }
    @Override protected void onResume() { super.onResume(); shown = true; for (Feature f : features) f.resume(); }
    @Override protected void onPause() { for (Feature f : features) f.pause(); super.onPause(); }
    @Override protected void onStop() { shown = false; for (Feature f : features) f.stop(); super.onStop(); }

    @Override protected void onDestroy() {
        for (Feature f : features) f.destroy();
        if (Bridge.home == this) Bridge.home = null;
        work.shutdown();
        slow.shutdownNow();
        web.shutdownNow();
        super.onDestroy();
    }

    private void opened(Intent i) {
        if (Intent.ACTION_VIEW.equals(i.getAction()) && i.getData() != null) feature(SettingsHost.class).open(i.getData());
    }

    /** The home button, while Quark is already open. */
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        opened(intent);
        if (Intent.ACTION_MAIN.equals(intent.getAction())) send(HOME, new Bridge.Out().u32(shown ? 1 : 0));
    }

    @Override public void onConfigurationChanged(Configuration c) { super.onConfigurationChanged(c); systemChanged(); }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) { systemChanged(); }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        for (Feature f : features) if (f.result(request, result, data)) return;
        systemChanged();
    }
}
