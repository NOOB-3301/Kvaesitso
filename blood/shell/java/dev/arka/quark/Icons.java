package dev.arka.quark;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.ColorSpace;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;

import org.json.JSONException;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/** Draws app icons the way the icon settings ask: shapes, icon packs, themed icons, custom choices. */
final class Icons {
    /** How to draw. `flags`: a adaptify legacy icons, t themed, f themed even without a monochrome layer. */
    static final class Look {
        final String shape, flags, pack, custom;
        final int fg, bg;

        Look(String shape, String flags, String pack, String colors, String custom) {
            this.shape = shape; this.flags = flags; this.pack = pack; this.custom = custom;
            fg = colors.length() == 12 ? 0xFF000000 | Integer.parseInt(colors.substring(0, 6), 16) : 0;
            bg = colors.length() == 12 ? 0xFF000000 | Integer.parseInt(colors.substring(6), 16) : 0;
        }
    }

    /** An icon pack's appfilter.xml. */
    private static final class Pack {
        Resources res;
        String pkg;
        final Map<String, String> icons = new HashMap<>(), calendars = new HashMap<>();
        final List<String> back = new ArrayList<>();
        String mask, upon;
        float scale = 1;

        Drawable drawable(String name) {
            int id = name == null ? 0 : res.getIdentifier(name, "drawable", pkg);
            return id == 0 ? null : res.getDrawable(id, null);
        }
    }

    private static final float LAYER = 1.5f;
    private final Context context;
    private final PackageManager pm;
    private final Map<String, Pack> packs = new ConcurrentHashMap<>();

    Icons(Context context) { this.context = context; pm = context.getPackageManager(); }

    Map<String, String> packs() {
        Map<String, String> found = new TreeMap<>();
        for (String action : new String[] {"org.adw.ActivityStarter.THEMES", "com.novalauncher.THEME", "app.lawnchair.icons.THEMED_ICON"})
            for (ResolveInfo r : pm.queryIntentActivities(new Intent(action), 0)) found.put(r.activityInfo.packageName, r.loadLabel(pm).toString());
        return found;
    }

    private Pack pack(String pkg) throws PackageManager.NameNotFoundException {
        String id = pkg + "/" + pm.getPackageInfo(pkg, 0).lastUpdateTime;
        Pack known = packs.get(id);
        if (known != null) return known;
        Pack p = new Pack();
        p.pkg = pkg;
        p.res = pm.getResourcesForApplication(pkg);
        try {
            int xml = p.res.getIdentifier("appfilter", "xml", pkg);
            if (xml != 0) read(p, p.res.getXml(xml));
            else try (InputStream in = p.res.getAssets().open("appfilter.xml")) {
                XmlPullParser x = XmlPullParserFactory.newInstance().newPullParser();
                x.setInput(in, "utf-8");
                read(p, x);
            }
        } catch (IOException | org.xmlpull.v1.XmlPullParserException e) { android.util.Log.w("quark", "unreadable icon pack " + pkg); }
        packs.put(id, p);
        return p;
    }

    private static void read(Pack p, XmlPullParser x) throws IOException, org.xmlpull.v1.XmlPullParserException {
        for (int e = x.getEventType(); e != XmlPullParser.END_DOCUMENT; e = x.next()) {
            if (e != XmlPullParser.START_TAG) continue;
            String c = x.getAttributeValue(null, "component"), d = x.getAttributeValue(null, "drawable");
            if (c != null && c.startsWith("ComponentInfo{")) c = c.substring(14, Math.max(14, c.length() - 1));
            ComponentName name = c == null ? null : ComponentName.unflattenFromString(c);
            switch (x.getName()) {
                case "item": if (name != null && d != null) p.icons.putIfAbsent(name.flattenToString(), d); break;
                case "calendar": { String prefix = x.getAttributeValue(null, "prefix"); if (name != null && prefix != null) p.calendars.put(name.flattenToString(), prefix); break; }
                case "iconback": for (int i = 0; i < x.getAttributeCount(); i++) p.back.add(x.getAttributeValue(i)); break;
                case "iconmask": if (x.getAttributeCount() > 0) p.mask = x.getAttributeValue(0); break;
                case "iconupon": if (x.getAttributeCount() > 0) p.upon = x.getAttributeValue(0); break;
                case "scale": try { p.scale = Float.parseFloat(x.getAttributeValue(null, "factor")); } catch (RuntimeException bad) { /* keep 1 */ } break;
                default: break;
            }
        }
    }

