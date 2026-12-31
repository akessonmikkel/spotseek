package dk.spotseek;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The Spotseek engine with the desktop window's look: a link goes in, files land in Music/Spotseek. */
public class MainActivity extends Activity {
    private static final Pattern LINK = Pattern.compile(
            "https?://open\\.spotify\\.com/\\S*?(playlist|album|track)/[A-Za-z0-9]+\\S*");

    /** One song of the list. */
    private static final class Song {
        String artist, title, state = "waiting";
        float share;
        TextView chip;
        Looks.Bar bar;
    }

    private Looks looks;
    private SharedPreferences prefs;
    private FrameLayout root;
    private View settings;
    private Process engine;
    private final List<Song> songs = new ArrayList<>();
    private String link = "", problem = "";
    private boolean running;

    // Home.
    private EditText field;
    // The download screen.
    private TextView dot, percent, counts, errorLine, log, main, back;
    private Looks.Headline headline;
    private Looks.Bar total;
    private LinearLayout rows;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        looks = new Looks(this);
        prefs = getSharedPreferences("spotseek", MODE_PRIVATE);
        Window w = getWindow();
        w.setStatusBarColor(Looks.PAPER);
        w.setNavigationBarColor(Looks.INK);
        w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        root = new FrameLayout(this);
        setContentView(root);
        home(shared(getIntent()));
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String url = shared(intent);
        if (!url.isEmpty() && !running) home(url);
    }

    /** The Spotify link in a text shared to the app, or "". */
    private String shared(Intent i) {
        return i == null || !Intent.ACTION_SEND.equals(i.getAction()) ? "" : find(i.getStringExtra(Intent.EXTRA_TEXT));
    }

    private static String find(CharSequence text) {
        Matcher m = LINK.matcher(text == null ? "" : text);
        return m.find() ? m.group() : "";
    }

    private LinearLayout page() {
        root.removeAllViews();
        settings = null;
        root.addView(looks.grid());
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(looks.dp(22), looks.dp(16), looks.dp(22), looks.dp(14));
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(page);
        root.addView(scroll);
        return page;
    }

    private boolean signedIn() {
        return !prefs.getString("user", "").isEmpty() && !prefs.getString("pass", "").isEmpty();
    }

    // ------------------------------------------------------------------ 1. paste

    private void home(String url) {
        LinearLayout page = page();
        page.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1));
        Looks.Headline words = looks.new Headline();
        words.say("PASTE A\nSPOTIFY\nLINK.", false);
        page.addView(words, Looks.wide(0));

        LinearLayout entry = new LinearLayout(this);
        entry.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        field = input("https://open.spotify.com/…", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, 17);
        field.setImeOptions(EditorInfo.IME_ACTION_GO);
        left.addView(field);
        View underline = new View(this);
        left.addView(underline, new LinearLayout.LayoutParams(-1, looks.dp(4)));
        entry.addView(left, new LinearLayout.LayoutParams(0, -2, 1));
        TextView go = looks.text("→", 28, Looks.PAPER, looks.bold);
        go.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams square = new LinearLayout.LayoutParams(looks.dp(58), looks.dp(58));
        square.leftMargin = looks.dp(14);
        entry.addView(go, square);
        page.addView(entry, Looks.wide(looks.dp(26)));

        TextView hint = looks.text("", 11, Looks.MUTED, looks.mono);
        hint.setGravity(Gravity.CENTER);
        page.addView(hint, Looks.wide(looks.dp(14)));

        Runnable look = () -> {
            boolean ok = !find(field.getText()).isEmpty();
            boolean any = field.getText().length() > 0;
            underline.setBackgroundColor(ok ? Looks.RED : any ? Looks.INK : Looks.FAINT);
            go.setBackgroundColor(ok ? Looks.INK : 0x1F0B0B0B);
            hint.setText(ok ? "PRESS → TO DOWNLOAD" : any ? "THAT IS NOT A SPOTIFY LINK."
                    : "PLAYLIST, ALBUM OR TRACK · OR SHARE FROM SPOTIFY");
            hint.setTextColor(any && !ok ? Looks.RED : Looks.MUTED);
        };
        field.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) {
                look.run();
            }
        });
        field.setOnEditorActionListener((v, action, event) -> {
            start(find(field.getText()));
            return true;
        });
        go.setOnClickListener(v -> start(find(field.getText())));
        field.setText(url);
        look.run();

        TextView paste = looks.button("PASTE FROM CLIPBOARD", false, v -> {
            ClipboardManager board = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            ClipData clip = board.getPrimaryClip();
            if (clip != null && clip.getItemCount() > 0) field.setText(find(clip.getItemAt(0).getText()));
        });
        page.addView(paste, Looks.wide(looks.dp(18)));

        if (!signedIn()) {
            TextView note = looks.text("● NOT SIGNED IN TO SOULSEEK · SIGN IN →", 11, Looks.RED, looks.bold);
            note.setGravity(Gravity.CENTER);
            note.setPadding(0, looks.dp(14), 0, looks.dp(8));
            note.setOnClickListener(v -> openSettings());
            page.addView(note);
        }
        page.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout footer = new LinearLayout(this);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        String format = prefs.getBoolean("lossless", false) ? "WAV/AIFF/FLAC" : "MP3";
        footer.addView(looks.text("~/Music/Spotseek · " + format, 11, Looks.INK, looks.mono),
                new LinearLayout.LayoutParams(0, -2, 1));
        TextView open = looks.text("SETTINGS", 13, Looks.INK, looks.bold);
        open.setPadding(looks.dp(12), looks.dp(12), 0, looks.dp(12));
        open.setOnClickListener(v -> openSettings());
        footer.addView(open);
        page.addView(footer);
    }

    private EditText input(String hint, int type, float size) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextSize(size);
        e.setTypeface(looks.mono);
        e.setTextColor(Looks.INK);
        e.setHintTextColor(Looks.MUTED);
        e.setBackground(null);
        // setSingleLine would take the dots away from a password if it came last.
        e.setSingleLine(true);
        e.setInputType(type);
        e.setTypeface(looks.mono);
        e.setPadding(0, looks.dp(8), 0, looks.dp(8));
        return e;
    }

    // ------------------------------------------------------------------ settings

    private void openSettings() {
        if (settings != null) return;
        FrameLayout layer = new FrameLayout(this);
        layer.setBackgroundColor(0x590B0B0B);
        layer.setClickable(true);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(looks.dp(22), looks.dp(16), looks.dp(22), looks.dp(22));
        panel.setBackground(looks.box(Looks.PAPER, Looks.INK, 3, 0));
        panel.addView(looks.text("SETTINGS", 36, Looks.INK, looks.display));

        panel.addView(looks.text("SOULSEEK ACCOUNT", 10, Looks.MUTED, looks.bold), Looks.wide(looks.dp(8)));
        EditText user = boxed(panel, "user name", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText pass = boxed(panel, "password", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        user.setText(prefs.getString("user", ""));
        pass.setText(prefs.getString("pass", ""));

        panel.addView(looks.text("FORMAT", 10, Looks.MUTED, looks.bold), Looks.wide(looks.dp(16)));
        LinearLayout choice = new LinearLayout(this);
        final boolean[] lossless = {prefs.getBoolean("lossless", false)};
        TextView mp3 = looks.button("MP3", false, null);
        TextView full = looks.button("WAV / AIFF / FLAC FIRST", false, null);
        Runnable paint = () -> {
            chosen(mp3, !lossless[0]);
            chosen(full, lossless[0]);
        };
        mp3.setOnClickListener(v -> {
            lossless[0] = false;
            paint.run();
        });
        full.setOnClickListener(v -> {
            lossless[0] = true;
            paint.run();
        });
        paint.run();
        choice.addView(mp3, new LinearLayout.LayoutParams(-2, -1));
        choice.addView(full, new LinearLayout.LayoutParams(0, -1, 1));
        panel.addView(choice, Looks.wide(looks.dp(6)));

        panel.addView(looks.text("SUBFOLDERS", 10, Looks.MUTED, looks.bold), Looks.wide(looks.dp(16)));
        LinearLayout sorting = new LinearLayout(this);
        final String[] values = {"", "playlist", "genre"}, labels = {"NONE", "PLAYLIST", "GENRE"};
        final String[] folders = {prefs.getString("folders", "")};
        final TextView[] picks = new TextView[values.length];
        for (int i = 0; i < values.length; i++) {
            final int n = i;
            picks[i] = looks.button(labels[i], false, v -> {
                folders[0] = values[n];
                for (int k = 0; k < values.length; k++) chosen(picks[k], k == n);
            });
            chosen(picks[i], values[i].equals(folders[0]));
            sorting.addView(picks[i], new LinearLayout.LayoutParams(0, -1, 1));
        }
        panel.addView(sorting, Looks.wide(looks.dp(6)));

        panel.addView(looks.button("DONE", true, v -> {
            prefs.edit().putString("user", user.getText().toString().trim())
                    .putString("pass", pass.getText().toString())
                    .putBoolean("lossless", lossless[0]).putString("folders", folders[0]).apply();
            home(field == null ? "" : find(field.getText()));
        }), Looks.wide(looks.dp(22)));

        FrameLayout.LayoutParams middle = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
        middle.setMargins(looks.dp(16), looks.dp(16), looks.dp(16), looks.dp(16));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        layer.addView(scroll, middle);
        root.addView(layer);
        settings = layer;
    }

    private EditText boxed(LinearLayout panel, String hint, int type) {
        EditText e = input(hint, type, 15);
        e.setBackground(looks.box(Looks.WHITE, Looks.INK, 2, 0));
        e.setPadding(looks.dp(12), looks.dp(12), looks.dp(12), looks.dp(12));
        panel.addView(e, Looks.wide(looks.dp(8)));
        return e;
    }

    private void chosen(TextView b, boolean on) {
        b.setTextColor(on ? Looks.PAPER : Looks.INK);
        b.setBackground(looks.box(on ? Looks.INK : Looks.WHITE, Looks.INK, 2, 0));
    }

    // ------------------------------------------------------------------ 2. download

    private void downloadScreen() {
        LinearLayout page = page();
        dot = looks.text("● DOWNLOADING", 14, Looks.INK, looks.bold);
        page.addView(dot);
        TextView where = looks.text(link, 10, Looks.MUTED, looks.mono);
        where.setSingleLine(true);
        where.setEllipsize(TextUtils.TruncateAt.END);
        page.addView(where);
        View rule = new View(this);
        rule.setBackgroundColor(Looks.INK);
        LinearLayout.LayoutParams thin = new LinearLayout.LayoutParams(-1, looks.dp(2));
        thin.topMargin = looks.dp(10);
        page.addView(rule, thin);

        headline = looks.new Headline();
        page.addView(headline, Looks.wide(looks.dp(14)));
        total = looks.new Bar();
        page.addView(total, new LinearLayout.LayoutParams(-1, looks.dp(40)));
        LinearLayout numbers = new LinearLayout(this);
        numbers.setGravity(Gravity.CENTER_VERTICAL);
        percent = looks.text("0%", 30, Looks.INK, looks.display);
        numbers.addView(percent, new LinearLayout.LayoutParams(0, -2, 1));
        counts = looks.text("", 11, Looks.INK, looks.bold);
        numbers.addView(counts);
        page.addView(numbers);

        errorLine = looks.text("", 12, Looks.RED, looks.mono);
        page.addView(errorLine, Looks.wide(looks.dp(4)));
        LinearLayout actions = new LinearLayout(this);
        main = looks.button("STOP", true, v -> {
            if (running) stop();
            else start(link);
        });
        actions.addView(main);
        back = looks.button("NEW DOWNLOAD", false, v -> {
            if (running) stop();
            home("");
        });
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-2, -2);
        gap.leftMargin = looks.dp(12);
        actions.addView(back, gap);
        page.addView(actions, Looks.wide(looks.dp(10)));

        rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        page.addView(rows, Looks.wide(looks.dp(14)));

        TextView toggle = looks.text("LOG ▲", 12, Looks.INK, looks.bold);
        toggle.setPadding(0, looks.dp(16), 0, looks.dp(8));
        log = looks.text("", 10, Looks.MUTED, looks.mono);
        log.setVisibility(View.GONE);
        toggle.setOnClickListener(v -> log.setVisibility(log.getVisibility() == View.GONE ? View.VISIBLE : View.GONE));
        page.addView(toggle);
        page.addView(log);
    }

    private void start(String url) {
        if (url.isEmpty()) return;
        if (!signedIn()) {
            openSettings();
            return;
        }
        link = url;
        problem = "";
        songs.clear();
        File work = new File(getCacheDir(), "out");
        delete(work);
        List<String> cmd = new ArrayList<>();
        cmd.add(getApplicationInfo().nativeLibraryDir + "/libspotseek.so");
        // The engine takes the link on its own, not after a flag.
        String[] args = {"--cli", "--events", url, "--out", work.getPath(), "--user", prefs.getString("user", ""),
                "--pass-stdin", "--no-fallback", "--state-dir", new File(getFilesDir(), "state").getPath()};
        for (String a : args) cmd.add(a);
        if (prefs.getBoolean("lossless", false)) cmd.add("--lossless");
        String folders = prefs.getString("folders", "");
        if (!folders.isEmpty()) {
            cmd.add("--folders");
            cmd.add(folders);
        }
        downloadScreen();
        try {
            ProcessBuilder b = new ProcessBuilder(cmd).redirectErrorStream(true);
            b.environment().put("HOME", getFilesDir().getPath());
            b.environment().put("TMPDIR", getCacheDir().getPath());
            engine = b.start();
            // Stdin stays open: its end tells the engine to stop.
            OutputStream in = engine.getOutputStream();
            in.write((prefs.getString("pass", "") + "\n").getBytes(StandardCharsets.UTF_8));
            in.flush();
        } catch (Exception e) {
            problem = "The engine did not start: " + e.getMessage();
            finished(false);
            return;
        }
        running = true;
        headline.say("DOWNLOADING.", true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Process mine = engine;
        new Thread(() -> read(mine)).start();
    }

    private void read(Process mine) {
        try (BufferedReader out = new BufferedReader(
                new InputStreamReader(mine.getInputStream(), StandardCharsets.UTF_8))) {
            String row;
            while ((row = out.readLine()) != null) {
                JSONObject e;
                try {
                    e = new JSONObject(row);
                } catch (Exception notJson) {
                    String text = row;
                    runOnUiThread(() -> {
                        if (engine == mine) note(text);
                    });
                    continue;
                }
                // Saved here, off the screen's thread.
                String saved = "file".equals(e.optString("ev")) ? save(new File(e.optString("path"))) : null;
                runOnUiThread(() -> {
                    if (engine != mine) return;
                    show(e);
                    if (saved != null) note(saved);
                });
            }
        } catch (Exception closed) {
            runOnUiThread(() -> note(String.valueOf(closed.getMessage())));
        }
        int code;
        try {
            code = mine.waitFor();
        } catch (InterruptedException e) {
            code = 1;
        }
        boolean ok = code == 0;
        runOnUiThread(() -> {
            if (engine == mine) finished(ok);
        });
    }

    private void show(JSONObject e) {
        String ev = e.optString("ev");
        if (ev.equals("collection")) {
            songs.clear();
            rows.removeAllViews();
            JSONArray tracks = e.optJSONArray("tracks");
            for (int i = 0; tracks != null && i < tracks.length(); i++) {
                JSONObject t = tracks.optJSONObject(i);
                Song s = new Song();
                s.artist = t.optString("artist");
                s.title = t.optString("title");
                songs.add(s);
                rows.addView(row(s), Looks.wide(looks.dp(6)));
            }
        } else if (ev.equals("track") || ev.equals("bytes")) {
            int i = e.optInt("i", -1);
            if (i < 0 || i >= songs.size()) return;
            Song s = songs.get(i);
            if (ev.equals("track")) {
                s.state = e.optString("state");
                if (s.state.equals("done")) s.share = 1;
            } else if (e.optLong("total") > 0) {
                s.share = (float) e.optLong("bytes") / e.optLong("total");
            }
            paint(s);
        } else if (ev.equals("error") || ev.equals("login")) {
            problem = e.optString("message");
            errorLine.setText(problem);
            note(problem);
        } else if (!e.optString("line").isEmpty()) {
            note(e.optString("line"));
        }
        totals();
    }

    private View row(Song s) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(looks.dp(10), looks.dp(8), looks.dp(10), looks.dp(8));
        box.setBackground(looks.box(Looks.WHITE, Looks.INK, 2, 0));
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        names.addView(looks.text(s.title, 13, Looks.INK, looks.bold));
        names.addView(looks.text(s.artist, 11, Looks.MUTED, looks.mono));
        top.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
        s.chip = looks.text("", 10, Looks.INK, looks.bold);
        s.chip.setPadding(looks.dp(8), looks.dp(5), looks.dp(8), looks.dp(5));
        top.addView(s.chip);
        box.addView(top);
        s.bar = looks.new Bar();
        box.addView(s.bar, new LinearLayout.LayoutParams(-1, looks.dp(10)));
        // Where the song can be bought in full quality.
        box.setOnClickListener(v -> startActivity(new Intent(Intent.ACTION_VIEW,
                Uri.parse("https://bandcamp.com/search?item_type=t&q=" + Uri.encode(s.artist.split(",")[0] + " " + s.title)))));
        paint(s);
        return box;
    }

    private void paint(Song s) {
        boolean done = s.state.equals("done");
        boolean bad = s.state.equals("missing") || s.state.equals("failed");
        s.chip.setText(bad ? "NOT FOUND · BANDCAMP ↗" : s.state.toUpperCase());
        s.chip.setTextColor(done ? Looks.PAPER : bad ? Looks.RED : Looks.INK);
        s.chip.setBackground(looks.box(done ? Looks.INK : Looks.WHITE, bad ? Looks.RED : Looks.INK, 2, 0));
        s.bar.set(s.share);
        s.bar.setVisibility(s.state.equals("downloading") ? View.VISIBLE : View.GONE);
    }

    private int count(String state) {
        int n = 0;
        for (Song s : songs) if (s.state.equals(state)) n++;
        return n;
    }

    private void totals() {
        float sum = 0;
        for (Song s : songs) sum += s.state.equals("done") || s.state.equals("missing") || s.state.equals("failed") ? 1 : s.share;
        float share = songs.isEmpty() ? 0 : sum / songs.size();
        total.set(share);
        percent.setText(Math.round(share * 100) + "%");
        int left = songs.size() - count("done") - count("missing") - count("failed");
        counts.setText(count("done") + " DONE · " + left + " LEFT");
    }

    private void note(String text) {
        if (log == null) return;
        String all = text + "\n" + log.getText();
        log.setText(all.length() > 6000 ? all.substring(0, 6000) : all);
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
        // The engine's subfolder (playlist or genre) is kept.
        String sub = file.getParentFile().getName();
        values.put("relative_path", sub.equals("out") ? "Music/Spotseek" : "Music/Spotseek/" + sub);
        try {
            Uri uri = getContentResolver().insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values);
            try (InputStream from = new FileInputStream(file);
                 OutputStream to = getContentResolver().openOutputStream(uri)) {
                byte[] buffer = new byte[65536];
                for (int n; (n = from.read(buffer)) > 0; ) to.write(buffer, 0, n);
            }
            return "Saved in Music/Spotseek: " + name;
        } catch (Exception e) {
            return "Could not save " + name + ": " + e.getMessage();
        }
    }

    private void stop() {
        Process mine = engine;
        finished(true);
        headline.say("STOPPED.", false);
        dot.setText("● STOPPED");
        if (mine != null) mine.destroy();
    }

    private void finished(boolean ok) {
        engine = null;
        running = false;
        boolean failed = !ok || !problem.isEmpty() && count("done") == 0;
        headline.say(failed ? "FAILED." : "DONE.", false);
        dot.setText(failed ? "● FAILED" : "● DONE");
        dot.setTextColor(failed ? Looks.RED : Looks.INK);
        main.setText(failed ? "TRY AGAIN" : "DOWNLOAD AGAIN");
        if (failed) errorLine.setText(problem.isEmpty() ? "Something went wrong. Open LOG." : problem);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private static void delete(File f) {
        File[] inside = f.listFiles();
        if (inside != null) for (File c : inside) delete(c);
        f.delete();
    }

    @Override
    public void onBackPressed() {
        if (settings != null) {
            root.removeView(settings);
            settings = null;
        } else if (running) {
            moveTaskToBack(true);
        } else if (rows != null && rows.isAttachedToWindow()) {
            home("");
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (engine != null) engine.destroy();
        super.onDestroy();
    }
}
