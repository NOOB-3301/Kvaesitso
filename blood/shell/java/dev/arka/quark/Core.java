package dev.arka.quark;

import android.Manifest;
import android.app.WallpaperColors;
import android.app.WallpaperManager;
import android.app.role.RoleManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.icu.util.LocaleData;
import android.icu.util.ULocale;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;

/** Services every feature uses: saved files, translations, HTTP, pictures, intents, permissions, phone state. */
final class Core extends Feature {
    private static final int READY = 1, OPEN = 2, SAVE = 3, HTTP = 4, IMAGE = 5, INTENT = 6, TOAST = 7, PERMISSION = 8;
    private static final int FILES = 1, STRINGS = 2, HTTP_REPLY = 3, PICTURE = 4, SYSTEM = 5;
    private static final int MAX_BODY = 8 << 20;
    private static final String AGENT = "Quark/1.0 (Android)";

    /** Blood drops messages until it has a surface. Only touched on the worker thread. */
    boolean ready;
    private final Map<String, Future<?>> requests = new ConcurrentHashMap<>();
    private final BroadcastReceiver changes = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { home.systemChanged(); }
    };

    Core(Home home) { super(home); }

    @Override void create() {
        IntentFilter f = new IntentFilter(Intent.ACTION_TIME_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        f.addAction(Intent.ACTION_LOCALE_CHANGED);
        f.addAction(Intent.ACTION_WALLPAPER_CHANGED);
        home.registerReceiver(changes, f);
    }

    @Override void destroy() { home.unregisterReceiver(changes); }

    @Override void resume() { home.systemChanged(); }

    @Override void systemChanged() { home.work(() -> { if (ready) { sendStrings(); sendSystem(); } }); }

    @Override void receive(int code, Bridge.In in) throws Exception {
        switch (code) {
            case READY: ready = true; sentStrings = ""; sendStrings(); sendSystem(); sendFiles(); home.feature(SettingsHost.class).offer(); break;
            case OPEN: {
                String key = in.text(), data = in.text();
                home.runOnUiThread(() -> home.open(key, data));
                break;
            }
            case SAVE: save(in.text(), in.blob()); break;
            case HTTP: http(in.u32(), in.text(), in.text(), in.text(), in.text(), in.blob()); break;
            case IMAGE: while (in.more()) { String key = in.text(); if (key.startsWith("url:")) home.workWeb(() -> sendPicture(key)); else home.workSlow(() -> sendPicture(key)); } break;
            case INTENT: {
                Intent i = intent(in.text(), in.text(), in.text());
                home.runOnUiThread(() -> home.launch(i));
                break;
            }
            case TOAST: { String t = in.text(); home.runOnUiThread(() -> Toast.makeText(home, t, Toast.LENGTH_SHORT).show()); break; }
            case PERMISSION: { String group = in.text(); home.runOnUiThread(() -> ask(group)); break; }
            default: break;
        }
    }

    // Saved files

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "quark");
        d.mkdirs();
        return d;
    }

    /** Replaces the file in one step, so a crash or full disk leaves the old one. */
    private synchronized void save(String name, byte[] text) throws IOException {
        File target = new File(dir(home), name), part = new File(dir(home), name + ".part");
        if (!target.getCanonicalFile().getParentFile().equals(dir(home).getCanonicalFile())) throw new IOException("bad file name " + name);
        try (FileOutputStream out = new FileOutputStream(part)) { out.write(text); out.getFD().sync(); }
        Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    void sendFiles() throws IOException {
        Bridge.Out out = new Bridge.Out(1 << 16);
        File[] all = dir(home).listFiles((d, n) -> !n.endsWith(".part"));
        if (all != null) for (File f : all) if (f.isFile()) out.text(f.getName()).blob(Files.readAllBytes(f.toPath()));
        home.send(FILES, out);
    }

    // Translations: English first, then the closest language over it.

    private String sentStrings = "";

    private synchronized void sendStrings() throws IOException {
        Locale l = home.getResources().getConfiguration().getLocales().get(0);
        if (l.toLanguageTag().equals(sentStrings)) return;
        sentStrings = l.toLanguageTag();
        String lang = l.getLanguage().equals("he") ? "iw" : l.getLanguage().equals("id") ? "in" : l.getLanguage();
        Map<String, String> all = new LinkedHashMap<>();
        for (String name : new String[] {"en", lang, lang + "-" + l.getCountry()}) {
            try (InputStream in = home.getAssets().open("strings/" + name)) {
                String[] parts = new String(readAll(in, MAX_BODY), StandardCharsets.UTF_8).split("\0", -1);
                for (int i = 0; i + 1 < parts.length; i += 2) all.put(parts[i], parts[i + 1]);
            } catch (java.io.FileNotFoundException none) { /* no such translation */ }
        }
        Bridge.Out out = new Bridge.Out(1 << 16);
        all.forEach((k, v) -> out.text(k).text(v));
        home.send(STRINGS, out);
    }

    // Phone state

    private void sendSystem() {
        long now = System.currentTimeMillis();
        Configuration conf = home.getResources().getConfiguration();
        Locale l = conf.getLocales().get(0);
        int flags = DateFormat.is24HourFormat(home) ? 1 : 0;
        if ((conf.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES) flags |= 2;
        if (LocaleData.getMeasurementSystem(ULocale.forLocale(l)) != LocaleData.MeasurementSystem.SI) flags |= 4;
        if (wallpaperIsLight()) flags |= 8;
        Bridge.Out out = new Bridge.Out().i64(now).u32(TimeZone.getDefault().getOffset(now) / 1000).text(l.toLanguageTag()).u32(flags);
        if (Build.VERSION.SDK_INT >= 31) {
            String[] tones = {"0", "10", "50", "100", "200", "300", "400", "500", "600", "700", "800", "900", "1000"};
            out.u32(5 * tones.length);
            for (String p : new String[] {"accent1", "accent2", "accent3", "neutral1", "neutral2"})
                for (String t : tones) out.u32(home.getColor(home.getResources().getIdentifier("system_" + p + "_" + t, "color", "android")));
        } else out.u32(0);
        List<String> granted = new ArrayList<>();
        for (String g : new String[] {"contacts", "calendar", "location", "files", "notifications", "shortcuts", "tasks", "call"}) if (granted(g)) granted.add(g);
        out.u32(granted.size());
        for (String g : granted) out.text(g);
        home.send(SYSTEM, out);
    }

    private boolean wallpaperIsLight() {
        WallpaperColors c = WallpaperManager.getInstance(home).getWallpaperColors(WallpaperManager.FLAG_SYSTEM);
        if (c == null) return false;
        if (Build.VERSION.SDK_INT >= 31) return (c.getColorHints() & WallpaperColors.HINT_SUPPORTS_DARK_TEXT) != 0;
        return c.getPrimaryColor().luminance() > 0.5f;
    }

    // Permissions

    boolean granted(String group) {
        switch (group) {
            case "files": if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager(); break;
            case "notifications": {
                String on = Settings.Secure.getString(home.getContentResolver(), "enabled_notification_listeners");
                return on != null && on.contains(home.getPackageName() + "/");
            }
            case "shortcuts": return home.getSystemService(LauncherApps.class).hasShortcutHostPermission();
            case "location": return has(Manifest.permission.ACCESS_COARSE_LOCATION) || has(Manifest.permission.ACCESS_FINE_LOCATION);
            default: break;
        }
        for (String p : permissions(group)) if (!has(p)) return false;
        return true;
    }

    private boolean has(String permission) { return home.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED; }

    private static String[] permissions(String group) {
        switch (group) {
            case "contacts": return new String[] {Manifest.permission.READ_CONTACTS};
            case "calendar": return new String[] {Manifest.permission.READ_CALENDAR};
            case "location": return new String[] {Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION};
            case "files": return new String[] {Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE};
            case "tasks": return new String[] {"org.tasks.permission.READ_TASKS"};
            case "call": return new String[] {Manifest.permission.CALL_PHONE};
            default: throw new IllegalArgumentException(group);
        }
    }

    private void ask(String group) {
        if (group.equals("notifications")) home.launch(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        else if (group.equals("shortcuts")) {
            if (Build.VERSION.SDK_INT >= 29) home.startActivityForResult(home.getSystemService(RoleManager.class).createRequestRoleIntent(RoleManager.ROLE_HOME), 1);
            else home.launch(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
        } else if (group.equals("files") && Build.VERSION.SDK_INT >= 30)
            home.launch(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + home.getPackageName())));
        else home.requestPermissions(permissions(group), 1);
    }

    // Intents

    /** Extras are `name=value` lines; true, false and whole numbers get those types, `s:` forces text. */
    static Intent intent(String action, String uri, String extras) {
        Intent i = new Intent(action);
        if (!uri.isEmpty()) i.setData(Uri.parse(uri));
        for (String line : extras.split("\n")) {
            int eq = line.indexOf('=');
            if (eq < 1) continue;
            String name = line.substring(0, eq), v = line.substring(eq + 1);
            if (v.startsWith("s:")) i.putExtra(name, v.substring(2));
            else if (v.equals("true") || v.equals("false")) i.putExtra(name, v.equals("true"));
            else if (v.matches("-?\\d{1,9}")) i.putExtra(name, Integer.parseInt(v));
            else if (v.matches("-?\\d{10,18}")) i.putExtra(name, Long.parseLong(v));
            else i.putExtra(name, v);
        }
        return i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    // HTTP

    /** Waits first, so that typing on replaces the request before it is sent. An empty address only stops the one before. */
    private void http(int wait, String tag, String method, String url, String headers, byte[] body) {
        Future<?> old = requests.remove(tag);
        if (old != null) old.cancel(true);
        if (url.isEmpty()) return;
        requests.put(tag, home.workWeb(() -> {
            if (wait > 0) try { Thread.sleep(wait); } catch (InterruptedException replaced) { return; }
            int status = 0;
            String from = url;
            byte[] reply = new byte[0];
            try {
                HttpURLConnection c = connect(url);
                c.setRequestMethod(method);
                for (String h : headers.split("\n")) {
                    int colon = h.indexOf(':');
                    if (colon > 0) c.setRequestProperty(h.substring(0, colon).trim(), h.substring(colon + 1).trim());
                }
                // Claude thinks before it answers.
                if (body.length > 0) { c.setReadTimeout(120_000); c.setDoOutput(true); c.getOutputStream().write(body); }
                try {
                    int s = c.getResponseCode();
                    InputStream in = s >= 400 ? c.getErrorStream() : c.getInputStream();
                    if (in != null) try (InputStream i = in) { reply = readAll(i, MAX_BODY); }
                    status = s;
                    from = c.getURL().toString();
                } finally { c.disconnect(); }
            } catch (IOException | RuntimeException e) { android.util.Log.i("quark", "no answer for " + tag + ": " + e.getClass().getSimpleName()); }
            if (Thread.interrupted()) return;
            home.send(HTTP_REPLY, new Bridge.Out(reply.length + 64).text(tag).text(url).text(from).u32(status).blob(reply));
        }));
    }

    static HttpURLConnection connect(String url) throws IOException {
        if (!url.startsWith("https://") && !url.startsWith("http://")) throw new IOException("not a web address");
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(15_000);
        c.setRequestProperty("User-Agent", AGENT);
        return c;
    }

    static byte[] readAll(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int n; (n = in.read(buf)) > 0; ) {
            if (out.size() + n > limit) throw new IOException("answer too large");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    // Pictures. Keys end in @<width>x<height> in dp.

    private void sendPicture(String sized) {
        int at = sized.lastIndexOf('@'), x = sized.lastIndexOf('x');
        float density = home.getResources().getDisplayMetrics().density;
        int w = Math.max(1, Math.round(Integer.parseInt(sized.substring(at + 1, x)) * density));
        int h = Math.max(1, Math.round(Integer.parseInt(sized.substring(x + 1)) * density));
        Bitmap b = null;
        try { b = home.picture(sized.substring(0, at), w, h); }
        catch (Exception | OutOfMemoryError e) { android.util.Log.i("quark", "no picture for " + sized.substring(0, Math.max(0, sized.indexOf(':'))) + ": " + e.getClass().getSimpleName()); }
        if (b == null) { home.send(PICTURE, new Bridge.Out().text(sized).u32(0).u32(0).u32(0)); return; }
        home.send(PICTURE, new Bridge.Out(b.getWidth() * b.getHeight() * 4 + 256).text(sized).u32(b.getWidth()).u32(b.getHeight()).blob(pixels(b)));
    }

    @Override Bitmap picture(String key, int w, int h) throws Exception {
        if (key.startsWith("res:")) {
            int hash = key.indexOf('#');
            int id = home.getResources().getIdentifier(key.substring(4, hash), "drawable", home.getPackageName());
            if (id == 0) return null;
            Drawable d = home.getDrawable(id).mutate();
            d.setTint(0xFF000000 | Integer.parseInt(key.substring(hash + 1), 16));
            return draw(d, w, h);
        }
        if (key.startsWith("url:")) {
            HttpURLConnection c = connect(key.substring(4));
            try (InputStream in = c.getInputStream()) { return decode(readAll(in, MAX_BODY), w, h); }
            finally { c.disconnect(); }
        }
        return null;
    }

    static Bitmap draw(Drawable d, int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        d.setBounds(0, 0, w, h);
        d.draw(new Canvas(b));
        return b;
    }

    /** Decodes and center-crops to exactly w by h. */
    static Bitmap decode(byte[] data, int w, int h) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        if (o.outWidth <= 0) return null;
        o.inSampleSize = 1;
        while (o.outWidth / (o.inSampleSize * 2) >= w && o.outHeight / (o.inSampleSize * 2) >= h) o.inSampleSize *= 2;
        o.inJustDecodeBounds = false;
        return crop(BitmapFactory.decodeByteArray(data, 0, data.length, o), w, h);
    }

    static Bitmap crop(Bitmap b, int w, int h) {
        return b == null ? null : android.media.ThumbnailUtils.extractThumbnail(b, w, h);
    }

    /** Straight-alpha RGBA, which is what the renderer takes. */
    static byte[] pixels(Bitmap bitmap) {
        if (bitmap.getConfig() == Bitmap.Config.HARDWARE) bitmap = bitmap.copy(Bitmap.Config.ARGB_8888, false);
        int w = bitmap.getWidth(), h = bitmap.getHeight();
        int[] argb = new int[w * h];
        bitmap.getPixels(argb, 0, w, 0, 0, w, h);
        byte[] rgba = new byte[argb.length * 4];
        for (int i = 0; i < argb.length; i++) {
            int c = argb[i];
            rgba[i * 4] = (byte) (c >> 16);
            rgba[i * 4 + 1] = (byte) (c >> 8);
            rgba[i * 4 + 2] = (byte) c;
            rgba[i * 4 + 3] = (byte) (c >> 24);
        }
        return rgba;
    }
}
