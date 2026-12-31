package dev.arka.quark;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.content.res.XmlResourceParser;
import android.net.Uri;
import android.os.Bundle;

import org.xmlpull.v1.XmlPullParser;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Every setting of the phone, with an intent that opens it. Android's own index needs a permission only system apps
 * get, so this reads the pages (preference XML) inside the phone's Settings app: its texts are in the phone's language
 * and include what the maker added.
 */
final class PhoneSettings {
    private static final String PKG = "com.android.settings", CLASS = PKG + ".FRAGMENT_CLASS", KEY = ":settings:fragment_args_key";
    private static final String ANDROID = "http://schemas.android.com/apk/res/android", APP = "http://schemas.android.com/apk/res-auto";

    static final class Entry { String title, path, words; Intent intent; }

    private static final class Row { String title = "", words = "", key = "", fragment = ""; Intent intent; Screen on; }

    private static final class Screen {
        String name = "", title = "";
        /** The row that leads here. */
        Row parent;
        ComponentName activity;
        final List<Row> rows = new ArrayList<>();
    }

    private final PackageManager pm;
    private final Resources res;
    private final Map<String, ComponentName> activities = new HashMap<>();
    private final Map<String, Entry> found = new LinkedHashMap<>();

    private PhoneSettings(PackageManager pm) throws PackageManager.NameNotFoundException { this.pm = pm; res = pm.getResourcesForApplication(PKG); }

    static List<Entry> read(PackageManager pm) throws PackageManager.NameNotFoundException {
        PhoneSettings s = new PhoneSettings(pm);
        s.pages();
        s.shortcuts();
        s.otherApps();
        return new ArrayList<>(s.found.values());
    }

    private void pages() throws PackageManager.NameNotFoundException {
        // Pages about one app or channel show nothing, or crash, without being told which.
        Set<String> single = names(new Intent().setData(Uri.parse("package:" + PKG)));
        single.removeAll(names(new Intent()));
        Set<String> skip = new HashSet<>();
        Map<String, String> byLabel = new HashMap<>();
        ActivityInfo[] all = pm.getPackageInfo(PKG, PackageManager.GET_ACTIVITIES | PackageManager.GET_META_DATA).activities;
        if (all != null) for (ActivityInfo a : all) {
            String fragment = a.metaData == null ? null : a.metaData.getString(CLASS);
            if (fragment == null || !a.exported || a.permission != null) continue;
            if (single.contains(a.name) || a.name.matches(".*(Channel|SetupWizard|WebView|RuleSettings|Details?[A-Z]).*") || missing(fragment)) { skip.add(plain(fragment.substring(fragment.lastIndexOf('.') + 1))); continue; }
            activities.putIfAbsent(fragment, new ComponentName(PKG, a.name));
            if (a.labelRes != 0) byLabel.putIfAbsent(text(a.labelRes), fragment);
        }
        List<Screen> screens = screens();
        screens.removeIf(s -> skip.contains(plain(s.name)) || s.name.matches("(enterprise|financed|app|channel|conversation)_.*|.*setup_wizard.*"));
        Map<String, Integer> sameTitle = new HashMap<>();
        for (Screen s : screens) sameTitle.merge(s.title, 1, Integer::sum);
        // Which class shows a page is only in the code, so match by the page's name, then by its title.
        Map<String, Row> byName = new HashMap<>(), byTitle = new HashMap<>();
        Map<String, String> classes = new HashMap<>();
        for (String f : activities.keySet()) classes.putIfAbsent(plain(f.substring(f.lastIndexOf('.') + 1)), f);
        for (Screen s : screens) for (Row r : s.rows) if (!r.fragment.isEmpty()) {
            byName.putIfAbsent(plain(r.fragment.substring(r.fragment.lastIndexOf('.') + 1)), r);
            byTitle.putIfAbsent(r.title, r);
        }
        for (Screen s : screens) {
            if (s.name.equals("top_level_settings")) { s.activity = new ComponentName(PKG, PKG + ".Settings"); continue; }
            Row r = byName.get(plain(s.name));
            boolean clear = !s.title.isEmpty() && sameTitle.get(s.title) == 1;
            if (r == null || r.on == s) { r = byTitle.get(s.title); if (r != null && !clear && !alike(s.name, r.fragment)) r = null; }
            if (r != null && r.on != s) s.parent = r;
            String f = classes.get(plain(s.name));
            if (f == null && s.parent != null) f = s.parent.fragment;
            String labelled = byLabel.get(s.title);
            if ((f == null || !activities.containsKey(f)) && labelled != null && (clear || alike(s.name, labelled))) f = labelled;
            s.activity = activities.get(f);
        }
        for (Screen s : screens) for (Row r : s.rows) add(r.title, s.title, r.words, route(r, 0));
    }

