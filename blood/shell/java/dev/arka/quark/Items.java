package dev.arka.quark;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.LauncherUserInfo;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.icu.text.Transliterator;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.os.UserHandle;
import android.os.UserManager;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Apps, shortcuts, profiles, badges and icons (200 to 299). */
final class Items extends Feature {
    private static final int GET_APPS = 200, ACT = 202, LOCK = 204, GET_CHOICES = 206;
    private static final int APPS = 200, SHORTCUTS = 201, BADGES = 202, PROFILES = 204, PACKS = 205, CHOICES = 206, PINNED = 207;
    private static final int MAIN = 0, WORK = 1, PRIVATE = 2;

    private final Map<String, LauncherActivityInfo> apps = new ConcurrentHashMap<>();
    private final Map<String, ShortcutInfo> shortcuts = new ConcurrentHashMap<>();
    private LauncherApps service;
    private UserManager users;
    private Icons icons;
    private Transliterator latin;
    private boolean asked, pending;

    private final LauncherApps.Callback changes = new LauncherApps.Callback() {
        @Override public void onPackageRemoved(String p, UserHandle u) { refresh(); }
        @Override public void onPackageAdded(String p, UserHandle u) { refresh(); }
        @Override public void onPackageChanged(String p, UserHandle u) { refresh(); }
        @Override public void onPackagesAvailable(String[] p, UserHandle u, boolean r) { refresh(); }
        @Override public void onPackagesUnavailable(String[] p, UserHandle u, boolean r) { refresh(); }
        @Override public void onPackagesSuspended(String[] p, UserHandle u) { refresh(); }
        @Override public void onPackagesUnsuspended(String[] p, UserHandle u) { refresh(); }
        @Override public void onShortcutsChanged(String p, List<ShortcutInfo> s, UserHandle u) { refresh(); }
    };
    private final BroadcastReceiver profiles = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { refresh(); }
    };

    Items(Home home) { super(home); }

    @Override void create() {
        service = home.getSystemService(LauncherApps.class);
        users = home.getSystemService(UserManager.class);
        icons = new Icons(home);
        service.registerCallback(changes);
        IntentFilter f = new IntentFilter(Intent.ACTION_MANAGED_PROFILE_AVAILABLE);
        f.addAction(Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE);
        f.addAction(Intent.ACTION_MANAGED_PROFILE_ADDED);
        f.addAction(Intent.ACTION_MANAGED_PROFILE_REMOVED);
        f.addAction("android.intent.action.PROFILE_ACCESSIBLE");
        f.addAction("android.intent.action.PROFILE_INACCESSIBLE");
        home.registerReceiver(profiles, f);
        NotificationService.changed = this::sendBadges;
    }

    @Override void destroy() {
        service.unregisterCallback(changes);
        home.unregisterReceiver(profiles);
        NotificationService.changed = null;
    }

    /** Many changes arrive together, such as after an app update: one refresh covers them. */
    private void refresh() {
        if (!asked || pending) return;
        pending = true;
        home.view.postDelayed(() -> { pending = false; home.work(this::sendApps); }, 300);
    }

    @Override void receive(int code, Bridge.In in) throws Exception {
        switch (code) {
            case GET_APPS: asked = true; sendApps(); sendPacks(); sendBadges(); break;
            case ACT: { String key = in.text(), what = in.text(); home.runOnUiThread(() -> act(key, what)); break; }
            case LOCK: lock(in.u32(), in.u32() != 0); break;
            case GET_CHOICES: {
                String key = in.text(); in.text(); String text = in.text();
                home.workSlow(() -> {
                    Bridge.Out out = new Bridge.Out();
                    for (String c : icons.choices(apps.get(key), text)) out.text(c);
                    home.send(CHOICES, out);
                });
                break;
            }
            default: break;
        }
    }

    // Lists

    private int kind(UserHandle u) {
        if (u.equals(Process.myUserHandle())) return MAIN;
        if (Build.VERSION.SDK_INT >= 35) {
            LauncherUserInfo info = service.getLauncherUserInfo(u);
            if (info != null && UserManager.USER_TYPE_PROFILE_PRIVATE.equals(info.getUserType())) return PRIVATE;
        }
        return WORK;
    }

    private void sendApps() throws JSONException {
        if (latin == null && Build.VERSION.SDK_INT >= 29) latin = Transliterator.getInstance("Any-Latin; Latin-ASCII; Lower");
        List<LauncherActivityInfo> all = new ArrayList<>();
        Bridge.Out p = new Bridge.Out();
        for (UserHandle u : service.getProfiles()) {
            all.addAll(service.getActivityList(null, u));
            p.u32(kind(u)).u32(users.isQuietModeEnabled(u) ? 1 : 0);
        }
        java.text.Collator order = java.text.Collator.getInstance();
        all.sort((a, b) -> order.compare(a.getLabel().toString(), b.getLabel().toString()));
        apps.clear();
        Bridge.Out out = new Bridge.Out(1 << 15);
        for (LauncherActivityInfo a : all) {
            ApplicationInfo info = a.getApplicationInfo();
            if (info.packageName.equals(home.getPackageName())) continue;
            long user = users.getSerialNumberForUser(a.getUser());
            String target = Build.VERSION.SDK_INT >= 31 ? a.getActivityInfo().targetActivity : null;
            String cls = a.getComponentName().getClassName();
            // The old app's key: alias targets, and the user only outside the main profile.
            String key = "app://" + info.packageName + ":" + (target != null ? target : cls) + (kind(a.getUser()) == MAIN ? "" : ":" + user);
            // Several icons can share one target; the later ones keep their own name.
            if (apps.containsKey(key)) key = "app://" + info.packageName + ":" + cls + (kind(a.getUser()) == MAIN ? "" : ":" + user);
            apps.put(key, a);
            String label = a.getLabel().toString(), version = "";
            try { version = home.getPackageManager().getPackageInfo(info.packageName, 0).versionName; } catch (PackageManager.NameNotFoundException other) { /* another profile */ }
            out.text(key).text(new JSONObject().put("package", info.packageName).put("activity", cls).put("targetActivity", target).put("user", user).toString())
                    .text(label).text(latin == null ? label : latin.transliterate(label)).text(info.packageName).text(Long.toString(user)).text(version)
                    .u32(kind(a.getUser())).u32(((info.flags & ApplicationInfo.FLAG_SYSTEM) != 0 ? 1 : 0) | ((info.flags & ApplicationInfo.FLAG_SUSPENDED) != 0 ? 2 : 0));
        }
        home.send(PROFILES, p);
        home.send(APPS, out);
        sendShortcuts();
    }

    private void sendShortcuts() throws JSONException {
        shortcuts.clear();
        Bridge.Out out = new Bridge.Out(1 << 14);
        if (service.hasShortcutHostPermission()) for (UserHandle u : service.getProfiles()) {
            if (users.isQuietModeEnabled(u) || !users.isUserUnlocked(u)) continue;
            List<ShortcutInfo> found = service.getShortcuts(new LauncherApps.ShortcutQuery().setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC
                    | LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST | LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED), u);
            if (found != null) for (ShortcutInfo s : found) if (s.isEnabled()) writeShortcut(out, s);
        }
        home.send(SHORTCUTS, out);
    }

    private void writeShortcut(Bridge.Out out, ShortcutInfo s) throws JSONException {
        long user = users.getSerialNumberForUser(s.getUserHandle());
        String key = "shortcut://" + s.getPackage() + "/" + s.getId() + (kind(s.getUserHandle()) == MAIN ? "" : ":" + user);
        shortcuts.put(key, s);
        CharSequence label = s.getShortLabel() != null ? s.getShortLabel() : s.getLongLabel(), app = "";
        try { app = home.getPackageManager().getApplicationLabel(home.getPackageManager().getApplicationInfo(s.getPackage(), 0)); } catch (PackageManager.NameNotFoundException other) { /* another profile */ }
        out.text(key).text(new JSONObject().put("packagename", s.getPackage()).put("id", s.getId()).put("user", user).toString()).text(String.valueOf(label)).text(app.toString());
    }

    private void sendPacks() {
        Bridge.Out out = new Bridge.Out();
        icons.packs().forEach((pkg, name) -> out.text(pkg).text(name));
        home.send(PACKS, out);
    }

    private void sendBadges() {
        Bridge.Out out = new Bridge.Out();
        NotificationService.counts().forEach((pkg, n) -> out.text(pkg).u32(n));
        home.send(BADGES, out);
    }

    // Actions

    @Override boolean open(String key, String data) {
        try {
            if (key.startsWith("app://")) {
                LauncherActivityInfo a = apps.get(key);
                if (a == null) return false;
                service.startMainActivity(a.getComponentName(), a.getUser(), null, null);
                return true;
            }
            if (key.startsWith("shortcut://")) {
                ShortcutInfo s = shortcuts.get(key);
                if (s != null) { service.startShortcut(s, null, null); return true; }
                JSONObject o = new JSONObject(data);
                UserHandle u = o.optLong("user", -1) < 0 ? Process.myUserHandle() : users.getUserForSerialNumber(o.getLong("user"));
                service.startShortcut(o.getString("packagename"), o.getString("id"), null, null, u);
                return true;
            }
            if (key.startsWith("legacyshortcut://")) return home.launch(Intent.parseUri(new JSONObject(data).getString("intent"), 0).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException | JSONException | java.net.URISyntaxException e) {
            android.util.Log.w("quark", "could not open an item: " + e.getClass().getSimpleName());
        }
        return false;
    }

    private void act(String key, String what) {
        LauncherActivityInfo a = apps.get(key);
        if (a == null) return;
        String pkg = a.getApplicationInfo().packageName;
        if (what.equals("info")) service.startAppDetailsActivity(a.getComponentName(), a.getUser(), null, null);
        else if (what.equals("uninstall")) home.launch(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg)));
        else if (what.equals("share")) home.launch(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, a.getLabel() + "\nhttps://play.google.com/store/apps/details?id=" + pkg), null));
    }

    private void lock(int kind, boolean on) {
        for (UserHandle u : service.getProfiles()) if (kind != MAIN && kind(u) == kind) users.requestQuietModeEnabled(on, u);
    }

    /** A shortcut another app asked to pin. */
    void pinned(ShortcutInfo s) {
        home.work(() -> { Bridge.Out out = new Bridge.Out(); writeShortcut(out, s); home.send(PINNED, out); });
    }

    // Icons. Keys: icon:shape|flags|pack|colors|revision|"custom JSON"|item key

    @Override Bitmap picture(String key, int w, int h) throws Exception {
        if (!key.startsWith("icon:")) return null;
        String[] part = key.substring(5).split("\\|", 6);
        int cut = part[5].lastIndexOf('|');
        String custom = (String) new org.json.JSONTokener(part[5].substring(0, cut)).nextValue(), item = part[5].substring(cut + 1);
        Icons.Look look = new Icons.Look(part[0], part[1], part[2], part[3], custom);
        LauncherActivityInfo a = apps.get(item);
        if (a != null) return icons.app(a, look, w);
        ShortcutInfo s = shortcuts.get(item);
        Drawable own = s != null ? service.getShortcutIconDrawable(s, 0)
                : item.startsWith("shortcut://") ? home.getPackageManager().getApplicationIcon(item.substring(11, item.indexOf('/', 11))) : null;
        Bitmap chosen = icons.custom(own, look, w);
        if (chosen != null) return chosen;
        return own != null ? icons.render(own, look, w) : home.feature(Local.class).icon(item, icons, look, w);
    }
}
