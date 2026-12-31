package dev.arka.quark;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.icu.text.DateFormat;
import android.icu.text.DateIntervalFormat;
import android.icu.util.DateInterval;
import android.location.Address;
import android.location.Geocoder;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.provider.CalendarContract.Attendees;
import android.provider.CalendarContract.Events;
import android.provider.CalendarContract.Instances;
import android.provider.ContactsContract;
import android.provider.ContactsContract.CommonDataKinds.Email;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.CommonDataKinds.StructuredName;
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal;
import android.provider.ContactsContract.Data;
import android.provider.ContactsContract.RawContacts;
import android.provider.MediaStore;
import android.telephony.PhoneNumberUtils;
import android.text.Html;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.webkit.MimeTypeMap;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

/** Contacts, calendar, tasks and files (300 to 399). */
final class Local extends Feature {
    private static final int SEARCH = 300, DETAILS = 301, RUN = 302, RESOLVE = 303;
    private static final int FOUND = 300, ROWS = 301, RESOLVED = 303;
    private static final long TWO_YEARS = 730 * DateUtils.DAY_IN_MILLIS;
    private static final String WHATSAPP = "vnd.android.cursor.item/vnd.com.whatsapp";
    private static final Uri FILES = MediaStore.Files.getContentUri("external"), TASKS = Uri.parse("content://org.tasks/todoagenda");
    private static final String[] SKIP = {"/android/data/", "/android/obb/", "/cache/", "/node_modules/", "/."};

    /** What a search or a favorite shows. */
    private static final class Found {
        final String key, domain, label, icon;
        /** `form` is the name of a text that takes `sub`, "" for none. */
        final String form, sub;
        final long id;

        Found(String domain, String at, long id, String label, String form, String sub, String icon) {
            key = domain + "://" + at; this.domain = domain; this.id = id; this.label = label; this.form = form; this.sub = sub; this.icon = icon;
        }

        void write(Bridge.Out out) { out.text(key).text(domain).text("{\"id\":" + id + "}").text(label).text(form).text(sub).text(icon); }
    }

    private static final class Event {
        String domain, title, place, notes, calendar;
        long id, start, end;
        boolean allDay, task, done;
        int color;
    }

    /** The lines of a details sheet. */
    private static final class Rows {
        final Bridge.Out out = new Bridge.Out();

        void add(String group, String icon, String label, String text, String act, String more, String moreIcon) {
            out.text(group).text(icon).text(label).text(text).text(act).text(more).text(moreIcon);
        }

        void fact(String label, Object value) { if (value != null && !value.toString().trim().isEmpty()) add("", "", label, value.toString(), "", "", ""); }
        void note(String icon, String text, String act) { if (text != null && !text.trim().isEmpty()) add("", icon, "", text.trim(), act, "", ""); }
    }

    /** Stops the queries of the search before. Only touched on the worker thread. */
    private CancellationSignal running;

    Local(Home home) { super(home); }

    @Override void receive(int code, Bridge.In in) throws Exception {
        switch (code) {
            case SEARCH: {
                if (running != null) running.cancel();
                CancellationSignal stop = running = new CancellationSignal();
                String text = in.text();
                boolean people = in.u32() != 0, calendar = in.u32() != 0, tasks = in.u32() != 0, files = in.u32() != 0;
                List<String> skip = new ArrayList<>();
                while (in.more()) skip.add(in.text());
                if (people) search("contacts", text, stop, () -> contacts(text, stop));
                if (calendar || tasks) search("events", text, stop, () -> {
                    List<Found> all = new ArrayList<>();
                    if (calendar) for (Event e : events(Instances.TITLE + " LIKE ?", text, ids(skip, "local:"), stop)) all.add(found(e));
                    if (tasks) for (Event e : tasks(text, ids(skip, "tasks.org:"), stop)) all.add(found(e));
                    return all;
                });
                if (files) search("files", text, stop, () -> files(text, stop));
                break;
            }
            case DETAILS: {
                String key = in.text(), data = in.text();
                home.workSlow(() -> {
                    Rows r = new Rows();
                    r.out.text(key);
                    long id = id(data);
                    if (key.startsWith("contact://")) contactRows(id, r);
                    else if (key.startsWith("calendar://")) for (Event e : first(events(Instances.EVENT_ID + "=?", "" + id, "", null))) eventRows(e, r);
                    else if (key.startsWith("tasks.org://")) for (Event e : first(tasks("_id=" + id))) eventRows(e, r);
                    else if (key.startsWith("file://")) fileRows(new File(key.substring(7)), r);
                    home.send(ROWS, r.out);
                });
                break;
            }
            case RUN: {
                String key = in.text(), data = in.text(), act = in.text();
                if (act.equals("delete")) home.workSlow(() -> {
                    File f = new File(key.substring(7));
                    // The index still lists a file that could not be deleted.
                    if (delete(f)) home.getContentResolver().delete(FILES, MediaStore.Files.FileColumns._ID + "=?", new String[] {"" + id(data)});
                    if (!f.exists()) home.send(RESOLVED, new Bridge.Out().u32(1).text(key));
                });
                else home.runOnUiThread(() -> run(key, data, act));
                break;
            }
            case RESOLVE: {
                Map<String, String> wanted = new LinkedHashMap<>();
                while (in.more()) wanted.put(in.text(), in.text());
                home.workSlow(() -> resolve(wanted));
                break;
            }
            default: break;
        }
    }

