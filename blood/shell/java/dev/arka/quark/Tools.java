package dev.arka.quark;

import android.app.SearchManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.icu.text.DecimalFormatSymbols;
import android.icu.util.Currency;
import android.net.Uri;
import android.os.LocaleList;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.util.Patterns;
import android.view.HapticFeedbackConstants;

import org.json.JSONException;
import org.json.JSONObject;

import java.net.URISyntaxException;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Quick actions, the phone's settings, what typed text is, and currency names (500 to 599). */
final class Tools extends Feature {
    private static final int FACTS = 500, MONEY = 501, RUN = 502, COPY = 503, SCREENS = 504;
    private static final int EMAIL = 1, PHONE = 2, TIME = 4, DATE = 8;

    /** The last request for names, answered again when the language changes. Only touched on the worker thread. */
    private String day;
    private final List<String> codes = new ArrayList<>();

    Tools(Home home) { super(home); }

    /** The language the phone's settings were read in, "" before anyone searched. */
    private volatile String screensIn = "";

    @Override void systemChanged() {
        home.work(() -> { if (day != null) sendMoney(); });
        if (!screensIn.isEmpty() && !screensIn.equals(locale().toLanguageTag())) sendScreens();
    }

    private void sendScreens() {
        screensIn = locale().toLanguageTag();
        home.workSlow(() -> {
            Bridge.Out out = new Bridge.Out(1 << 17);
            for (PhoneSettings.Entry e : PhoneSettings.read(home.getPackageManager())) out.text(e.title).text(e.path).text(e.words).text(e.intent.toUri(Intent.URI_INTENT_SCHEME));
            home.send(SCREENS, out);
        });
    }

    @Override boolean open(String key, String data) {
        if (!key.startsWith("settings://")) return false;
        try {
            home.startActivity(Intent.parseUri(new JSONObject(data).optString("intent"), Intent.URI_INTENT_SCHEME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (URISyntaxException | JSONException | ActivityNotFoundException | SecurityException gone) {
            home.launch(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        return true;
    }

    @Override void receive(int code, Bridge.In in) {
        switch (code) {
            case FACTS: sendFacts(in.text()); break;
            case SCREENS: sendScreens(); break;
            case MONEY:
                day = in.text();
                codes.clear();
                while (in.more()) codes.add(in.text());
                sendMoney();
                break;
            case RUN: { String kind = in.text(), data = in.text(), more = in.text(); home.runOnUiThread(() -> run(kind, data, more)); break; }
            case COPY: {
                String t = in.text();
                home.runOnUiThread(() -> {
                    home.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(null, t));
                    home.view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                });
                break;
            }
            default: break;
        }
    }

    private Locale locale() { return home.getResources().getConfiguration().getLocales().get(0); }

    // What the text is

    private void sendFacts(String text) {
        int flags = 0;
        String url = "";
        long minutes = 0, start = 0;
        if (Patterns.EMAIL_ADDRESS.matcher(text).matches()) flags |= EMAIL;
        if (Patterns.PHONE.matcher(text).matches()) flags |= PHONE;
        if (Patterns.WEB_URL.matcher(text).matches()) url = text.contains("://") ? text : "https://" + text;
        for (String skeleton : new String[] {"yyyyMMdd, h:m a", "yyyyMMdd, H:m", "yyyyMMdd", "h:m a", "H:m"}) {
            Date d;
            try { d = new SimpleDateFormat(DateFormat.getBestDateTimePattern(Locale.getDefault(), skeleton), locale()).parse(text); }
            catch (ParseException no) { continue; }
            if (d == null) continue;
            ZonedDateTime when = Instant.ofEpochMilli(d.getTime()).atZone(ZoneId.systemDefault());
            boolean time = skeleton.contains("m"), date = skeleton.contains("y");
            if (time) { flags |= TIME; minutes = when.getHour() * 60 + when.getMinute(); }
            // All-day events start at midnight UTC.
            if (date) { flags |= DATE; start = time ? d.getTime() : when.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(); }
            break;
        }
        home.send(FACTS, new Bridge.Out().text(text).u32(flags).text(url).i64(minutes).i64(start));
    }

    // Currencies

    private void sendMoney() {
        Locale l = locale();
        DecimalFormatSymbols signs = DecimalFormatSymbols.getInstance(l);
        String shown = "";
        if (!day.isEmpty()) shown = java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT, l)
                .format(Date.from(LocalDate.parse(day).atStartOfDay(ZoneId.systemDefault()).toInstant()));
        Bridge.Out out = new Bridge.Out().text(signs.getDecimalSeparatorString()).text(signs.getGroupingSeparatorString()).text(shown);
        Set<String> own = new LinkedHashSet<>();
        LocaleList all = home.getResources().getConfiguration().getLocales();
        for (int i = 0; i < all.size(); i++) {
            Currency c = all.get(i).getCountry().isEmpty() ? null : Currency.getInstance(all.get(i));
            if (c != null) own.add(c.getCurrencyCode());
        }
        out.u32(own.size());
        for (String c : own) out.text(c);
        for (String code : codes) {
            Currency c = Currency.getInstance(code);
            out.text(code).u32(c.getDefaultFractionDigits())
               .text(c.getName(l, Currency.PLURAL_LONG_NAME, "one", null)).text(c.getName(l, Currency.PLURAL_LONG_NAME, "other", null));
        }
        home.send(MONEY, out);
    }

    // Actions that need more than an address

    private void run(String kind, String data, String more) {
        try {
            switch (kind) {
                case "share":
                    home.launch(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, data), null));
                    break;
                case "app":
                    home.launch(Intent.parseUri(data, 0).setAction(Intent.ACTION_SEARCH).putExtra(SearchManager.QUERY, more)
                            .putExtra(SearchManager.USER_QUERY, more).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    break;
                case "intent": {
                    int cut = more.indexOf('\n');
                    String extra = more.substring(0, cut), text = more.substring(cut + 1);
                    Intent i = Intent.parseUri(data, 0);
                    if (extra.isEmpty()) i.setDataAndType(Uri.parse(text), i.getType()); else i.putExtra(extra, text);
                    home.launch(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    break;
                }
                default: break;
            }
        } catch (URISyntaxException bad) { android.util.Log.w("quark", "bad action " + kind); }
    }

    /** {@code action:file:<path>#<rgb>} or {@code action:app:<intent>#<rgb>}; no color keeps the picture's own. */
    @Override Bitmap picture(String key, int w, int h) throws Exception {
        if (!key.startsWith("action:")) return null;
        int hash = key.lastIndexOf('#');
        String color = key.substring(hash + 1);
        Drawable d;
        if (key.startsWith("action:file:")) d = Drawable.createFromPath(key.substring(12, hash));
        else {
            ComponentName c = Intent.parseUri(key.substring(11, hash), 0).getComponent();
            d = c == null ? null : home.getPackageManager().getActivityIcon(c);
        }
        if (d == null) return null;
        d = d.mutate();
        if (!color.isEmpty()) d.setTint(0xFF000000 | Integer.parseInt(color, 16));
        return Core.draw(d, w, h);
    }
}
