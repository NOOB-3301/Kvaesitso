package dev.arka.quark;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.icu.text.DateFormat;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.CalendarContract;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

/** Clock parts, media, the agenda and other apps' widgets (codes 600 to 699). */
final class Widgets extends Feature {
    private static final int WATCH = 600, PLACE = 602, LIST = 610, ADD = 611, REMOVE = 612, CONFIGURE = 613, MEDIA = 614, EVENT = 615;
    private static final int STATUS = 600, SONG = 601, AGENDA = 604, PROVIDERS = 610, ADDED = 611;
    private static final int BIND = 601, SETUP = 602;
    private static final long DAY = 86400000L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<Integer, Slot> slots = new HashMap<>();
    private AppWidgetManager manager;
    private AppWidgetHost host;
    private boolean resumed, seconds;
    /** The widget waiting for the user's permission or setup, and its page. */
    private int pendingId = -1, pendingPage;
    private MediaController player;
    private Bitmap art;
    private int artNumber;

    private final BroadcastReceiver ticks = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { home.work(Widgets.this::sendStatus); }
    };
    private final Runnable second = new Runnable() {
        @Override public void run() {
            if (!resumed || !seconds) return;
            home.work(Widgets.this::sendStatus);
            main.postDelayed(this, 1000 - System.currentTimeMillis() % 1000);
        }
    };
    private final MediaController.Callback playing = new MediaController.Callback() {
        @Override public void onMetadataChanged(MediaMetadata m) { sendSong(); }
        @Override public void onPlaybackStateChanged(PlaybackState s) { sendSong(); }
        @Override public void onSessionDestroyed() { choosePlayer(); }
    };
    private final MediaSessionManager.OnActiveSessionsChangedListener sessions = list -> choosePlayer();

    Widgets(Home home) { super(home); }

    @Override void create() {
        manager = AppWidgetManager.getInstance(home);
        host = new AppWidgetHost(home, 1024);
    }

    @Override void start() { host.startListening(); }
    @Override void stop() { host.stopListening(); }

    @Override void resume() {
        resumed = true;
        IntentFilter f = new IntentFilter(Intent.ACTION_TIME_TICK);
        f.addAction(Intent.ACTION_TIME_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        f.addAction(Intent.ACTION_BATTERY_CHANGED);
        f.addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED);
        home.registerReceiver(ticks, f);
        main.removeCallbacks(second);
        main.post(second);
        listenToPlayers();
        home.work(this::sendAgenda);
    }

    @Override void pause() {
        resumed = false;
        home.unregisterReceiver(ticks);
        main.removeCallbacks(second);
        try { home.getSystemService(MediaSessionManager.class).removeOnActiveSessionsChangedListener(sessions); } catch (RuntimeException e) { /* never listened */ }
    }

    @Override void destroy() { if (player != null) player.unregisterCallback(playing); }

    @Override void systemChanged() { home.work(this::sendAgenda); }

    @Override void receive(int code, Bridge.In in) {
        switch (code) {
            case WATCH: seconds = in.u32() == 1; sendStatus(); sendAgenda(); home.runOnUiThread(() -> { main.removeCallbacks(second); main.post(second); listenToPlayers(); }); break;
            case PLACE: {
                int top = in.u32();
                List<int[]> at = new ArrayList<>();
                while (in.more()) at.add(new int[] {in.u32(), in.u32(), in.u32(), in.u32(), in.u32()});
                home.runOnUiThread(() -> place(top, at));
                break;
            }
            case LIST: sendProviders(); break;
            case ADD: { ComponentName c = ComponentName.unflattenFromString(in.text()); int page = in.u32(); home.runOnUiThread(() -> add(c, page)); break; }
            case REMOVE: { int id = in.u32(); home.runOnUiThread(() -> { Slot s = slots.remove(id); if (s != null) home.layer.removeView(s); host.deleteAppWidgetId(id); }); break; }
            case CONFIGURE: { int id = in.u32(); home.runOnUiThread(() -> setUp(id, 0)); break; }
            case MEDIA: { String what = in.text(); home.runOnUiThread(() -> media(what)); break; }
            case EVENT: {
                Uri uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, Long.parseLong(in.text().split(":")[0]));
                home.runOnUiThread(() -> home.launch(new Intent(Intent.ACTION_VIEW, uri)));
                break;
            }
        }
    }

    // Clock parts

    private static String format(String skeleton, long at) { return DateFormat.getInstanceForSkeleton(skeleton, Locale.getDefault()).format(new Date(at)); }

    private void sendStatus() {
        long now = System.currentTimeMillis();
        AlarmManager.AlarmClockInfo a = home.getSystemService(AlarmManager.class).getNextAlarmClock();
        // An alarm further away than this is not worth the room.
        String alarm = a == null || a.getTriggerTime() - now > DAY ? "" : android.text.format.DateFormat.getTimeFormat(home).format(new Date(a.getTriggerTime()));
        Intent b = home.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        int level = 101, charging = 0, minutes = 0;
        if (b != null && b.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)) {
            level = 100 * b.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) / Math.max(b.getIntExtra(BatteryManager.EXTRA_SCALE, 100), 1);
            charging = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0 ? 1 : 0;
            long left = home.getSystemService(BatteryManager.class).computeChargeTimeRemaining();
            if (left > 0) minutes = (int) (left / 60000);
        }
        home.send(STATUS, new Bridge.Out().i64(now).text(format("EEEEMMMMdyyyy", now)).text(format("EEEMMMMd", now)).text(alarm).u32(level).u32(charging).u32(minutes));
    }

    // Media, only with notification access

    private void listenToPlayers() {
        if (!home.feature(Core.class).granted("notifications")) return;
        MediaSessionManager m = home.getSystemService(MediaSessionManager.class);
        try {
            m.removeOnActiveSessionsChangedListener(sessions);
            m.addOnActiveSessionsChangedListener(sessions, new ComponentName(home, NotificationService.class));
            choosePlayer();
        } catch (SecurityException e) { /* access was taken away */ }
    }

    private void choosePlayer() {
        MediaController best = null;
        try {
            for (MediaController c : home.getSystemService(MediaSessionManager.class).getActiveSessions(new ComponentName(home, NotificationService.class))) {
                PlaybackState s = c.getPlaybackState();
                if (best == null || (s != null && s.getState() == PlaybackState.STATE_PLAYING)) best = c;
                if (s != null && s.getState() == PlaybackState.STATE_PLAYING) break;
            }
        } catch (SecurityException e) { return; }
        if (player != null) player.unregisterCallback(playing);
        // Without a player the last song stays, like in the old app.
        if (best == null) return;
        player = best;
        player.registerCallback(playing, main);
        sendSong();
    }

    private void sendSong() {
        MediaMetadata m = player == null ? null : player.getMetadata();
        PlaybackState s = player == null ? null : player.getPlaybackState();
        if (m == null) return;
        Bitmap b = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (b == null) b = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (b == null || art == null || !b.sameAs(art)) artNumber++;
        art = b;
        boolean on = s != null && s.getState() == PlaybackState.STATE_PLAYING;
        long now = System.currentTimeMillis();
        long at = s == null ? 0 : s.getPosition() + (on ? android.os.SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime() : 0);
        String artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST);
        home.send(SONG, new Bridge.Out().text(m.getString(MediaMetadata.METADATA_KEY_TITLE)).text(artist != null ? artist : m.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST))
                .text(m.getString(MediaMetadata.METADATA_KEY_ALBUM)).text(b == null ? "" : "art:" + artNumber).u32(on ? 1 : 0).i64(at).i64(m.getLong(MediaMetadata.METADATA_KEY_DURATION)).i64(now));
    }

    @Override Bitmap picture(String key, int w, int h) {
        Bitmap b = art;
        return key.startsWith("art:") && b != null ? Bitmap.createScaledBitmap(b, w, h, true) : null;
    }

    private void media(String what) {
        if (what.equals("ask")) { home.launch(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")); return; }
        if (what.equals("ask_calendar")) { home.requestPermissions(new String[] {android.Manifest.permission.READ_CALENDAR}, 0); return; }
        if (player == null) return;
        MediaController.TransportControls c = player.getTransportControls();
        PlaybackState s = player.getPlaybackState();
        switch (what) {
            case "previous": c.skipToPrevious(); break;
            case "next": c.skipToNext(); break;
            case "toggle": if (s != null && s.getState() == PlaybackState.STATE_PLAYING) c.pause(); else c.play(); break;
            case "open": {
                Intent i = home.getPackageManager().getLaunchIntentForPackage(player.getPackageName());
                if (i != null) home.launch(i);
            }
        }
    }

    // Agenda: the next two weeks

    private void sendAgenda() {
        Bridge.Out out = new Bridge.Out();
        if (home.feature(Core.class).granted("calendar")) {
            long now = System.currentTimeMillis();
            Uri uri = CalendarContract.Instances.CONTENT_URI.buildUpon().appendPath("" + now).appendPath("" + (now + 14 * DAY)).build();
            String[] cols = {CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.TITLE,
                    CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.DISPLAY_COLOR};
            java.text.DateFormat clock = android.text.format.DateFormat.getTimeFormat(home);
            try (Cursor c = home.getContentResolver().query(uri, cols, CalendarContract.Instances.VISIBLE + "=1", null, CalendarContract.Instances.BEGIN + " ASC")) {
                for (int n = 0; c != null && n < 40 && c.moveToNext(); n++) {
                    boolean all = c.getInt(5) != 0;
                    // All-day events are stored in UTC.
                    long begin = c.getLong(1) - (all ? TimeZone.getDefault().getOffset(c.getLong(1)) : 0);
                    String time = all ? "" : clock.format(new Date(c.getLong(1))) + " – " + clock.format(new Date(c.getLong(2)));
                    out.text(c.getLong(0) + ":" + c.getLong(1)).text(format("EEEEMMMMd", Math.max(begin, now))).text(time).text(c.getString(3)).text(c.getString(4)).u32(c.getInt(6));
                }
            } catch (RuntimeException e) { android.util.Log.w("quark", e); }
        }
        home.send(AGENDA, out);
    }

    // Other apps' widgets

    private void sendProviders() {
        List<String[]> all = new ArrayList<>();
        float d = home.getResources().getDisplayMetrics().density;
        for (AppWidgetProviderInfo p : manager.getInstalledProviders()) {
            String app;
            try { app = home.getPackageManager().getApplicationInfo(p.provider.getPackageName(), 0).loadLabel(home.getPackageManager()).toString(); }
            catch (android.content.pm.PackageManager.NameNotFoundException e) { continue; }
            all.add(new String[] {p.provider.flattenToString(), p.loadLabel(home.getPackageManager()), app, "" + Math.round(p.minWidth / d), "" + Math.round(p.minHeight / d)});
        }
        all.sort((a, b) -> { int c = String.CASE_INSENSITIVE_ORDER.compare(a[2], b[2]); return c != 0 ? c : String.CASE_INSENSITIVE_ORDER.compare(a[1], b[1]); });
        Bridge.Out out = new Bridge.Out(4096);
        for (String[] p : all) out.text(p[0]).text(p[1]).text(p[2]).u32(Integer.parseInt(p[3])).u32(Integer.parseInt(p[4]));
        home.send(PROVIDERS, out);
    }

    private void add(ComponentName provider, int page) {
        int id = host.allocateAppWidgetId();
        pendingId = id;
        pendingPage = page;
        if (manager.bindAppWidgetIdIfAllowed(id, provider)) { setUpNew(); return; }
        home.startActivityForResult(new Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider), BIND);
    }

    private void setUpNew() {
        AppWidgetProviderInfo p = manager.getAppWidgetInfo(pendingId);
        boolean optional = p != null && Build.VERSION.SDK_INT >= 28 && (p.widgetFeatures & AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL) != 0;
        if (p == null || p.configure == null || optional || !setUp(pendingId, SETUP)) finishAdding();
    }

    private boolean setUp(int id, int request) {
        AppWidgetProviderInfo p = manager.getAppWidgetInfo(id);
        if (p == null || p.configure == null) return false;
        try { host.startAppWidgetConfigureActivityForResult(home, id, 0, request, null); return true; }
        catch (RuntimeException e) { android.util.Log.w("quark", e); return false; }
    }

    private void finishAdding() {
        AppWidgetProviderInfo p = manager.getAppWidgetInfo(pendingId);
        if (p != null) {
            int high = Math.max(Math.round(p.minHeight / home.getResources().getDisplayMetrics().density), 64);
            home.send(ADDED, new Bridge.Out().u32(pendingId).u32(high).u32(pendingPage));
        }
        pendingId = -1;
    }

    @Override boolean result(int request, int result, Intent data) {
        if (request != BIND && request != SETUP) return false;
        if (pendingId == -1) return true;
        if (result != android.app.Activity.RESULT_OK) { host.deleteAppWidgetId(pendingId); pendingId = -1; }
        else if (request == BIND) setUpNew();
        else finishAdding();
        return true;
    }

    /** Moves the hosted views to where Blood left room; `top` is the lowest point of the search bar. */
    private void place(int top, List<int[]> at) {
        float d = home.getResources().getDisplayMetrics().density;
        Set<Integer> shown = new HashSet<>();
        for (int[] r : at) {
            int id = r[0], w = Math.round(r[3] / 16f * d), h = Math.round(r[4] / 16f * d);
            float y = r[2] / 16f * d;
            Slot s = slots.get(id);
            if (s == null) {
                AppWidgetProviderInfo p = manager.getAppWidgetInfo(id);
                if (p == null) continue;
                s = new Slot(home.getApplicationContext());
                s.widget = host.createView(home.getApplicationContext(), id, p);
                s.widget.setPadding(0, 0, 0, 0);
                s.addView(s.widget, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                home.layer.addView(s, new FrameLayout.LayoutParams(w, h));
                slots.put(id, s);
            }
            ViewGroup.LayoutParams p = s.getLayoutParams();
            if (p.width != w || p.height != h || !s.sized) {
                p.width = w; p.height = h;
                s.setLayoutParams(p);
                s.sized = true;
                s.widget.updateAppWidgetSize(new Bundle(), Math.round(w / d), Math.round(h / d), Math.round(w / d), Math.round(h / d));
            }
            s.setTranslationX(r[1] / 16f * d);
            s.setTranslationY(y);
            int cut = Math.round(top * d - y);
            s.setClipBounds(cut > 0 ? new Rect(0, Math.min(cut, h), w, h) : null);
            s.setVisibility(View.VISIBLE);
            shown.add(id);
        }
        for (Map.Entry<Integer, Slot> e : slots.entrySet()) if (!shown.contains(e.getKey())) e.getValue().setVisibility(View.INVISIBLE);
    }

    /** Holds one widget. Drags the widget cannot use itself scroll the page below. */
    private final class Slot extends FrameLayout {
        AppWidgetHostView widget;
        boolean sized;
        private float downX, downY;
        private final int slop = ViewConfiguration.get(home).getScaledTouchSlop();

        Slot(Context c) { super(c); }

        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { downX = e.getX(); downY = e.getY(); }
            if (e.getActionMasked() != MotionEvent.ACTION_MOVE) return false;
            float dx = e.getX() - downX, dy = e.getY() - downY;
            if (Math.hypot(dx, dy) < slop) return false;
            if (Math.abs(dy) > Math.abs(dx) && scrolls(widget, e.getX(), e.getY(), dy > 0 ? -1 : 1)) return false;
            MotionEvent down = MotionEvent.obtain(e);
            down.setAction(MotionEvent.ACTION_DOWN);
            down.setLocation(downX, downY);
            pass(down);
            down.recycle();
            return true;
        }

        @Override public boolean onTouchEvent(MotionEvent e) { pass(e); return true; }

        private void pass(MotionEvent e) {
            MotionEvent copy = MotionEvent.obtain(e);
            copy.offsetLocation(getTranslationX(), getTranslationY());
            home.view.onTouchEvent(copy);
            copy.recycle();
        }

        private boolean scrolls(View v, float x, float y, int direction) {
            if (x < 0 || y < 0 || x > v.getWidth() || y > v.getHeight()) return false;
            if (v.canScrollVertically(direction)) return true;
            if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
                View c = ((ViewGroup) v).getChildAt(i);
                if (c.getVisibility() == VISIBLE && scrolls(c, x - c.getLeft() + v.getScrollX(), y - c.getTop() + v.getScrollY(), direction)) return true;
            }
            return false;
        }
    }
}
