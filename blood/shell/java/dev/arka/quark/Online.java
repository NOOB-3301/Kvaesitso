package dev.arka.quark;

import android.content.Intent;
import android.net.Uri;

import org.json.JSONException;
import org.json.JSONObject;

/** Opens what online search finds (400 to 499). */
final class Online extends Feature {
    Online(Home home) { super(home); }

    private static final int LISTEN = 400;

    /** Opens a search in a music app, or on its website without the app. */
    @Override void receive(int code, Bridge.In in) {
        if (code != LISTEN) return;
        String pkg = in.text(), uri = in.text(), web = in.text();
        home.runOnUiThread(() -> listen(pkg, uri, web));
    }

    @Override boolean open(String key, String data) {
        JSONObject o;
        try { o = new JSONObject(data); } catch (JSONException bad) { return false; }
        if (key.startsWith("spotifycatalog://")) spotify("spotify:search:" + Uri.encode(o.optString("search")), "https://open.spotify.com/search/" + Uri.encode(o.optString("search")));
        else if (key.startsWith("spotify://")) spotify(o.optString("uri"), o.optString("url", "https://open.spotify.com"));
        else if (key.startsWith("web://")) home.launch(view(o.optString("url")));
        else if (key.startsWith("wikipedia://")) home.launch(view(o.optString("url", o.optString("wikipedia_url") + "/wiki?curid=" + o.optLong("id"))));
        else return false;
        return true;
    }

    private static Intent view(String url) { return new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); }

    private void spotify(String uri, String url) { listen("com.spotify.music", uri, url); }

    private void listen(String pkg, String uri, String web) {
        try { home.startActivity(view(uri).setPackage(pkg)); }
        catch (android.content.ActivityNotFoundException | SecurityException none) { home.launch(view(web)); }
    }
}
