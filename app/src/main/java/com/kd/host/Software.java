package com.kd.host;

import org.json.*;
import java.net.URLEncoder;
import java.util.*;

/** Server software: version lists, jar links and the matching Modrinth loaders. */
enum Software {
    PAPER("Paper", "প্লাগইন সার্ভার, সবচেয়ে বেশি ব্যবহৃত"),
    PURPUR("Purpur", "Paper-এর মতো, বাড়তি সেটিং"),
    FOLIA("Folia", "অনেক প্লেয়ারের সার্ভারের জন্য"),
    VANILLA("Vanilla", "Mojang-এর আসল সার্ভার"),
    FABRIC("Fabric", "মড সার্ভার"),
    VELOCITY("Velocity", "একাধিক সার্ভার জোড়ার proxy");

    final String title, about;
    Software(String title, String about) { this.title = title; this.about = about; }

    private static final String FILL = "https://fill.papermc.io/v3/projects/";
    private static final String PURPUR_API = "https://api.purpurmc.org/v2/purpur";
    private static final String FABRIC_API = "https://meta.fabricmc.net/v2/versions/";
    private static final String MOJANG = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";

    /** Newest first. */
    List<String> versions() throws Exception {
        List<String> list = new ArrayList<>();
        switch (this) {
            case PAPER: case FOLIA: case VELOCITY: {
                JSONObject groups = new JSONObject(Net.text(FILL + name().toLowerCase(Locale.ROOT))).getJSONObject("versions");
                for (Iterator<String> it = groups.keys(); it.hasNext(); ) {
                    JSONArray a = groups.getJSONArray(it.next());
                    for (int i = 0; i < a.length(); i++) list.add(a.getString(i));
                }
                list.sort((a, b) -> compare(b, a));
                break;
            }
            case PURPUR: {
                JSONArray a = new JSONObject(Net.text(PURPUR_API)).getJSONArray("versions");
                for (int i = a.length() - 1; i >= 0; i--) list.add(a.getString(i));
                break;
            }
            case FABRIC: {
                JSONArray a = new JSONArray(Net.text(FABRIC_API + "game"));
                for (int i = 0; i < a.length(); i++)
                    if (a.getJSONObject(i).getBoolean("stable")) list.add(a.getJSONObject(i).getString("version"));
                break;
            }
            case VANILLA: {
                JSONArray a = new JSONObject(Net.text(MOJANG)).getJSONArray("versions");
                for (int i = 0; i < a.length(); i++)
                    if (a.getJSONObject(i).getString("type").equals("release")) list.add(a.getJSONObject(i).getString("id"));
                break;
            }
        }
        return list;
    }

    String jarUrl(String version) throws Exception {
        String v = URLEncoder.encode(version, "UTF-8");
        switch (this) {
            case PAPER: case FOLIA: case VELOCITY: {
                JSONArray builds = new JSONArray(Net.text(FILL + name().toLowerCase(Locale.ROOT) + "/versions/" + v + "/builds"));
                if (builds.length() == 0) throw new Exception("এই ভার্সনের কোনো বিল্ড নেই");
                JSONObject pick = builds.getJSONObject(0);
                for (int i = 0; i < builds.length(); i++)
                    if (builds.getJSONObject(i).getString("channel").equals("STABLE")) { pick = builds.getJSONObject(i); break; }
                return pick.getJSONObject("downloads").getJSONObject("server:default").getString("url");
            }
            case PURPUR:
                return PURPUR_API + "/" + v + "/latest/download";
            case FABRIC: {
                String loader = new JSONArray(Net.text(FABRIC_API + "loader")).getJSONObject(0).getString("version");
                String installer = new JSONArray(Net.text(FABRIC_API + "installer")).getJSONObject(0).getString("version");
                return FABRIC_API + "loader/" + v + "/" + loader + "/" + installer + "/server/jar";
            }
            default: {
                JSONArray a = new JSONObject(Net.text(MOJANG)).getJSONArray("versions");
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    if (!o.getString("id").equals(version)) continue;
                    JSONObject downloads = new JSONObject(Net.text(o.getString("url"))).getJSONObject("downloads");
                    if (!downloads.has("server")) throw new Exception("Mojang এই ভার্সনের সার্ভার দেয় না");
                    return downloads.getJSONObject("server").getString("url");
                }
                throw new Exception("ভার্সন পাওয়া যায়নি");
            }
        }
    }

    /** Folder for add-ons, or null when the software takes none. */
    String addonFolder() {
        if (this == VANILLA) return null;
        return this == FABRIC ? "mods" : "plugins";
    }

    List<String> loaders() {
        switch (this) {
            case PAPER: return Arrays.asList("paper", "spigot", "bukkit");
            case PURPUR: return Arrays.asList("purpur", "paper", "spigot", "bukkit");
            case FOLIA: return Collections.singletonList("folia");
            case FABRIC: return Collections.singletonList("fabric");
            case VELOCITY: return Collections.singletonList("velocity");
            default: return Collections.emptyList();
        }
    }

    static int compare(String a, String b) {
        String[] x = a.split("[.\\-]"), y = b.split("[.\\-]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            // a missing part counts as a final release, above "pre" or "rc"
            int p = i < x.length ? number(x[i]) : 0, q = i < y.length ? number(y[i]) : 0;
            if (p != q) return Integer.compare(p, q);
        }
        return 0;
    }

    private static int number(String s) {
        return s.matches("\\d{1,9}") ? Integer.parseInt(s) : -1;
    }
}
