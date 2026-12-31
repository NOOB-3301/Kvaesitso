package dev.arka.quark;

import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Import, export and other file pickers (800 to 899). */
final class SettingsHost extends Feature {
    private static final int BACKUP = 800;
    private static final int MAX_PART = 4 << 20, MAX_PARTS = 1000;

    /** A backup opened before Blood was ready for it. Only touched on the worker thread. */
    private Uri waiting;

    SettingsHost(Home home) { super(home); }

    void open(Uri backup) { home.work(() -> { waiting = backup; offer(); }); }

    /** Sends an opened backup's parts to Blood, which asks before it restores them. */
    void offer() {
        if (waiting == null || !home.feature(Core.class).ready) return;
        Uri uri = waiting;
        waiting = null;
        Bridge.Out out = new Bridge.Out(1 << 16);
        try (InputStream in = home.getContentResolver().openInputStream(uri); ZipInputStream zip = new ZipInputStream(in)) {
            int n = 0;
            for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                if (++n > MAX_PARTS) throw new IOException("too many parts");
                byte[] part = Core.readAll(zip, MAX_PART);
                out.text(e.getName()).blob(e.getName().startsWith("asset.") ? keep(part).getBytes(StandardCharsets.UTF_8) : part);
            }
        } catch (IOException | RuntimeException e) {
            android.util.Log.w("quark", e);
            out.reset();
        }
        home.send(BACKUP, out);
    }

    /** Stores a quick action's picture; the backup's own name for it is not used. */
    private String keep(byte[] picture) throws IOException {
        File dir = new File(home.getFilesDir(), "pictures");
        dir.mkdirs();
        File f = new File(dir, UUID.randomUUID().toString());
        try (FileOutputStream out = new FileOutputStream(f)) { out.write(picture); }
        return f.getPath();
    }
}
