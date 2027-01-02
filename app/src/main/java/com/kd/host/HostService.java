package com.kd.host;

import android.app.*;
import android.content.Intent;
import android.os.*;
import java.io.*;
import java.util.UUID;

/** Unpacks the bundled runtime once, then keeps the panel (and its servers) running. */
public class HostService extends Service {
    static final int PORT = 8127;
    static final String TOKEN = UUID.randomUUID().toString() + UUID.randomUUID();
    static volatile String status = "প্রস্তুত হচ্ছে…";
    static volatile boolean ready;

    private java.lang.Process panel;
    private PowerManager.WakeLock wake;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationChannel channel = new NotificationChannel("host", "KD Host", NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
        startForeground(1, new Notification.Builder(this, "host")
                .setSmallIcon(R.drawable.icon).setContentTitle("KD Host চালু আছে")
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                        PendingIntent.FLAG_IMMUTABLE)).build());
        wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kdhost:server");
        wake.acquire();
        new Thread(this::boot).start();
    }

    private void boot() {
        try {
            File usr = unpack();
            File app = new File(getFilesDir(), "panel");
            app.mkdirs();
            for (String name : getAssets().list("panel"))
                try (InputStream in = getAssets().open("panel/" + name);
                     OutputStream out = new FileOutputStream(new File(app, name))) { copy(in, out); }
            ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
            getSystemService(ActivityManager.class).getMemoryInfo(memory);
            long total = memory.totalMem / 1048576;
            ProcessBuilder b = new ProcessBuilder(new File(usr, "bin/python3").getPath(), "server.py")
                    .directory(app).redirectErrorStream(true).redirectOutput(new File(getFilesDir(), "panel.log"));
            b.environment().put("LD_LIBRARY_PATH", new File(usr, "lib").getPath());
            b.environment().put("PYTHONHOME", usr.getPath());
            b.environment().put("SSL_CERT_FILE", new File(usr, "etc/tls/cert.pem").getPath());
            b.environment().put("TMPDIR", getCacheDir().getPath());
            b.environment().put("KD_JAVA", findJava(usr));
            b.environment().put("KD_DATA", new File(getFilesDir(), "data").getPath());
            b.environment().put("KD_TOKEN", TOKEN);
            b.environment().put("KD_RAM_MB", Long.toString(Math.max(512, Math.min(2048, total / 4))));
            b.environment().put("KD_MAX_RAM", Long.toString(Math.max(768, total / 2)));
            b.environment().put("KD_MAX_RUNNING", "1");
            b.environment().put("PORT", Integer.toString(PORT));
            panel = b.start();
            Thread.sleep(2500);
            if (!panel.isAlive()) throw new IOException("প্যানেল চালু হয়নি");
            ready = true;
        } catch (Exception e) {
            status = "সমস্যা: " + e.getMessage();
        }
    }

    private File unpack() throws Exception {
        File usr = new File(getFilesDir(), "usr");
        File done = new File(getFilesDir(), "runtime-" + getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime);
        if (done.exists()) return usr;
        status = "প্রথমবার সেটআপ হচ্ছে… প্রায় এক মিনিট";
        File archive = new File(getCacheDir(), "runtime.tgz");
        try (InputStream in = getAssets().open("runtime.bin"); OutputStream out = new FileOutputStream(archive)) {
            copy(in, out);
        }
        run("/system/bin/rm", "-rf", usr.getPath());
        run("/system/bin/tar", "-xzf", archive.getPath(), "-C", getFilesDir().getPath());
        archive.delete();
        done.createNewFile();
        return usr;
    }

    private static void run(String... command) throws Exception {
        if (new ProcessBuilder(command).inheritIO().start().waitFor() != 0) throw new IOException("ফাইল খোলা যায়নি, জায়গা দেখুন");
    }

    private static String findJava(File usr) throws IOException {
        File[] all = new File(usr, "lib/jvm").listFiles();
        if (all != null)
            for (File f : all)
                if (new File(f, "bin/java").exists()) return new File(f, "bin/java").getPath();
        throw new IOException("Java পাওয়া যায়নি");
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[65536];
        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
    }

    @Override
    public void onDestroy() {
        if (panel != null) panel.destroy();
        if (wake.isHeld()) wake.release();
        ready = false;
        super.onDestroy();
    }
}
