package dk.spotseek;

import android.app.Activity;
import android.content.ContentValues;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** One screen around the Spotseek engine: a link goes in, files land in Music/Spotseek. */
public class MainActivity extends Activity {
    private EditText user, pass, link;
    private CheckBox lossless;
    private Button start;
    private TextView status, songs, log;
    private Process engine;
    private final List<String> names = new ArrayList<>();
    private final List<String> states = new ArrayList<>();

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        SharedPreferences prefs = getSharedPreferences("spotseek", MODE_PRIVATE);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        page.setPadding(pad, pad * 2, pad, pad);

        user = field(page, "Soulseek-brugernavn", InputType.TYPE_CLASS_TEXT);
        pass = field(page, "Soulseek-password", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        link = field(page, "Spotify-link", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        user.setText(prefs.getString("user", ""));
        lossless = new CheckBox(this);
        lossless.setText("WAV / AIFF / FLAC først");
        lossless.setChecked(prefs.getBoolean("lossless", false));
        page.addView(lossless);
        start = new Button(this);
        start.setText("Hent");
        start.setOnClickListener(v -> {
            if (engine == null) begin();
            else stop();
        });
        page.addView(start);
        status = line(page);
        songs = line(page);
        log = line(page);
        log.setTextSize(11);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(page);
        setContentView(scroll);
    }

    private EditText field(LinearLayout page, String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setInputType(type);
        page.addView(e);
        return e;
    }

    private TextView line(LinearLayout page) {
        TextView t = new TextView(this);
        t.setPadding(0, 16, 0, 0);
        page.addView(t);
        return t;
    }

    private void begin() {
        String u = user.getText().toString().trim();
        String p = pass.getText().toString();
        String url = link.getText().toString().trim();
        if (u.isEmpty() || p.isEmpty() || url.isEmpty()) {
            status.setText("Udfyld brugernavn, password og link.");
            return;
        }
        getSharedPreferences("spotseek", MODE_PRIVATE).edit()
                .putString("user", u).putBoolean("lossless", lossless.isChecked()).apply();
        File work = new File(getCacheDir(), "out");
        delete(work);
        List<String> cmd = new ArrayList<>();
        cmd.add(getApplicationInfo().nativeLibraryDir + "/libspotseek.so");
        String[] args = {"--cli", "--events", url, "--out", work.getPath(), "--user", u,
                "--pass-stdin", "--no-fallback", "--state-dir", new File(getFilesDir(), "state").getPath()};
        for (String a : args) cmd.add(a);
        if (lossless.isChecked()) cmd.add("--lossless");
        try {
            ProcessBuilder b = new ProcessBuilder(cmd).redirectErrorStream(true);
            b.environment().put("HOME", getFilesDir().getPath());
            b.environment().put("TMPDIR", getCacheDir().getPath());
            engine = b.start();
            // Stdin stays open: its end tells the engine to stop.
            OutputStream in = engine.getOutputStream();
            in.write((p + "\n").getBytes(StandardCharsets.UTF_8));
            in.flush();
        } catch (Exception e) {
            status.setText("Motoren kunne ikke starte: " + e.getMessage());
            engine = null;
            return;
        }
        names.clear();
        states.clear();
        songs.setText("");
        log.setText("");
        status.setText("Læser linket… hold appen åben.");
        start.setText("Stop");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Process running = engine;
        new Thread(() -> read(running)).start();
    }

    private void read(Process running) {
        try (BufferedReader out = new BufferedReader(
                new InputStreamReader(running.getInputStream(), StandardCharsets.UTF_8))) {
            String row;
            while ((row = out.readLine()) != null) {
                JSONObject e;
                try {
                    e = new JSONObject(row);
                } catch (Exception notJson) {
                    String text = row;
                    runOnUiThread(() -> note(text));
                    continue;
                }
                // Saved here, off the screen's thread.
                String saved = "file".equals(e.optString("ev")) ? save(new File(e.optString("path"))) : null;
                runOnUiThread(() -> {
                    show(e);
                    if (saved != null) note(saved);
                });
            }
        } catch (Exception closed) {
            runOnUiThread(() -> note(String.valueOf(closed.getMessage())));
        }
        int code;
        try {
            code = running.waitFor();
        } catch (InterruptedException e) {
            code = 1;
        }
        String end = code == 0 ? "Færdig." : "Noget gik galt. Se teksten nedenfor.";
        runOnUiThread(() -> {
            if (engine == running) finished(end);
        });
    }

    private void show(JSONObject e) {
        String ev = e.optString("ev");
        if (ev.equals("collection")) {
            names.clear();
            states.clear();
            JSONArray tracks = e.optJSONArray("tracks");
            for (int i = 0; tracks != null && i < tracks.length(); i++) {
                JSONObject t = tracks.optJSONObject(i);
                names.add(t.optString("artist") + " - " + t.optString("title"));
                states.add("venter");
            }
            status.setText(e.optString("name"));
            list();
        } else if (ev.equals("track")) {
            int i = e.optInt("i", -1);
            if (i >= 0 && i < states.size()) {
                states.set(i, e.optString("state"));
                list();
            }
        } else if (ev.equals("error") || ev.equals("login")) {
            note(e.optString("message"));
        } else if (!e.optString("line").isEmpty()) {
            note(e.optString("line"));
        }
    }

    private void list() {
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < names.size(); i++) {
            all.append(names.get(i)).append("  [").append(states.get(i)).append("]\n");
        }
        songs.setText(all);
    }

    private void note(String text) {
        String all = text + "\n" + log.getText();
        log.setText(all.length() > 4000 ? all.substring(0, 4000) : all);
    }

    /** Copies a finished song into the phone's Music/Spotseek folder. */
    private String save(File file) {
        String name = file.getName();
        String ext = name.substring(name.lastIndexOf('.') + 1).toLowerCase();
        String mime = ext.equals("flac") ? "audio/flac" : ext.equals("wav") ? "audio/x-wav"
                : ext.startsWith("aif") ? "audio/x-aiff" : ext.equals("m4a") ? "audio/mp4"
                : ext.equals("ogg") ? "audio/ogg" : "audio/mpeg";
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        values.put("relative_path", "Music/Spotseek");
        try {
            Uri uri = getContentResolver().insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values);
            try (InputStream from = new FileInputStream(file);
                 OutputStream to = getContentResolver().openOutputStream(uri)) {
                byte[] buffer = new byte[65536];
                for (int n; (n = from.read(buffer)) > 0; ) to.write(buffer, 0, n);
            }
            return "Gemt i Music/Spotseek: " + name;
        } catch (Exception e) {
            return "Kunne ikke gemme " + name + ": " + e.getMessage();
        }
    }

    private void stop() {
        Process running = engine;
        finished("Stoppet.");
        if (running != null) running.destroy();
    }

    private void finished(String text) {
        engine = null;
        start.setText("Hent");
        status.setText(text);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private static void delete(File f) {
        File[] inside = f.listFiles();
        if (inside != null) for (File c : inside) delete(c);
        f.delete();
    }

    @Override
    protected void onDestroy() {
        if (engine != null) engine.destroy();
        super.onDestroy();
    }
}