    /** The icon the user picked for an item, or null; `own` is the item's usual one. */
    Bitmap custom(Drawable own, Look look, int px) throws JSONException, PackageManager.NameNotFoundException {
        if (look.custom.isEmpty()) return null;
        JSONObject o = new JSONObject(look.custom);
        switch (o.optString("type")) {
            case "custom_icon_pack_icon2": case "custom_icon_pack_icon": {
                Pack p = pack(o.getString("icon_pack"));
                String name = o.optString("drawable");
                if (name.isEmpty()) {
                    String c = o.has("icon") ? o.getString("icon") : o.optString("package") + "/" + o.optString("activity");
                    ComponentName n = ComponentName.unflattenFromString(c);
                    name = n == null ? "" : p.icons.getOrDefault(n.flattenToString(), "");
                }
                Drawable d = p.drawable(name);
                return d == null ? null : render(d, look, px);
            }
            case "default_icon": return own == null ? null : render(own, new Look(look.shape, "", "", "", ""), px);
            case "force_themed_icon": return own == null ? null : render(own, new Look(look.shape, "tf", "", String.format("%06x%06x", look.fg & 0xFFFFFF, look.bg & 0xFFFFFF), ""), px);
            case "adaptified_legacy_icon": return own == null ? null : render(own, new Look(look.shape, "a", "", "", ""), px);
            case "custom_text_icon": return text(o.optString("text"), o.optInt("color"), look, px);
            default: return null;
        }
    }

    Bitmap app(LauncherActivityInfo a, Look look, int px) throws JSONException, PackageManager.NameNotFoundException {
        Bitmap chosen = custom(a.getIcon(0), look, px);
        if (chosen != null) return chosen;
        String component = a.getComponentName().flattenToString();
        if (!look.pack.isEmpty()) try {
            Pack p = pack(look.pack);
            String prefix = p.calendars.get(component);
            Drawable d = p.drawable(prefix != null ? prefix + Calendar.getInstance().get(Calendar.DAY_OF_MONTH) : p.icons.get(component));
            if (d != null) return render(d, look, px);
            if (!p.back.isEmpty() || p.mask != null || p.upon != null) return masked(p, a, px);
        } catch (PackageManager.NameNotFoundException gone) { /* uninstalled pack: the app's own icon */ }
        Drawable day = calendar(a);
        return render(day != null ? day : a.getIcon(0), look, px);
    }

    /** Google Calendar and others name one icon per day in their metadata. */
    private Drawable calendar(LauncherActivityInfo a) {
        try {
            String pkg = a.getComponentName().getPackageName();
            Bundle meta = pm.getActivityInfo(a.getComponentName(), PackageManager.GET_META_DATA).metaData;
            int id = meta == null ? 0 : meta.getInt(pkg + ".dynamic_icons_nexus_round", meta.getInt(pkg + ".dynamic_icons"));
            if (id == 0) return null;
            Resources r = pm.getResourcesForApplication(pkg);
            TypedArray days = r.obtainTypedArray(id);
            int icon = days.getResourceId(Calendar.getInstance().get(Calendar.DAY_OF_MONTH) - 1, 0);
            days.recycle();
            return icon == 0 ? null : r.getDrawable(icon, null);
        } catch (PackageManager.NameNotFoundException | Resources.NotFoundException e) { return null; }
    }

