package com.iunx.mobile;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/** One saved computer running the DSH phone gateway. */
final class Server {
    String name = "";
    String host = "";
    int port = 0;

    String address() { return host + ":" + port; }

    String url() { return "http://" + host + ":" + port + "/"; }

    static List<Server> load(SharedPreferences prefs) {
        List<Server> out = new ArrayList<Server>();
        try {
            JSONArray array = new JSONArray(prefs.getString("list", "[]"));
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.getJSONObject(i);
                Server s = new Server();
                s.name = o.optString("name");
                s.host = o.optString("host");
                s.port = o.optInt("port");
                if (s.host.length() > 0 && s.port > 0) out.add(s);
            }
        } catch (Exception ignored) {}
        return out;
    }

    static void save(SharedPreferences prefs, List<Server> servers) {
        JSONArray array = new JSONArray();
        for (Server s : servers) {
            JSONObject o = new JSONObject();
            try {
                o.put("name", s.name);
                o.put("host", s.host);
                o.put("port", s.port);
            } catch (Exception ignored) {}
            array.put(o);
        }
        prefs.edit().putString("list", array.toString()).apply();
    }

    /** Replaces the entry with the same address, or puts the new one on top. */
    static void upsert(SharedPreferences prefs, Server target) {
        List<Server> servers = load(prefs);
        for (int i = 0; i < servers.size(); i++) {
            Server s = servers.get(i);
            if (s.host.equals(target.host) && s.port == target.port) {
                if (target.name.isEmpty()) target.name = s.name;
                servers.set(i, target);
                save(prefs, servers);
                return;
            }
        }
        if (target.name.isEmpty()) target.name = target.host;
        servers.add(0, target);
        save(prefs, servers);
    }

    static void remove(SharedPreferences prefs, Server target) {
        List<Server> servers = load(prefs);
        for (int i = 0; i < servers.size(); i++) {
            Server s = servers.get(i);
            if (s.host.equals(target.host) && s.port == target.port) { servers.remove(i); break; }
        }
        save(prefs, servers);
    }
}
