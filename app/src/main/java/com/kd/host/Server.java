package com.kd.host;

import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;

/** One server = one folder holding kdhost.json and the server files. */
final class Server {
    final File dir;
    final String name, version;
    final Software software;

    private Server(File dir, String name, Software software, String version) {
        this.dir = dir; this.name = name; this.software = software; this.version = version;
    }

    static List<Server> all(File root) {
        List<Server> list = new ArrayList<>();
        File[] dirs = root.listFiles(File::isDirectory);
        if (dirs == null) return list;
        Arrays.sort(dirs);
        for (File d : dirs) {
            try {
                JSONObject o = new JSONObject(read(new File(d, "kdhost.json")));
                list.add(new Server(d, o.getString("name"), Software.valueOf(o.getString("software")), o.getString("version")));
            } catch (Exception ignored) { }
        }
        return list;
    }

    static Server create(File root, String name, Software software, String version) throws Exception {
        File dir = new File(root, Long.toString(System.currentTimeMillis()));
        if (!dir.mkdirs()) throw new IOException("ফোল্ডার বানানো যায়নি");
        try {
            Net.download(software.jarUrl(version), new File(dir, "server.jar"));
            write(new File(dir, "kdhost.json"), new JSONObject()
                    .put("name", name).put("software", software.name()).put("version", version).toString());
            int port = 25565 + all(root).size() - 1;
            if (software != Software.VELOCITY)
                write(new File(dir, "server.properties"), "server-port=" + port + "\nmotd=" + name + "\nmax-players=20\n");
        } catch (Exception e) {
            delete(dir);
            throw e;
        }
        return new Server(dir, name, software, version);
    }

    File backup(File backups) throws IOException {
        backups.mkdirs();
        File zip = new File(backups, dir.getName() + "-" + System.currentTimeMillis() + ".zip");
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip))) {
            zip(out, dir, "");
        } catch (IOException e) {
            zip.delete();
            throw e;
        }
        return zip;
    }

    private static void zip(ZipOutputStream out, File folder, String prefix) throws IOException {
        File[] files = folder.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) { zip(out, f, prefix + f.getName() + "/"); continue; }
            out.putNextEntry(new ZipEntry(prefix + f.getName()));
            try (InputStream in = new FileInputStream(f)) { Net.copy(in, out); }
            out.closeEntry();
        }
    }

    static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    static void write(File f, String text) throws IOException {
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    static void delete(File f) {
        File[] children = f.listFiles();
        if (children != null && !Files.isSymbolicLink(f.toPath())) for (File c : children) delete(c);
        f.delete();
    }
}