    private Bitmap masked(Pack p, LauncherActivityInfo a, int px) {
        Bitmap out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Bitmap icon = Core.draw(a.getIcon(0), px, px);
        float s = p.scale;
        c.save();
        c.scale(s, s, px / 2f, px / 2f);
        c.drawBitmap(icon, 0, 0, new Paint(Paint.FILTER_BITMAP_FLAG));
        c.restore();
        Drawable mask = p.drawable(p.mask);
        if (mask != null) {
            Paint cut = new Paint();
            cut.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
            c.drawBitmap(Core.draw(mask, px, px), 0, 0, cut);
        }
        if (!p.back.isEmpty()) {
            Drawable back = p.drawable(p.back.get(Math.floorMod(a.getComponentName().hashCode(), p.back.size())));
            if (back != null) {
                Paint under = new Paint();
                under.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OVER));
                c.drawBitmap(Core.draw(back, px, px), 0, 0, under);
            }
        }
        Drawable upon = p.drawable(p.upon);
        if (upon != null) c.drawBitmap(Core.draw(upon, px, px), 0, 0, null);
        return out;
    }

    Bitmap render(Drawable icon, Look look, int px) {
        boolean themed = look.flags.contains("t") && look.fg != 0, force = look.flags.contains("f");
        if (icon instanceof AdaptiveIconDrawable) {
            AdaptiveIconDrawable a = (AdaptiveIconDrawable) icon;
            if (themed && Build.VERSION.SDK_INT >= 33 && a.getMonochrome() != null) {
                Drawable m = a.getMonochrome().mutate();
                m.setTint(look.fg);
                return layers(new ColorDrawable(look.bg), m, LAYER, look, px);
            }
            if (themed && force && a.getForeground() != null) return layers(new ColorDrawable(look.bg), tint(a.getForeground(), look), LAYER, look, px);
            return layers(a.getBackground(), a.getForeground(), LAYER, look, px);
        }
        if (themed && force) return layers(new ColorDrawable(look.bg), tint(icon, look), 0.7f, look, px);
        if (look.flags.contains("a")) return layers(new ColorDrawable(edgeColor(icon)), icon, 0.7f, look, px);
        return Core.draw(icon, px, px);
    }

    /** Brightness becomes opacity of the theme color. */
    private static Drawable tint(Drawable d, Look look) {
        d = d.mutate();
        d.setColorFilter(new ColorMatrixColorFilter(new ColorMatrix(new float[] {
            0, 0, 0, 0, Color.red(look.fg), 0, 0, 0, 0, Color.green(look.fg), 0, 0, 0, 0, Color.blue(look.fg), -0.2f, -0.4f, -0.1f, 1, 0})));
        return d;
    }

    private static int edgeColor(Drawable icon) {
        Bitmap b = Core.draw(icon, 24, 24);
        int[] all = new int[576];
        b.getPixels(all, 0, 24, 0, 0, 24, 24);
        long r = 0, g = 0, bl = 0, n = 0;
        for (int c : all) if (Color.alpha(c) > 200) { r += Color.red(c); g += Color.green(c); bl += Color.blue(c); n++; }
        // A pale version of the average, so the icon itself still stands out.
        return n == 0 ? Color.WHITE : Color.rgb((int) (r / n + 765) / 4, (int) (g / n + 765) / 4, (int) (bl / n + 765) / 4);
    }

    private Bitmap layers(Drawable back, Drawable front, float scale, Look look, int px) {
        Bitmap out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Bitmap art = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
        Canvas a = new Canvas(art);
        place(a, back, LAYER, px);
        place(a, front, scale, px);
        // A shader keeps the edge smooth; clipPath would not.
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new android.graphics.BitmapShader(art, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP));
        c.drawPath(shape(look.shape, px), p);
        return out;
    }

    private static void place(Canvas c, Drawable d, float scale, int px) {
        if (d == null) return;
        int out = Math.round(px * (scale - 1) / 2);
        d.setBounds(-out, -out, px + out, px + out);
        d.draw(c);
    }

    private Bitmap text(String s, int color, Look look, int px) {
        Bitmap mark = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(px * 0.5f);
        int bg = color == 0 ? 0xFF44474F : 0xFF000000 | color;
        p.setColor(Color.luminance(bg) > 0.5 ? Color.BLACK : Color.WHITE);
        new Canvas(mark).drawText(s, px / 2f, px / 2f - (p.ascent() + p.descent()) / 2, p);
        return layers(new ColorDrawable(bg), new android.graphics.drawable.BitmapDrawable(context.getResources(), mark), 1, look, px);
    }

    /** A letter, day or symbol in a dark or light shade of a color, on the opposite shade. */
    Bitmap sign(String text, int symbol, int rgb, Look look, int px) {
        boolean dark = look.flags.contains("d");
        int fg = tone(rgb, dark ? 90 : 10);
        Bitmap mark = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(mark);
        if (text.isEmpty()) {
            Drawable d = context.getDrawable(symbol).mutate();
            d.setTint(fg);
            d.setBounds(px / 4, px / 4, px - px / 4, px - px / 4);
            d.draw(c);
        } else {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(px * 20 / 48f);
            p.setColor(fg);
            c.drawText(text, px / 2f, px / 2f - (p.ascent() + p.descent()) / 2, p);
        }
        return layers(new ColorDrawable(tone(rgb, dark ? 30 : 90)), new android.graphics.drawable.BitmapDrawable(context.getResources(), mark), 1, look, px);
    }

    Bitmap photo(Bitmap b, Look look, int px) { return layers(new ColorDrawable(0), new android.graphics.drawable.BitmapDrawable(context.getResources(), b), 1, look, px); }

    /** The color at a lightness from 0 to 100. */
    private static int tone(int rgb, float lightness) {
        ColorSpace lab = ColorSpace.get(ColorSpace.Named.CIE_LAB);
        Color c = Color.valueOf(0xFF000000 | rgb).convert(lab);
        return Color.valueOf(lightness, c.green(), c.blue(), 1, lab).toArgb();
    }

    private static Path polygon(int sides, float px) {
        Path p = new Path();
        for (int i = 0; i < sides; i++) {
            double a = -Math.PI / 2 + 2 * Math.PI * i / sides;
            float x = (float) (px / 2 + px / 2 * Math.cos(a)), y = (float) (px / 2 + px / 2 * Math.sin(a));
            if (i == 0) p.moveTo(x, y); else p.lineTo(x, y);
        }
        p.close();
        return p;
    }

    private static Path shape(String name, int px) {
        Path p = new Path();
        RectF all = new RectF(0, 0, px, px);
        float r = px / 2f;
        switch (name) {
            case "Circle": p.addOval(all, Path.Direction.CW); return p;
            case "Square": p.addRect(all, Path.Direction.CW); return p;
            case "RoundedSquare": p.addRoundRect(all, px / 4f, px / 4f, Path.Direction.CW); return p;
            case "Triangle": { p.moveTo(r, 0); p.lineTo(px, px * 0.9f); p.lineTo(0, px * 0.9f); p.close(); return p; }
            case "Hexagon": return polygon(6, px);
            case "Pentagon": return polygon(5, px);
            case "Teardrop": p.addRoundRect(all, new float[] {r, r, r, r, px * 0.15f, px * 0.15f, r, r}, Path.Direction.CW); return p;
            case "Pebble": p.moveTo(px * .55f, 0); p.cubicTo(px * .25f, 0, 0, px * .25f, 0, px * .5f); p.cubicTo(0, px * .78f, px * .28f, px, px * .55f, px); p.cubicTo(px * .85f, px, px, px * .85f, px, px * .58f); p.cubicTo(px, px * .3f, px * .86f, 0, px * .55f, 0); p.close(); return p;
            case "Squircle":
                for (int i = 0; i <= 90; i++) {
                    double a = 2 * Math.PI * i / 90, cs = Math.cos(a), sn = Math.sin(a);
                    float x = (float) (r + r * Math.signum(cs) * Math.pow(Math.abs(cs), 0.5)), y = (float) (r + r * Math.signum(sn) * Math.pow(Math.abs(sn), 0.5));
                    if (i == 0) p.moveTo(x, y); else p.lineTo(x, y);
                }
                p.close();
                return p;
            case "EasterEgg": p.moveTo(r, px * .95f); p.cubicTo(-px * .35f, px * .45f, px * .2f, -px * .2f, r, px * .25f); p.cubicTo(px * .8f, -px * .2f, px * 1.35f, px * .45f, r, px * .95f); p.close(); return p;
            default: {
                // The phone's own shape, given on a 100 by 100 grid.
                p.set(new AdaptiveIconDrawable(new ColorDrawable(0), new ColorDrawable(0)).getIconMask());
                Matrix m = new Matrix();
                m.setScale(px / 100f, px / 100f);
                p.transform(m);
                return p;
            }
        }
    }

    /** Icons to offer for one app, as saved custom icons: from every pack for this app, or by name when `text` is set. */
    List<String> choices(LauncherActivityInfo a, String text) throws JSONException {
        List<String> out = new ArrayList<>();
        if (text.isEmpty()) {
            for (String t : new String[] {"default_icon", "force_themed_icon"}) out.add(new JSONObject().put("type", t).toString());
            out.add(new JSONObject().put("type", "adaptified_legacy_icon").put("fg_scale", 0.7).put("bg_color", 0).toString());
        } else out.add(new JSONObject().put("type", "custom_text_icon").put("text", text.substring(0, text.offsetByCodePoints(0, 1))).put("color", 0).toString());
        String find = text.toLowerCase().replace(' ', '_');
        for (String pkg : packs().keySet()) {
            try {
                Pack p = pack(pkg);
                java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>();
                if (text.isEmpty()) { if (a != null) for (Map.Entry<String, String> e : p.icons.entrySet()) if (e.getKey().startsWith(a.getComponentName().getPackageName() + "/")) names.add(e.getValue()); }
                else for (String n : p.icons.values()) if (n.contains(find) && names.size() < 60) names.add(n);
                for (String n : names) out.add(new JSONObject().put("type", "custom_icon_pack_icon2").put("icon_pack", pkg).put("icon_type", "app").put("drawable", n).put("allow_themed", true).toString());
            } catch (PackageManager.NameNotFoundException gone) { /* removed meanwhile */ }
        }
        return out;
    }
}
