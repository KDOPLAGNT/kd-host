package com.kd.host;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

final class Net {
    private static final String AGENT = "KDHost/0.1 (https://github.com/KDOPLAGNT/kd-host)";

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestProperty("User-Agent", AGENT);
        c.setConnectTimeout(20000);
        c.setReadTimeout(60000);
        int code = c.getResponseCode();
        if (code != 200) { c.disconnect(); throw new IOException("সার্ভার থেকে উত্তর " + code); }
        return c;
    }

    static String text(String url) throws IOException {
        try (InputStream in = open(url).getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            copy(in, out);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /** Downloads to a .part file first so a broken download never replaces a good file. */
    static void download(String url, File target) throws IOException {
        File part = new File(target.getPath() + ".part");
        try (InputStream in = open(url).getInputStream(); OutputStream out = new FileOutputStream(part)) {
            copy(in, out);
        } catch (IOException e) {
            part.delete();
            throw e;
        }
        if (!part.renameTo(target)) throw new IOException("ফাইল সেভ হয়নি");
    }

    static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] b = new byte[65536];
        for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
    }
}