    /** Opens the row's own page, or the nearest page above it with the row highlighted; null if nothing leads there. */
    private Intent route(Row r, int depth) {
        if (r.intent != null && opens(r.intent)) return r.intent;
        ComponentName own = activities.get(r.fragment);
        if (own != null) return new Intent().setComponent(own);
        if (r.on.activity != null) return new Intent().setComponent(r.on.activity).putExtra(KEY, r.key);
        return r.on.parent == null || depth > 6 ? null : route(r.on.parent, depth + 1);
    }

    /** Settings crashes on these pages when the phone has no such sensor. */
    private boolean missing(String fragment) {
        return fragment.contains(".face.") && !pm.hasSystemFeature("android.hardware.biometrics.face") || fragment.contains(".fingerprint.") && !pm.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT);
    }

    private Set<String> names(Intent i) {
        Set<String> out = new HashSet<>();
        for (ResolveInfo r : pm.queryIntentActivities(i.setPackage(PKG), 0)) out.add(r.activityInfo.name);
        return out;
    }

    private boolean opens(Intent i) {
        ResolveInfo r = pm.resolveActivity(i, 0);
        return r != null && r.activityInfo.exported && r.activityInfo.permission == null;
    }

    private List<Screen> screens() {
        List<Screen> out = new ArrayList<>();
        for (int type = 1; type < 64; type++) {
            int base = 0x7f000000 | type << 16;
            boolean xml = false;
            for (int i = 0, missing = 0; i < 0x10000 && missing < 64; i++) {
                String name;
                try {
                    if (!xml && !(xml = res.getResourceTypeName(base | i).equals("xml"))) break;
                    name = res.getResourceEntryName(base | i);
                } catch (Resources.NotFoundException none) { missing++; continue; }
                missing = 0;
                try (XmlResourceParser p = res.getXml(base | i)) {
                    Screen s = screen(p);
                    if (s != null) { s.name = name; out.add(s); }
                } catch (Exception bad) { /* not a page */ }
            }
            if (xml) break;
        }
        return out;
    }

    private Screen screen(XmlResourceParser p) throws Exception {
        Screen s = null;
        Row last = null;
        for (int e = p.next(); e != XmlPullParser.END_DOCUMENT; e = p.next()) {
            if (e != XmlPullParser.START_TAG) continue;
            String tag = p.getName();
            if (s == null) {
                if (!tag.endsWith("PreferenceScreen")) return null;
                s = new Screen();
                s.title = text(p, ANDROID, "title");
                continue;
            }
            if (tag.equals("intent") && last != null) {
                String action = text(p, ANDROID, "action"), pkg = text(p, ANDROID, "targetPackage"), name = text(p, ANDROID, "targetClass");
                last.intent = new Intent(action.isEmpty() ? null : action);
                if (!pkg.isEmpty() && !name.isEmpty()) last.intent.setClassName(pkg, name);
                continue;
            }
            // Headings, pictures and explanations are not settings.
            if (tag.matches(".*(Category|FooterPreference|IllustrationPreference|LayoutPreference|TopIntroPreference)") || !p.getAttributeBooleanValue(APP, "searchable", true) || !p.getAttributeBooleanValue(APP, "isPreferenceVisible", true)) { last = null; continue; }
            Row r = new Row();
            r.title = text(p, ANDROID, "title");
            r.key = text(p, ANDROID, "key");
            r.words = text(p, APP, "keywords");
            r.fragment = text(p, ANDROID, "fragment");
            r.on = s;
            last = r;
            if (!r.title.isEmpty()) s.rows.add(r);
        }
        return s;
    }

    /** Pages of the Settings app that offer themselves as shortcuts. */
    private void shortcuts() {
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory("com.android.settings.SHORTCUT").setPackage(PKG);
        for (ResolveInfo r : pm.queryIntentActivities(i, 0)) if (r.activityInfo.exported && r.activityInfo.permission == null) add(r.loadLabel(pm).toString(), "", "", component(r));
    }

    /** Pages other system apps add to Settings, such as Digital Wellbeing. */
    private void otherApps() {
        for (String action : new String[] {"EXTRA_SETTINGS", "IA_SETTINGS", "SETTINGS"})
            for (ResolveInfo r : pm.queryIntentActivities(new Intent("com.android.settings.action." + action), PackageManager.GET_META_DATA | PackageManager.MATCH_SYSTEM_ONLY)) {
                ActivityInfo a = r.activityInfo;
                Bundle meta = a.metaData;
                if (meta == null || !a.exported || a.permission != null) continue;
                String title = meta.getString("com.android.settings.title"), app = a.applicationInfo.loadLabel(pm).toString();
                int id = meta.getInt("com.android.settings.title");
                try { if (id != 0) title = pm.getResourcesForApplication(a.applicationInfo).getString(id); }
                catch (PackageManager.NameNotFoundException | Resources.NotFoundException none) { /* the label then */ }
                add(title == null ? r.loadLabel(pm).toString() : title, app, "", component(r));
            }
    }

    private static Intent component(ResolveInfo r) { return new Intent().setClassName(r.activityInfo.packageName, r.activityInfo.name); }

    /** The first of several with the same title that open the same page stays. */
    private void add(String title, String path, String words, Intent intent) {
        if (intent == null || title.codePoints().noneMatch(Character::isLetterOrDigit) || title.contains("%") || title.length() > 70 || title.trim().endsWith(".")) return;
        Entry e = new Entry();
        e.title = title.trim(); e.path = path.equals(title) ? "" : path; e.words = words; e.intent = intent;
        found.putIfAbsent(e.title.toLowerCase(Locale.ROOT) + "|" + (intent.getComponent() == null ? intent.getAction() : intent.getComponent().flattenToString()), e);
    }

    private String text(int id) {
        try { return res.getText(id).toString().replace('\n', ' '); } catch (Resources.NotFoundException none) { return ""; }
    }

    private String text(XmlResourceParser p, String space, String name) {
        int id = p.getAttributeResourceValue(space, name, 0);
        String raw = id != 0 ? null : p.getAttributeValue(space, name);
        return id != 0 ? text(id) : raw == null ? "" : raw;
    }

    /** Whether half the words of a page's name are in the class's full name, for titles several pages share. */
    private static boolean alike(String name, String fragment) {
        String in = fragment.toLowerCase(Locale.ROOT);
        int all = 0, same = 0;
        for (String w : name.split("_")) if (!w.matches("settings?|screen|page|fragment|and|v\\d")) { all++; if (in.contains(w.replaceAll("s$", ""))) same++; }
        return same > 0 && same * 2 >= all;
    }

    /** "DisplaySettings" and "display_settings" are the same page. */
    private static String plain(String name) {
        return name.replace("_", "").toLowerCase(Locale.ROOT).replaceAll("(preference|dashboard|settings|fragment|screen|page|prefs|details?)+$", "");
    }
}
