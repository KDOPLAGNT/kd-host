package com.kd.host;

import android.app.*;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.*;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Flat, list-based screens on a simple back stack. No cards or boxes. */
public class MainActivity extends Activity {
    private static final int TEXT = 0xFFECEFEE, MUTED = 0xFF8B9593, ACCENT = 0xFF4ADE9A,
            LINE = 0xFF222829, DANGER = 0xFFFF6B6B;
    private static final int PICK = 1;

    private final Deque<Runnable> stack = new ArrayDeque<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private LinearLayout body;
    private File root, uploadInto;
    private boolean busy;
    private int screen;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        root = new File(getFilesDir(), "servers");
        root.mkdirs();
        go(this::home);
    }

    @Override
    protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }

    private void go(Runnable s) { stack.push(s); s.run(); }

    private void refresh() { if (!stack.isEmpty()) stack.peek().run(); }

    @Override
    public void onBackPressed() {
        if (busy) { toast("কাজ শেষ হওয়া পর্যন্ত অপেক্ষা করুন"); return; }
        stack.pop();
        if (stack.isEmpty()) super.onBackPressed(); else refresh();
    }

    // ---------- screens ----------

    private void home() {
        page("KD Host", "আপনার সার্ভারগুলো");
        List<Server> servers = Server.all(root);
        for (Server s : servers)
            row(s.name, s.software.title + "  " + s.version, TEXT, () -> go(() -> server(s)));
        if (servers.isEmpty()) note("এখনো কোনো সার্ভার নেই।");
        action("+  নতুন সার্ভার", () -> go(this::chooseSoftware));
    }

    private void chooseSoftware() {
        page("সফটওয়্যার", "কোন ধরনের সার্ভার?");
        for (Software s : Software.values())
            row(s.title, s.about, TEXT, () -> go(() -> chooseVersion(s)));
    }

    private void chooseVersion(Software s) {
        page(s.title, "ভার্সন বেছে নিন");
        EditText search = input("ভার্সন খুঁজুন", "");
        LinearLayout list = column();
        body.addView(search);
        body.addView(list);
        load(s::versions, versions -> {
            Runnable fill = () -> {
                list.removeAllViews();
                String q = search.getText().toString().trim();
                for (String v : versions)
                    if (v.contains(q)) row(list, v, null, TEXT, () -> askName(s, v));
            };
            search.addTextChangedListener(new TextWatcher() {
                public void beforeTextChanged(CharSequence c, int a, int b, int d) { }
                public void onTextChanged(CharSequence c, int a, int b, int d) { fill.run(); }
                public void afterTextChanged(Editable e) { }
            });
            fill.run();
        });
    }

    private void askName(Software s, String version) {
        EditText name = input("সার্ভারের নাম", s.title + " " + version);
        dialog("নতুন সার্ভার", name, "ডাউনলোড", () -> {
            String n = name.getText().toString().replace("\n", " ").trim();
            work("ডাউনলোড হচ্ছে…", () -> Server.create(root, n.isEmpty() ? s.title : n, s, version), made -> {
                stack.clear();
                stack.push(this::home);
                go(() -> server(made));
            });
        });
    }

    private void server(Server s) {
        page(s.name, s.software.title + "  " + s.version);
        String folder = s.software.addonFolder();
        if (folder != null)
            row(folder.equals("mods") ? "মড ইনস্টল" : "প্লাগইন ইনস্টল", "Modrinth থেকে", TEXT, () -> go(() -> addons(s)));
        row("ফাইল", "দেখা, এডিট, আপলোড, ডিলিট", TEXT, () -> go(() -> files(s, s.dir)));
        File properties = new File(s.dir, "server.properties");
        if (properties.exists())
            row("সার্ভার সেটিং", "server.properties", TEXT, () -> go(() -> editor(properties)));
        row("ব্যাকআপ", "পুরো সার্ভার zip করে রাখা", TEXT, () ->
                work("ব্যাকআপ হচ্ছে…", () -> s.backup(new File(getFilesDir(), "backups")), zip -> toast("ব্যাকআপ হয়েছে: " + zip.getName())));
        row("সার্ভার মুছুন", null, DANGER, () -> confirm(s.name + " মুছে ফেলবেন? ওয়ার্ল্ডও মুছে যাবে।", () -> {
            Server.delete(s.dir);
            onBackPressed();
        }));
        note("সার্ভার চালানো (Start, console) পরের আপডেটে আসবে।");
    }

    private void addons(Server s) {
        page(s.software.addonFolder().equals("mods") ? "মড" : "প্লাগইন", s.software.title + "  " + s.version);
        EditText search = input("নাম লিখে সার্চ চাপুন", "");
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        LinearLayout list = column();
        body.addView(search);
        body.addView(list);
        Consumer<String> find = q -> load(() -> Modrinth.search(s.software, s.version, q), hits -> {
            list.removeAllViews();
            for (int i = 0; i < hits.length(); i++) {
                JSONObject h = hits.optJSONObject(i);
                String title = h.optString("title");
                row(list, title, h.optString("description"), TEXT, () -> confirm(title + " ইনস্টল করবেন?", () ->
                        work("ইনস্টল হচ্ছে…", () -> Modrinth.install(s.software, s.version, h.getString("project_id"),
                                new File(s.dir, s.software.addonFolder())), n -> toast(n + "টি ফাইল ইনস্টল হয়েছে"))));
            }
            if (hits.length() == 0) text(list, "কিছু পাওয়া যায়নি।", 14, MUTED);
        });
        search.setOnEditorActionListener((v, id, e) -> { find.accept(v.getText().toString()); return true; });
        find.accept("");
    }

    private void files(Server s, File dir) {
        page(dir.equals(s.dir) ? "ফাইল" : dir.getName(), s.name);
        File[] list = dir.listFiles();
        if (list == null) list = new File[0];
        Arrays.sort(list, (a, b) -> a.isDirectory() != b.isDirectory()
                ? (a.isDirectory() ? -1 : 1) : a.getName().compareToIgnoreCase(b.getName()));
        for (File f : list) {
            if (f.getName().equals("kdhost.json")) continue;
            View v = row(f.getName(), f.isDirectory() ? "ফোল্ডার" : size(f.length()), TEXT, () -> {
                if (f.isDirectory()) go(() -> files(s, f));
                else if (f.length() < 200_000 && f.getName().matches("(?i).*\\.(txt|properties|yml|yaml|json|toml|conf|cfg|log|sh)"))
                    go(() -> editor(f));
                else toast("এই ফাইল এডিট করা যায় না");
            });
            v.setOnLongClickListener(x -> {
                confirm(f.getName() + " মুছবেন?", () -> { Server.delete(f); refresh(); });
                return true;
            });
        }
        note("মুছতে চাপ দিয়ে ধরে রাখুন।");
        action("ফাইল আপলোড", () -> {
            uploadInto = dir;
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK);
        });
    }

    private void editor(File f) {
        page(f.getName(), "এডিট করে সেভ করুন");
        String content = "";
        try { content = Server.read(f); } catch (IOException e) { toast("পড়া যায়নি"); return; }
        EditText e = new EditText(this);
        e.setText(content);
        e.setTextColor(TEXT);
        e.setTextSize(13);
        e.setTypeface(Typeface.MONOSPACE);
        e.setBackground(null);
        e.setGravity(Gravity.TOP);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        body.addView(e);
        action("সেভ", () -> {
            try { Server.write(f, e.getText().toString()); toast("সেভ হয়েছে"); }
            catch (IOException x) { toast("সেভ হয়নি"); }
        });
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request != PICK || result != RESULT_OK || data == null || uploadInto == null) return;
        Uri uri = data.getData();
        File into = uploadInto;
        work("আপলোড হচ্ছে…", () -> {
            String name = "upload";
            try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
                if (c != null && c.moveToFirst())
                    name = c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME));
            }
            File target = new File(into, new File(name).getName());
            try (InputStream in = getContentResolver().openInputStream(uri);
                 OutputStream out = new FileOutputStream(target)) {
                Net.copy(in, out);
            }
            return target;
        }, f -> refresh());
    }

    // ---------- background work ----------

    /** Loads data for the current screen and drops the result if the user has moved on. */
    private <T> void load(Callable<T> task, Consumer<T> done) {
        int from = screen;
        TextView wait = text(body, "লোড হচ্ছে…", 14, MUTED);
        worker.execute(() -> {
            try {
                T value = task.call();
                runOnUiThread(() -> { if (from == screen) { body.removeView(wait); done.accept(value); } });
            } catch (Exception e) {
                runOnUiThread(() -> { if (from == screen) wait.setText("লোড হয়নি: " + e.getMessage()); });
            }
        });
    }

    /** Runs a change behind a blocking dialog so it cannot be started twice. */
    private <T> void work(String message, Callable<T> task, Consumer<T> done) {
        busy = true;
        AlertDialog wait = new AlertDialog.Builder(this).setMessage(message).setCancelable(false).show();
        worker.execute(() -> {
            T value = null;
            Exception failed = null;
            try { value = task.call(); } catch (Exception e) { failed = e; }
            T result = value;
            Exception error = failed;
            runOnUiThread(() -> {
                busy = false;
                if (isDestroyed()) return;
                wait.dismiss();
                if (error != null) toast("হয়নি: " + error.getMessage()); else done.accept(result);
            });
        });
    }

    // ---------- widgets ----------

    private void page(String title, String subtitle) {
        screen++;
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        body = column();
        body.setPadding(dp(22), dp(28), dp(22), dp(32));
        scroll.addView(body);
        setContentView(scroll);
        text(body, title, 28, TEXT).setTypeface(Typeface.DEFAULT_BOLD);
        text(body, subtitle, 14, MUTED).setPadding(0, dp(2), 0, dp(18));
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private TextView text(ViewGroup parent, String value, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(sp);
        t.setTextColor(color);
        parent.addView(t);
        return t;
    }

    private View row(String title, String subtitle, int color, Runnable tap) {
        return row(body, title, subtitle, color, tap);
    }

    private View row(ViewGroup parent, String title, String subtitle, int color, Runnable tap) {
        LinearLayout r = column();
        r.setPadding(0, dp(14), 0, dp(14));
        text(r, title, 17, color);
        if (subtitle != null) text(r, subtitle, 13, MUTED).setMaxLines(2);
        r.setOnClickListener(v -> tap.run());
        parent.addView(r);
        View line = new View(this);
        line.setBackgroundColor(LINE);
        parent.addView(line, new LinearLayout.LayoutParams(-1, dp(1)));
        return r;
    }

    private void action(String label, Runnable tap) {
        TextView t = text(body, label, 16, ACCENT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(20), 0, dp(20));
        t.setOnClickListener(v -> tap.run());
    }

    private void note(String value) { text(body, value, 13, MUTED).setPadding(0, dp(16), 0, 0); }

    private EditText input(String hint, String value) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setSingleLine();
        return e;
    }

    private void dialog(String title, View view, String ok, Runnable yes) {
        new AlertDialog.Builder(this).setTitle(title).setView(view)
                .setPositiveButton(ok, (d, w) -> yes.run()).setNegativeButton("বাতিল", null).show();
    }

    private void confirm(String message, Runnable yes) {
        new AlertDialog.Builder(this).setMessage(message)
                .setPositiveButton("হ্যাঁ", (d, w) -> yes.run()).setNegativeButton("না", null).show();
    }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }

    private String size(long b) {
        return b < 1024 ? b + " B" : b < 1048576 ? b / 1024 + " KB" : b / 1048576 + " MB";
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