    private interface Source { List<Found> get() throws Exception; }

    private void search(String kind, String text, CancellationSignal stop, Source source) {
        home.workSlow(() -> {
            if (stop.isCanceled()) return;
            Map<String, Found> once = new LinkedHashMap<>();
            try { for (Found f : source.get()) once.putIfAbsent(f.key, f); }
            catch (OperationCanceledException typedOn) { return; }
            // Without the permission, or if the other app fails, there is nothing to find.
            catch (RuntimeException e) { android.util.Log.w("quark", "no " + kind + ": " + e.getClass().getSimpleName()); }
            if (stop.isCanceled()) return;
            Bridge.Out out = new Bridge.Out(4096).text(kind).text(text);
            for (Found f : once.values()) f.write(out);
            home.send(FOUND, out);
        });
    }

    /** Looks favorites up again: names and times change, and what is gone is not shown. */
    private void resolve(Map<String, String> wanted) {
        Bridge.Out out = new Bridge.Out(4096).u32(0);
        wanted.forEach((key, data) -> {
            try {
                long id = id(data);
                List<Found> now = new ArrayList<>();
                if (key.startsWith("contact://")) now = people(Data.CONTACT_ID + "=" + id, null);
                else if (key.startsWith("calendar://")) { for (Event e : events(Instances.EVENT_ID + "=?", "" + id, "", null)) now.add(found(e)); }
                else if (key.startsWith("tasks.org://")) { for (Event e : tasks("_id=" + id)) now.add(found(e)); }
                else if (key.startsWith("file://") && new File(key.substring(7)).exists()) now.add(file(new File(key.substring(7)), id));
                out.text(key).u32(now.isEmpty() ? 0 : 1);
                if (!now.isEmpty()) now.get(0).write(out);
            } catch (RuntimeException e) { out.text(key).u32(0); }
        });
        home.send(RESOLVED, out);
    }

    private static long id(String data) {
        try { return new JSONObject(data).optLong("id", -1); } catch (JSONException bad) { return -1; }
    }

    private static <T> List<T> first(List<T> all) { return all.subList(0, Math.min(1, all.size())); }

    /** The numbers of excluded calendars, such as `local:3`, of one source. */
    private static String ids(List<String> all, String source) {
        List<String> out = new ArrayList<>();
        for (String s : all) if (s.startsWith(source) && s.substring(source.length()).matches("\\d+")) out.add(s.substring(source.length()));
        return TextUtils.join(",", out);
    }

