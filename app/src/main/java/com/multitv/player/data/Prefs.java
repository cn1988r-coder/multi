package com.multitv.player.data;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Persistência: credenciais, motor e favoritos. */
public final class Prefs {

    private static final String FILE = "multitv_prefs";
    private static final String K_URL = "url";
    private static final String K_USER = "user";
    private static final String K_PASS = "pass";
    private static final String K_ENGINE = "engine"; // "exo" | "system"
    private static final String K_FAVS = "favorites";
    private static final String K_ACTIVE_LIST = "active_list_id";

    private final SharedPreferences sp;

    public Prefs(Context ctx) {
        sp = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    // ---- credenciais ----
    public String url() { return sp.getString(K_URL, ""); }
    public String user() { return sp.getString(K_USER, ""); }
    public String pass() { return sp.getString(K_PASS, ""); }
    public boolean hasCredentials() {
        return !url().isEmpty() && !user().isEmpty();
    }
    public void saveCredentials(String url, String user, String pass) {
        sp.edit().putString(K_URL, url).putString(K_USER, user).putString(K_PASS, pass).apply();
    }
    public void clearCredentials() {
        sp.edit().remove(K_URL).remove(K_USER).remove(K_PASS).apply();
    }

    // ---- motor de reprodução ----
    public String engine() { return sp.getString(K_ENGINE, "exo"); }
    public void setEngine(String e) { sp.edit().putString(K_ENGINE, e).apply(); }
    public boolean isExo() { return !"system".equals(engine()); }

    // ---- lista ativa (1.3: vários servidores no mesmo app) ----
    /** Id da lista ativa (ServerLists); "" enquanto não há lista. */
    public String activeListId() { return sp.getString(K_ACTIVE_LIST, ""); }
    public void setActiveListId(String id) {
        sp.edit().putString(K_ACTIVE_LIST, id == null ? "" : id).apply();
    }

    // ---- favoritos (SEPARADOS por lista; a l1 usa a chave legada) ----
    private String favKey() { return ServerLists.favoritesKey(activeListId()); }

    public List<Models.SavedItem> favorites() { return readList(favKey()); }

    /** Apaga os favoritos de uma lista específica (ao removê-la). */
    public void clearFavoritesFor(String listId) {
        sp.edit().remove(ServerLists.favoritesKey(listId)).apply();
    }

    public boolean isFavorite(String kind, int id) {
        for (Models.SavedItem it : favorites()) {
            if (it.kind.equals(kind) && it.id == id) return true;
        }
        return false;
    }

    /** Retorna true se virou favorito, false se foi removido. */
    public boolean toggleFavorite(Models.SavedItem item) {
        List<Models.SavedItem> list = favorites();
        for (int i = 0; i < list.size(); i++) {
            Models.SavedItem it = list.get(i);
            if (it.kind.equals(item.kind) && it.id == item.id) {
                list.remove(i);
                writeList(favKey(), list);
                return false;
            }
        }
        list.add(0, item);
        writeList(favKey(), list);
        return true;
    }

    // ---- histórico ----
    // O histórico de verdade (com data/hora) vive na HistoryStore,
    // alimentado pelo player. Aqui ficam só os favoritos.

    // ---- serialização ----
    private List<Models.SavedItem> readList(String key) {
        List<Models.SavedItem> out = new ArrayList<>();
        String raw = sp.getString(key, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                out.add(new Models.SavedItem(
                    o.optString("kind"), o.optInt("id"), o.optString("name"),
                    o.optString("image"), o.optString("extra")));
            }
        } catch (JSONException ignored) { }
        return out;
    }

    private void writeList(String key, List<Models.SavedItem> list) {
        JSONArray arr = new JSONArray();
        try {
            for (Models.SavedItem it : list) {
                JSONObject o = new JSONObject();
                o.put("kind", it.kind);
                o.put("id", it.id);
                o.put("name", it.name);
                o.put("image", it.image == null ? "" : it.image);
                o.put("extra", it.extra == null ? "" : it.extra);
                arr.put(o);
            }
        } catch (JSONException ignored) { }
        sp.edit().putString(key, arr.toString()).apply();
    }
}
