package dev.arka.quark;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.SystemClock;

import java.io.IOException;
import java.text.DateFormatSymbols;
import java.util.List;
import java.util.Locale;

/** Location and pictures for the weather (700 to 799). */
final class Weather extends Feature {
    private static final int LOCATE = 700, LOCATED = 700;
    private static final long RECENT_NS = 30L * 60 * 1_000_000_000;

    Weather(Home home) { super(home); }

    /** Finds the phone if asked to; the given place is what is used otherwise, or if it cannot be found. */
    @Override void receive(int code, Bridge.In in) {
        if (code != LOCATE) return;
        boolean find = in.u32() == 1;
        String lat = in.text(), lon = in.text();
        if (!find || !home.feature(Core.class).granted("location")) { home.workWeb(() -> reply(lat, lon)); return; }
        LocationManager m = home.getSystemService(LocationManager.class);
        Location best = null;
        String on = null;
        try {
            for (String p : m.getProviders(true)) {
                Location l = m.getLastKnownLocation(p);
                if (l != null && (best == null || l.getElapsedRealtimeNanos() > best.getElapsedRealtimeNanos())) best = l;
            }
            for (String p : new String[] {"fused", LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER})
                if (on == null && m.getAllProviders().contains(p) && m.isProviderEnabled(p)) on = p;
            Location known = best;
            boolean recent = known != null && SystemClock.elapsedRealtimeNanos() - known.getElapsedRealtimeNanos() < RECENT_NS;
            if (!recent && on != null && Build.VERSION.SDK_INT >= 30) {
                // This can take half a minute, or end with null, so the last known place comes first.
                m.getCurrentLocation(on, null, r -> home.workWeb(r::run), l -> { if (l != null) found(l, lat, lon); });
            }
        } catch (SecurityException | IllegalArgumentException e) { android.util.Log.w("quark", e); }
        Location l = best;
        home.workWeb(() -> found(l, lat, lon));
    }

    private void found(Location l, String lat, String lon) {
        if (l == null) reply(lat, lon);
        // Weather needs no more than about a kilometer, and the service no more than that about the user.
        else reply(String.format(Locale.ROOT, "%.2f", l.getLatitude()), String.format(Locale.ROOT, "%.2f", l.getLongitude()));
    }

    private void reply(String lat, String lon) {
        Bridge.Out out = new Bridge.Out().text(lat).text(lon).text(lat.isEmpty() || lon.isEmpty() ? "" : place(Double.parseDouble(lat), Double.parseDouble(lon)));
        DateFormatSymbols names = DateFormatSymbols.getInstance();
        for (int i = 1; i <= 7; i++) out.text(names.getShortWeekdays()[i]);
        for (String half : names.getAmPmStrings()) out.text(half);
        home.send(LOCATED, out);
    }

    private String place(double lat, double lon) {
        try {
            List<Address> all = Geocoder.isPresent() ? new Geocoder(home).getFromLocation(lat, lon, 1) : null;
            if (all != null && !all.isEmpty()) {
                Address a = all.get(0);
                String town = a.getLocality() != null ? a.getLocality() : a.getSubAdminArea() != null ? a.getSubAdminArea() : a.getAdminArea();
                if (town != null) return a.getCountryCode() != null ? town + ", " + a.getCountryCode() : town;
            }
        } catch (IOException | IllegalArgumentException e) { android.util.Log.i("quark", "no name for the place: " + e.getClass().getSimpleName()); }
        return String.format(Locale.getDefault(), "%.2f°%s %.2f°%s", Math.abs(lat), lat >= 0 ? "N" : "S", Math.abs(lon), lon >= 0 ? "E" : "W");
    }

    /** {@code weather:<kind>:<1 at night>:<sky color>:<cloud color>:<rain color>}, drawn on a 24 by 24 grid. */
    @Override Bitmap picture(String key, int w, int h) {
        if (!key.startsWith("weather:")) return null;
        String[] k = key.split(":");
        String kind = k[1];
        boolean night = k[2].equals("1");
        int sky = 0xFF000000 | Integer.parseInt(k[3], 16), cloud = 0xFF000000 | Integer.parseInt(k[4], 16), rain = 0xFF000000 | Integer.parseInt(k[5], 16);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.scale(w / 24f, h / 24f);
        if (kind.equals("clear") || kind.equals("partly")) {
            Drawable d = home.getDrawable(home.getResources().getIdentifier(night ? "dark_mode_24px_filled" : "light_mode_24px_filled", "drawable", home.getPackageName())).mutate();
            d.setTint(sky);
            if (kind.equals("clear")) d.setBounds(0, 0, 24, 24); else d.setBounds(7, 0, 24, 17);
            d.draw(c);
            if (kind.equals("clear")) return b;
        }
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(1.7f);
        boolean dry = kind.equals("partly") || kind.equals("cloudy");
        c.save();
        c.translate(0, dry ? 2 : -2);
        Path puff = new Path();
        puff.addCircle(7, 13.5f, 4.5f, Path.Direction.CW);
        puff.addCircle(12, 10, 5.5f, Path.Direction.CW);
        puff.addCircle(17.5f, 14, 4, Path.Direction.CW);
        puff.addRoundRect(6, 11, 18, 18, 3, 3, Path.Direction.CW);
        if (kind.equals("partly")) {
            // A gap between the cloud and the sun behind it.
            Paint gap = new Paint(Paint.ANTI_ALIAS_FLAG);
            gap.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR));
            gap.setStyle(Paint.Style.FILL_AND_STROKE);
            gap.setStrokeWidth(2.5f);
            c.scale(0.85f, 0.85f, 0, 20);
            c.drawPath(puff, gap);
        }
        p.setColor(cloud);
        c.drawPath(puff, p);
        c.restore();
        p.setColor(rain);
        int drops = kind.equals("rain1") ? 1 : kind.equals("rain2") || kind.equals("sleet") ? 2 : kind.equals("rain3") || kind.equals("snow") || kind.equals("hail") ? 3 : 0;
        for (int i = 0; i < drops; i++) {
            float x = 12 + (i - (drops - 1) / 2f) * 5;
            boolean ice = kind.equals("snow") || kind.equals("hail") || (kind.equals("sleet") && i == 1);
            if (ice) c.drawCircle(x, i % 2 == 0 ? 19.5f : 21.5f, 1.4f, p); else c.drawLine(x + 0.8f, 18.5f, x - 0.8f, 22, p);
        }
        if (kind.equals("storm")) {
            Path bolt = new Path();
            bolt.moveTo(13.5f, 14); bolt.lineTo(8.5f, 19.5f); bolt.lineTo(11.5f, 19.5f); bolt.lineTo(10, 24); bolt.lineTo(15.5f, 17.8f); bolt.lineTo(12.5f, 17.8f); bolt.close();
            p.setColor(night ? rain : sky);
            c.drawPath(bolt, p);
        }
        if (kind.equals("fog")) { p.setColor(cloud); c.drawLine(4, 19, 20, 19, p); c.drawLine(7, 22, 17, 22, p); }
        return b;
    }
}