    /** Text for LIKE ... ESCAPE '\'. */
    private static String like(String s) { return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_"); }

    private static String or(String s, String other) { return s == null || s.trim().isEmpty() ? other : s; }

    // Contacts

    private List<Found> contacts(String text, CancellationSignal stop) {
        String is = " LIKE ? ESCAPE '\\'", any = "%" + like(text) + "%";
        String where = RawContacts.DELETED + "=0 AND (" + RawContacts.DISPLAY_NAME_PRIMARY + is + " OR " + RawContacts.DISPLAY_NAME_ALTERNATIVE + is
                + " OR " + RawContacts.PHONETIC_NAME + is + " OR " + RawContacts.SORT_KEY_PRIMARY + is + ")";
        Set<Long> ids = new LinkedHashSet<>();
        try (Cursor c = home.getContentResolver().query(RawContacts.CONTENT_URI, new String[] {RawContacts.CONTACT_ID}, where, new String[] {any, any, any, any}, null, stop)) {
            while (c != null && ids.size() < 16 && c.moveToNext()) if (!c.isNull(0)) ids.add(c.getLong(0));
        }
        return ids.isEmpty() ? new ArrayList<>() : people(Data.CONTACT_ID + " IN (" + TextUtils.join(",", ids) + ")", stop);
    }

    /** Contacts with their numbers and mail addresses in one query. */
    private List<Found> people(String where, CancellationSignal stop) {
        Map<Long, String> names = new LinkedHashMap<>();
        Map<Long, List<String[]>> phones = new LinkedHashMap<>();
        Map<Long, Set<String>> mails = new LinkedHashMap<>();
        try (Cursor c = home.getContentResolver().query(Data.CONTENT_URI, new String[] {Data.CONTACT_ID, Data.DISPLAY_NAME_PRIMARY, Data.MIMETYPE, Data.DATA1, Data.DATA2}, where, null, null, stop)) {
            while (c != null && c.moveToNext()) {
                long id = c.getLong(0);
                if (c.getString(1) != null) names.putIfAbsent(id, c.getString(1));
                if (c.getString(3) == null) continue;
                if (Phone.CONTENT_ITEM_TYPE.equals(c.getString(2))) phones.computeIfAbsent(id, k -> new ArrayList<>()).add(new String[] {c.getString(3), ""});
                if (Email.CONTENT_ITEM_TYPE.equals(c.getString(2))) mails.computeIfAbsent(id, k -> new LinkedHashSet<>()).add(c.getString(3));
            }
        }
        List<Found> out = new ArrayList<>();
        names.forEach((id, name) -> {
            List<String> sub = new ArrayList<>();
            for (String[] p : numbers(phones.getOrDefault(id, new ArrayList<>()))) sub.add(p[0]);
            sub.addAll(mails.getOrDefault(id, Collections.emptySet()));
            out.add(new Found("contact", "" + id, id, name, "", TextUtils.join(", ", sub), "icon:contact://" + id));
        });
        return out;
    }

    /** Written the local way, each number once, the version with the most separators first. Entries are number and type. */
    private List<String[]> numbers(List<String[]> all) {
        String country = home.getResources().getConfiguration().getLocales().get(0).getCountry();
        all.sort(Collections.reverseOrder(java.util.Comparator.comparingLong(p -> p[0].chars().filter(ch -> !PhoneNumberUtils.isReallyDialable((char) ch)).count())));
        List<String[]> out = new ArrayList<>();
        for (String[] p : all) {
            String nice = or(PhoneNumberUtils.formatNumber(p[0], country), p[0]);
            boolean known = false;
            for (String[] o : out) known |= Build.VERSION.SDK_INT >= 31 ? PhoneNumberUtils.areSamePhoneNumber(o[0], nice, country) : PhoneNumberUtils.compare(home, o[0], nice);
            if (!known) out.add(new String[] {nice, p[1]});
        }
        return out;
    }

    private void contactRows(long id, Rows r) {
        List<String[]> phones = new ArrayList<>();
        Map<String, String> mails = new LinkedHashMap<>(), places = new LinkedHashMap<>();
        // By app: label, act.
        Map<String, Map<String, String>> apps = new LinkedHashMap<>();
        String[] cols = {Data._ID, Data.MIMETYPE, Data.DATA1, Data.DATA2, Data.DATA3, Data.ACCOUNT_TYPE_AND_DATA_SET};
        try (Cursor c = home.getContentResolver().query(Data.CONTENT_URI, cols, Data.CONTACT_ID + "=" + id, null, Data._ID)) {
            while (c != null && c.moveToNext()) {
                String mime = or(c.getString(1), ""), value = c.getString(2);
                int type = c.getInt(3);
                if (mime.equals(Phone.CONTENT_ITEM_TYPE)) { if (value != null) phones.add(new String[] {value, type == Phone.TYPE_HOME ? "contact_info_home" : type == Phone.TYPE_WORK ? "contact_info_work" : type == Phone.TYPE_MOBILE ? "contact_info_mobile" : ""}); }
                else if (mime.equals(Email.CONTENT_ITEM_TYPE)) { if (value != null) mails.putIfAbsent(value, type == Email.TYPE_HOME ? "contact_info_home" : type == Email.TYPE_WORK ? "contact_info_work" : type == Email.TYPE_MOBILE ? "contact_info_mobile" : ""); }
                else if (mime.equals(StructuredPostal.CONTENT_ITEM_TYPE)) { if (value != null) places.putIfAbsent(value, type == StructuredPostal.TYPE_HOME ? "contact_info_home" : type == StructuredPostal.TYPE_WORK ? "contact_info_work" : ""); }
                else if (!mime.equals(StructuredName.CONTENT_ITEM_TYPE)) {
                    String pkg = c.getString(5), label = or(whatsapp(mime), c.getString(4));
                    if (pkg == null || label == null || !allowed(pkg, mime, c.getLong(0))) continue;
                    String digits = whatsapp(mime) == null || value == null ? "" : value.replaceAll("@.*", "").replaceAll("\\D", "");
                    apps.computeIfAbsent(pkg, k -> new LinkedHashMap<>()).putIfAbsent(label, "data:" + c.getLong(0) + "|" + mime + "|" + pkg + "|" + digits);
                }
            }
        }
        phones = numbers(phones);
        for (String[] p : phones) r.add("contact_phone_numbers", "call_24px", p[1], p[0], "tel:" + Uri.encode(p[0]), "smsto:" + Uri.encode(p[0]), "sms_24px");
        mails.forEach((m, type) -> r.add("contact_email_addresses", "mail_24px", type, m, "mailto:" + Uri.encode(m, "@"), "", ""));
        boolean guide = new Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=")).resolveActivity(home.getPackageManager()) != null;
        places.forEach((p, type) -> r.add("contact_postal_addresses", "location_on_24px", type, p, "geo:0,0?q=" + Uri.encode(p), guide ? "google.navigation:q=" + Uri.encode(p) : "", guide ? "directions_24px" : ""));
        for (String pkg : apps.keySet()) {
            String name;
            try { name = home.getPackageManager().getApplicationInfo(pkg, 0).loadLabel(home.getPackageManager()).toString(); }
            catch (PackageManager.NameNotFoundException gone) { continue; }
            List<Map.Entry<String, String>> acts = new ArrayList<>(apps.get(pkg).entrySet());
            acts.sort(java.util.Comparator.comparingInt(e -> e.getValue().contains(".profile|") ? 0 : e.getValue().contains(".voip.call|") ? 1 : e.getValue().contains(".video.call|") ? 2 : 3));
            for (Map.Entry<String, String> e : acts) r.add("=" + name, "app:" + pkg, "", e.getKey(), e.getValue(), "", "");
        }
    }

    private static String whatsapp(String mime) {
        if (!mime.startsWith(WHATSAPP)) return null;
        String app = mime.startsWith(WHATSAPP + ".w4b") ? "WhatsApp Business" : "WhatsApp";
        return mime.endsWith(".profile") ? "Chat on " + app : mime.endsWith(".voip.call") ? app + " voice call" : mime.endsWith(".video.call") ? app + " video call" : null;
    }

    /** An app can keep the activity behind a row to those with its permission. */
    private boolean allowed(String pkg, String mime, long id) {
        ResolveInfo to = home.getPackageManager().resolveActivity(new Intent(Intent.ACTION_VIEW).setPackage(pkg).setDataAndType(ContentUris.withAppendedId(Data.CONTENT_URI, id), mime), 0);
        ActivityInfo a = to == null ? null : to.activityInfo;
        return a != null && (a.permission == null || home.checkSelfPermission(a.permission) == PackageManager.PERMISSION_GRANTED);
    }

    // Calendar and tasks

    private List<Event> events(String where, String arg, String skip, CancellationSignal stop) {
        long now = System.currentTimeMillis();
        boolean text = where.contains("LIKE");
        Uri uri = Instances.CONTENT_URI.buildUpon().appendPath("" + now).appendPath("" + (now + TWO_YEARS)).build();
        String[] cols = {Instances.EVENT_ID, Instances.TITLE, Instances.BEGIN, Instances.END, Instances.ALL_DAY, Instances.DISPLAY_COLOR, Instances.EVENT_LOCATION, Instances.DESCRIPTION, Instances.CALENDAR_DISPLAY_NAME};
        List<Event> out = new ArrayList<>();
        try (Cursor c = home.getContentResolver().query(uri, cols, where + (text ? " ESCAPE '\\'" : "") + (skip.isEmpty() ? "" : " AND " + Instances.CALENDAR_ID + " NOT IN (" + skip + ")"),
                new String[] {text ? "%" + like(arg) + "%" : arg}, Instances.BEGIN + " ASC", stop)) {
            while (c != null && c.moveToNext()) {
                if (c.getString(1) == null) continue;
                Event e = new Event();
                e.domain = "calendar"; e.id = c.getLong(0); e.title = c.getString(1);
                e.allDay = c.getInt(4) != 0;
                // All-day events are stored in UTC, and end at the next midnight.
                long shift = e.allDay ? TimeZone.getDefault().getOffset(c.getLong(2)) : 0;
                e.start = c.getLong(2) - shift; e.end = c.getLong(3) - shift - (e.allDay ? 1 : 0);
                e.color = c.getInt(5); e.place = c.getString(6); e.notes = c.getString(7); e.calendar = c.getString(8);
                out.add(e);
            }
        }
        return out;
    }

    private List<Event> tasks(String text, String skip, CancellationSignal stop) {
        long now = System.currentTimeMillis(), today = ZonedDateTime.now().toLocalDate().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        // This provider ignores arguments, so the text goes into the query without the characters that could end it.
        return tasks("(" + (now + TWO_YEARS) + " >= hideUntil OR hideUntil IS NULL) AND (" + now + " <= dueDate OR (" + today + " <= dueDate AND dueDate % 60000 <= 0))"
                + (skip.isEmpty() ? "" : " AND cdl_id NOT IN (" + skip + ")") + " AND title LIKE '%" + text.replace("'", "").replace("%", "") + "%'");
    }

    private List<Event> tasks(String where) {
        List<Event> out = new ArrayList<>();
        try (Cursor c = home.getContentResolver().query(TASKS, new String[0], where, new String[0], null)) {
            if (c == null) return out;
            int id = c.getColumnIndex("_id"), title = c.getColumnIndex("title"), from = c.getColumnIndex("hideUntil"), due = c.getColumnIndex("dueDate"),
                    done = c.getColumnIndex("completed"), notes = c.getColumnIndex("notes"), color = c.getColumnIndex("cdl_color"), list = c.getColumnIndex("cdl_name");
            while (c.moveToNext()) {
                if (c.getString(title) == null || c.getLong(due) <= 0) continue;
                Event e = new Event();
                e.domain = "tasks.org"; e.task = true; e.id = c.getLong(id); e.title = c.getString(title); e.start = c.getLong(from); e.end = c.getLong(due);
                // Tasks.org marks a time of day with odd seconds.
                e.allDay = e.end % 60000 <= 0;
                if (e.allDay) e.end = Instant.ofEpochMilli(e.end).atZone(ZoneId.systemDefault()).toLocalDate().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() - 1;
                e.done = c.getLong(done) != 0; e.notes = c.getString(notes); e.color = c.getInt(color); e.calendar = c.getString(list);
                out.add(e);
            }
        }
        return out;
    }

    private Locale locale() { return home.getResources().getConfiguration().getLocales().get(0); }
    private String clock() { return android.text.format.DateFormat.is24HourFormat(home) ? "HH:mm" : "hh:mm a"; }
    private String span(String skeleton, long from, long to) { return DateIntervalFormat.getInstance(skeleton, locale()).format(new DateInterval(from, to)); }
    private String moment(String skeleton, long at) { return DateFormat.getInstanceForSkeleton(skeleton, locale()).format(new Date(at)); }

    /** The icon is `event:<color>:<day of month>:<n event, o open task, d done task>`. */
    private Found found(Event e) {
        String form = "", sub;
        if (e.task) {
            boolean today = DateUtils.isToday(e.end);
            form = today ? e.allDay ? "task_due_today" : "task_due_time" : "task_due_date";
            sub = today ? e.allDay ? "" : span(clock(), e.end, e.end) : moment(e.allDay ? "EEE, MMMM d" : "EEE, MMMM d, " + clock(), e.end);
        } else {
            boolean today = DateUtils.isToday(e.start) && DateUtils.isToday(e.end);
            if (today && e.allDay) form = "calendar_event_allday";
            sub = today ? e.allDay ? "" : span(clock(), e.start, e.end) : span(e.allDay ? "MMMM d" : "MMMM d, " + clock(), e.start, e.end);
        }
        String day = new SimpleDateFormat("dd", locale()).format(new Date(e.start > 0 ? e.start : e.end));
        return new Found(e.domain, "" + e.id, e.id, e.title, form, sub, String.format(Locale.ROOT, "event:%06x:%s:%s", e.color & 0xFFFFFF, day, e.task ? e.done ? "d" : "o" : "n"));
    }

    private void eventRows(Event e, Rows r) {
        r.add("", "calendar", "", or(e.calendar, ""), "", "", "");
        String day = "EEE, MMMM d yyyy", full = e.allDay ? day : day + ", " + clock();
        r.note("schedule_24px", e.task ? moment(full, e.end) : span(full, e.start, e.end), "");
        if (e.notes != null) r.note("notes_24px", Html.fromHtml(e.notes, Html.FROM_HTML_MODE_COMPACT).toString(), "");
        if (!e.task) {
            List<String> people = new ArrayList<>();
            try (Cursor c = home.getContentResolver().query(Attendees.CONTENT_URI, new String[] {Attendees.ATTENDEE_NAME, Attendees.ATTENDEE_EMAIL}, Attendees.EVENT_ID + "=" + e.id, null, Attendees.ATTENDEE_NAME + " COLLATE NOCASE ASC")) {
                while (c != null && c.moveToNext()) { String who = or(c.getString(0), c.getString(1)); if (who != null) people.add(who); }
            }
            r.note("group_24px", TextUtils.join(", ", people), "");
        }
        if (e.place != null) r.note("location_on_24px", e.place, "geo:0,0?q=" + Uri.encode(e.place));
    }

    // Files

    // shortcut: asks Android's own index on every search, keep an own full-text index like the old app if phones with very many files feel slow.
    private List<Found> files(String text, CancellationSignal stop) {
        String q = text.toLowerCase(Locale.ROOT);
        String name = MediaStore.Files.FileColumns.DISPLAY_NAME + " LIKE ? ESCAPE '\\'", path = MediaStore.Files.FileColumns.DATA + " LIKE ? ESCAPE '\\'";
        Map<Long, String> all = new LinkedHashMap<>();
        // Names that start with the text first, so newer weak matches cannot push them out.
        match(name, Collections.singletonList(like(q) + "%"), all, stop);
        List<String> words = words(q), args = new ArrayList<>();
        for (String w : words) args.add("%" + like(w) + "%");
        if (words.isEmpty()) args.add("%" + like(q) + "%");
        match(TextUtils.join(" AND ", Collections.nCopies(args.size(), name)), args, all, stop);
        if (all.size() < 20) match(path, Collections.singletonList("%" + like(q) + "%"), all, stop);
        List<Object[]> ranked = new ArrayList<>();
        all.forEach((id, p) -> { int s = rank(p.toLowerCase(Locale.ROOT), q, words); if (s > 0) ranked.add(new Object[] {s, id, p}); });
        // The sort keeps newer files first among equals.
        ranked.sort((a, b) -> (int) b[0] - (int) a[0]);
        List<Found> out = new ArrayList<>();
        for (Object[] r : ranked) {
            File f = new File((String) r[2]);
            if (out.size() < 20 && f.exists()) out.add(file(f, (long) r[1]));
        }
        return out;
    }

    private void match(String where, List<String> args, Map<Long, String> into, CancellationSignal stop) {
        android.os.Bundle b = new android.os.Bundle();
        b.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, where);
        b.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args.toArray(new String[0]));
        b.putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC");
        b.putInt(ContentResolver.QUERY_ARG_LIMIT, 200);
        try (Cursor c = home.getContentResolver().query(FILES, new String[] {MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DATA}, b, stop)) {
            for (int n = 0; c != null && n < 200 && c.moveToNext(); n++) if (c.getString(1) != null) into.putIfAbsent(c.getLong(0), c.getString(1));
        }
    }

    private static List<String> words(String s) {
        List<String> out = new ArrayList<>();
        for (String w : s.split("[^\\p{L}\\p{N}]+")) if (!w.isEmpty()) out.add(w);
        return out;
    }

    /** 5 the whole name, 4 its start, 3 every word starts a word of it, 2 inside it, 1 inside the path, 0 none. Lower case. */
    static int rank(String path, String q, List<String> words) {
        for (String s : SKIP) if (path.contains(s)) return 0;
        String name = path.substring(path.lastIndexOf('/') + 1);
        if (name.equals(q)) return 5;
        if (name.startsWith(q)) return 4;
        boolean every = !words.isEmpty();
        List<String> own = words(name);
        for (String w : words) { boolean any = false; for (String n : own) any |= n.startsWith(w); every &= any; }
        return every ? 3 : name.contains(q) ? 2 : path.contains(q) ? 1 : 0;
    }

    private static Found file(File f, long id) { return new Found("file", f.getPath(), id, f.getName(), "file", mime(f), "icon:file://" + f.getPath()); }

    private static String mime(File f) {
        if (f.isDirectory()) return "resource/folder";
        String name = f.getName(), ext = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if (ext.equals("kvaesitso")) return "application/vnd.de.mm20.launcher2.backup";
        if (ext.equals("kvtheme")) return "application/vnd.de.mm20.launcher2.theme";
        return or(MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext), "application/octet-stream");
    }

    private void fileRows(File f, Rows r) {
        String mime = mime(f), path = f.getPath();
        r.fact("file_meta_type", mime);
        try {
            if (mime.startsWith("audio/") || mime.startsWith("video/")) mediaRows(path, mime.startsWith("video/"), r);
            else if (mime.startsWith("image/")) imageRows(path, r);
            else if (mime.equals("application/vnd.android.package-archive")) {
                PackageInfo p = home.getPackageManager().getPackageArchiveInfo(path, 0);
                if (p != null) {
                    r.fact("file_meta_app_name", archive(p, path).loadLabel(home.getPackageManager()));
                    r.fact("file_meta_app_pkgname", p.packageName);
                    r.fact("file_meta_app_version", p.versionName);
                }
            }
        } catch (IOException | RuntimeException e) { android.util.Log.i("quark", "unreadable " + mime + ": " + e.getClass().getSimpleName()); }
        r.fact("file_meta_path", path);
        if (!f.isDirectory()) { r.fact("file_meta_size", Formatter.formatFileSize(home, f.length())); r.fact("can_share", "1"); }
        if (f.canWrite() && f.getParentFile() != null && f.getParentFile().canWrite()) r.fact("can_delete", f.isDirectory() ? "alert_delete_directory" : "alert_delete_file");
    }

    /** Without these paths Android reads the archive's name and icon from this app. */
    private static ApplicationInfo archive(PackageInfo p, String path) {
        p.applicationInfo.sourceDir = p.applicationInfo.publicSourceDir = path;
        return p.applicationInfo;
    }

    private void mediaRows(String path, boolean video, Rows r) throws IOException {
        MediaMetadataRetriever m = new MediaMetadataRetriever();
        try {
            m.setDataSource(path);
            if (!video) {
                r.fact("file_meta_title", m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE));
                r.fact("file_meta_artist", m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST));
                r.fact("file_meta_album", m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM));
            }
            String ms = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (ms != null) r.fact("file_meta_duration", DateUtils.formatElapsedTime(Long.parseLong(ms) / 1000));
            if (!video) r.fact("file_meta_year", m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR));
            date(m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE), r);
            String w = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH), h = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
            if (video && w != null && h != null) r.fact("file_meta_dimensions", w + " x " + h);
            String at = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION);
            // "+52.5200+013.4050/"
            java.util.regex.Matcher two = java.util.regex.Pattern.compile("([+-][\\d.]+)([+-][\\d.]+).*").matcher(or(at, ""));
            if (two.matches()) place(Double.parseDouble(two.group(1)), Double.parseDouble(two.group(2)), r);
        } finally { m.release(); }
    }

    private void imageRows(String path, Rows r) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        ExifInterface exif = null;
        try { exif = new ExifInterface(path); } catch (IOException none) { /* a format without such data */ }
        if (exif != null) date(exif.getAttribute(ExifInterface.TAG_DATETIME), r);
        if (o.outWidth > 0) r.fact("file_meta_dimensions", o.outWidth + " x " + o.outHeight);
        float[] at = new float[2];
        if (exif != null && exif.getLatLong(at)) place(at[0], at[1], r);
    }

    private void date(String text, Rows r) {
        if (text == null) return;
        for (String format : new String[] {"yyyyMMdd'T'HHmmss", "yyyy-MM-dd'T'HH:mm:ss", "yyyy:MM:dd HH:mm:ss", "yyyy-MM-dd", "yyyy MM dd"}) {
            Date d = new SimpleDateFormat(format, Locale.ROOT).parse(text, new ParsePosition(0));
            if (d != null) { r.fact("file_meta_date", moment("yyyy-MM-dd, " + clock(), d.getTime())); return; }
        }
    }

    private void place(double lat, double lon, Rows r) {
        if (!Geocoder.isPresent()) return;
        try {
            List<Address> all = new Geocoder(home, locale()).getFromLocation(lat, lon, 1);
            if (all == null || all.isEmpty()) return;
            List<String> parts = new ArrayList<>();
            for (String s : new String[] {all.get(0).getLocality(), all.get(0).getCountryName()}) if (s != null) parts.add(s);
            r.fact("file_meta_location", TextUtils.join(", ", parts));
        } catch (IOException | IllegalArgumentException offline) { /* the sheet does without */ }
    }

    /** True once nothing is left. Links are removed, not followed. */
    private static boolean delete(File f) {
        if (f.isDirectory() && !java.nio.file.Files.isSymbolicLink(f.toPath())) {
            File[] in = f.listFiles();
            if (in != null) for (File x : in) delete(x);
        }
        return f.delete();
    }

    // Opening

    private Intent view(Uri uri) { return new Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); }

    @Override boolean open(String key, String data) {
        long id = id(data);
        if (key.startsWith("contact://")) return home.launch(view(ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, id)));
        if (key.startsWith("calendar://")) return home.launch(view(ContentUris.withAppendedId(Events.CONTENT_URI, id)));
        if (key.startsWith("tasks.org://")) return home.launch(view(ContentUris.withAppendedId(Uri.parse("content://org.tasks/tasks"), id)).setPackage("org.tasks"));
        if (!key.startsWith("file://")) return false;
        File f = new File(key.substring(7));
        if (f.isDirectory()) {
            Intent own = view(null).setDataAndType(Uri.parse(f.getPath()), "resource/folder");
            if (own.resolveActivity(home.getPackageManager()) != null) { home.launch(own); return true; }
            // Android's file manager names folders by volume: primary:Download, 1234-ABCD:Music.
            String root = android.os.Environment.getExternalStorageDirectory().getPath(), p = f.getPath();
            String doc = p.startsWith(root) ? "primary:" + p.substring(root.length()).replaceFirst("^/", "") : p.replaceFirst("^/storage/([^/]+)/?", "$1:");
            home.launch(view(null).setDataAndType(android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", doc), "vnd.android.document/directory"));
        } else home.launch(view(null).setDataAndType(ContentUris.withAppendedId(FILES, id), mime(f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        return true;
    }

    private void run(String key, String data, String act) {
        if (act.equals("share")) {
            Uri uri = ContentUris.withAppendedId(FILES, id(data));
            Intent send = new Intent(Intent.ACTION_SEND).setType(mime(new File(key.substring(7)))).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            // The chooser passes the permission on only from the clip.
            send.setClipData(android.content.ClipData.newRawUri(null, uri));
            home.launch(Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } else if (act.startsWith("data:")) {
            String[] p = act.substring(5).split("\\|", -1);
            Intent i = view(null).setDataAndType(ContentUris.withAppendedId(Data.CONTENT_URI, Long.parseLong(p[0])), p[1]).setPackage(p[2]);
            if (p[3].isEmpty()) { home.launch(i); return; }
            try { home.startActivity(i); }
            catch (android.content.ActivityNotFoundException | SecurityException e) { home.launch(view(Uri.parse("https://wa.me/" + p[3]))); }
        }
    }

    // Pictures

    @Override Bitmap picture(String key, int w, int h) throws Exception {
        return key.startsWith("app:") ? Core.draw(home.getPackageManager().getApplicationIcon(key.substring(4)), w, h) : null;
    }

    /** The icon of a contact, file or `event:` icon: a photo or thumbnail, else a letter, day or symbol on its color. */
    Bitmap icon(String item, Icons icons, Icons.Look look, int px) throws Exception {
        if (item.startsWith("event:")) { String[] p = item.split(":"); return icons.sign(p[2], 0, Integer.parseInt(p[1], 16), look, px); }
        if (item.startsWith("contact://")) {
            Uri uri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, Long.parseLong(item.substring(10)));
            try (InputStream in = ContactsContract.Contacts.openContactPhotoInputStream(home.getContentResolver(), uri, px > 96)) {
                if (in != null) { Bitmap b = Core.decode(Core.readAll(in, 8 << 20), px, px); if (b != null) return icons.photo(b, look, px); }
            }
            String name = "";
            try (Cursor c = home.getContentResolver().query(uri, new String[] {ContactsContract.Contacts.DISPLAY_NAME_PRIMARY}, null, null, null)) { if (c != null && c.moveToFirst()) name = or(c.getString(0), "").trim(); }
            return icons.sign(name.isEmpty() ? "" : name.substring(0, name.offsetByCodePoints(0, 1)), R("person_24px"), 0x2364AA, look, px);
        }
        if (!item.startsWith("file://")) return null;
        File f = new File(item.substring(7));
        String mime = mime(f);
        Bitmap b = null;
        try {
            if (mime.startsWith("image/")) {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getPath(), o);
                o.inSampleSize = 1;
                while (o.outWidth / (o.inSampleSize * 2) >= px && o.outHeight / (o.inSampleSize * 2) >= px) o.inSampleSize *= 2;
                o.inJustDecodeBounds = false;
                b = Core.crop(BitmapFactory.decodeFile(f.getPath(), o), px, px);
            } else if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                MediaMetadataRetriever m = new MediaMetadataRetriever();
                try {
                    m.setDataSource(f.getPath());
                    byte[] art = m.getEmbeddedPicture();
                    b = art != null ? Core.decode(art, px, px) : mime.startsWith("video/") ? Core.crop(m.getFrameAtTime(), px, px) : null;
                } finally { m.release(); }
            } else if (mime.equals("application/vnd.android.package-archive")) {
                PackageInfo p = home.getPackageManager().getPackageArchiveInfo(f.getPath(), 0);
                if (p != null) return icons.render(archive(p, f.getPath()).loadIcon(home.getPackageManager()), new Icons.Look(look.shape, "a", "", "", ""), px);
            }
        } catch (IOException | RuntimeException unreadable) { /* the symbol below */ }
        if (b != null) return icons.photo(b, look, px);
        String[] s = symbol(mime).split(" ");
        return icons.sign("", R(s[0]), Integer.parseInt(s[1], 16), look, px);
    }

    private int R(String drawable) { return home.getResources().getIdentifier(drawable, "drawable", home.getPackageName()); }

    private static String symbol(String mime) {
        if (mime.startsWith("image/")) return "photo_24px 00897B";
        if (mime.startsWith("audio/")) return "music_note_24px FB8C00";
        if (mime.startsWith("video/")) return "movie_24px 9C27B0";
        switch (mime) {
            case "resource/folder": return "folder_24px 039BE5";
            case "application/zip": case "application/x-gtar": case "application/x-tar": case "application/java-archive": case "application/x-7z-compressed":
            case "application/x-compressed-tar": case "application/x-gzip": case "application/gzip": case "application/x-bzip2": return "folder_zip_24px 6D4C41";
            case "application/pdf": return "docs_24px E53935";
            case "application/vnd.oasis.opendocument.text": case "application/vnd.openxmlformats-officedocument.wordprocessingml.document": case "application/msword":
            case "text/plain": case "application/vnd.google-apps.document": return "article_24px 1E88E5";
            case "application/vnd.oasis.opendocument.spreadsheet": case "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet":
            case "application/vnd.ms-excel": case "application/vnd.google-apps.spreadsheet": return "table_24px 43A047";
            case "application/vnd.openxmlformats-officedocument.presentationml.presentation": case "application/vnd.ms-powerpoint":
            case "application/vnd.google-apps.presentation": return "slideshow_24px FFB300";
            case "text/x-asm": case "text/x-c": case "text/x-csrc": case "text/x-java": case "text/x-java-source": case "text/x-python": case "text/x-script.phyton": case "text/x-pascal":
            case "text/x-script.perl": case "text/javascript": case "application/javascript": case "application/json": return "data_object_24px D81B60";
            case "text/xml": case "text/html": return "code_24px F4511E";
            case "application/vnd.android.package-archive": return "android_24px 7CB342";
            case "application/vnd.google-apps.form": return "ballot_24px 5E35B1";
            case "application/vnd.google-apps.drawing": return "shape_line_24px 00897B";
            case "application/vnd.de.mm20.launcher2.backup": return "settings_24px 6D4C41";
            case "application/vnd.de.mm20.launcher2.theme": return "palette_24px FFB300";
            default: return "draft_24px 546E7A";
        }
    }
}
