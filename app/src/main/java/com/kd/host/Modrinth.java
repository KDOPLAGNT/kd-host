package com.kd.host;

import org.json.*;
import java.io.File;
import java.net.URLEncoder;
import java.util.*;

/** Plugin and mod search and install, including required dependencies. */
final class Modrinth {
    private static final String API = "https://api.modrinth.com/v2/";

    static JSONArray search(Software s, String version, String query) throws Exception {
        JSONArray loaders = new JSONArray();
        for (String l : s.loaders()) loaders.put("categories:" + l);
        JSONArray facets = new JSONArray().put(loaders);
        if (s != Software.VELOCITY) facets.put(new JSONArray().put("versions:" + version));
        if (s == Software.FABRIC) facets.put(new JSONArray().put("server_side:required").put("server_side:optional"));
        return new JSONObject(Net.text(API + "search?limit=40&query=" + enc(query) + "&facets=" + enc(facets.toString())))
                .getJSONArray("hits");
    }

    static int install(Software s, String version, String project, File folder) throws Exception {
        return install(s, version, project, folder, new HashSet<>());
    }

    private static int install(Software s, String version, String project, File folder, Set<String> seen) throws Exception {
        if (!seen.add(project)) return 0;
        String url = API + "project/" + enc(project) + "/version?loaders=" + enc(new JSONArray(s.loaders()).toString());
        if (s != Software.VELOCITY) url += "&game_versions=" + enc(new JSONArray().put(version).toString());
        JSONArray versions = new JSONArray(Net.text(url));
        if (versions.length() == 0) throw new Exception("এই সার্ভার ভার্সনের জন্য ফাইল নেই");
        JSONObject latest = versions.getJSONObject(0);
        JSONArray files = latest.getJSONArray("files");
        JSONObject file = files.getJSONObject(0);
        for (int i = 0; i < files.length(); i++)
            if (files.getJSONObject(i).getBoolean("primary")) file = files.getJSONObject(i);
        folder.mkdirs();
        // the name comes from the web, so keep only its last path part
        Net.download(file.getString("url"), new File(folder, new File(file.getString("filename")).getName()));
        int count = 1;
        JSONArray deps = latest.getJSONArray("dependencies");
        for (int i = 0; i < deps.length(); i++) {
            JSONObject d = deps.getJSONObject(i);
            if (d.getString("dependency_type").equals("required") && !d.isNull("project_id"))
                count += install(s, version, d.getString("project_id"), folder, seen);
        }
        return count;
    }

    private static String enc(String s) throws Exception { return URLEncoder.encode(s, "UTF-8"); }
}
