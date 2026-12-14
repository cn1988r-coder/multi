package com.multitv.player.ui;

import android.content.Intent;

import com.multitv.player.data.CatalogStore;
import com.multitv.player.data.Models;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Filmes: categorias + grade de pôsteres, tudo do cache local. */
public final class MoviesActivity extends CatalogActivity {

    private final Map<Integer, Models.VodItem> byId = new ConcurrentHashMap<>();

    @Override
    protected int sidebarIndex() {
        return 2;
    }

    @Override
    protected String section() {
        return CatalogStore.SEC_VOD;
    }

    @Override
    protected String initialCategoryId() {
        return getIntent().getStringExtra("category_id");
    }

    @Override
    protected List<PosterEntry> fetchPage(String catId, int offset, int limit) {
        return toEntries(catalog().vodPage(catId, offset, limit));
    }

    @Override
    protected int fetchCount(String catId) {
        return catalog().count(CatalogStore.SEC_VOD, catId);
    }

    @Override
    protected List<PosterEntry> fetchSearchPage(String q, int offset, int limit) {
        return toEntries(catalog().searchVodPage(q, offset, limit));
    }

    @Override
    protected int fetchSearchCount(String q) {
        return catalog().searchCount(CatalogStore.SEC_VOD, q);
    }

    private List<PosterEntry> toEntries(List<Models.VodItem> items) {
        List<PosterEntry> out = new ArrayList<>();
        for (Models.VodItem it : items) {
            byId.put(it.streamId, it);
            out.add(new PosterEntry(it.streamId, it.name, it.icon, infoLine(it)));
        }
        return out;
    }

    /** Linha de informação da lista: ano (quando o servidor informa) e nota. */
    private static String infoLine(Models.VodItem it) {
        List<String> parts = new ArrayList<>();
        if (it.year != null && !it.year.isEmpty()) parts.add(it.year);
        if (it.rating != null && !it.rating.isEmpty() && !"0".equals(it.rating)) {
            parts.add("Nota " + it.rating);
        }
        return android.text.TextUtils.join("  •  ", parts);
    }

    @Override
    protected List<PosterEntry> favoriteEntries() {
        List<PosterEntry> out = new ArrayList<>();
        for (Models.SavedItem it : prefs.favorites()) {
            if ("movie".equals(it.kind)) {
                out.add(new PosterEntry(it.id, it.name, it.image));
                if (!byId.containsKey(it.id)) {
                    Models.VodItem full = catalog().vodById(it.id);
                    byId.put(it.id, full != null ? full
                            : new Models.VodItem(it.id, it.name, it.image, "", it.extra, "", ""));
                }
            }
        }
        return out;
    }

    @Override
    protected void onEntryClicked(PosterEntry entry) {
        Models.VodItem it = byId.get(entry.id);
        Intent intent = new Intent(this, MovieDetailActivity.class);
        intent.putExtra("stream_id", entry.id);
        intent.putExtra("name", entry.name);
        intent.putExtra("icon", entry.image);
        intent.putExtra("ext", it != null ? it.containerExtension : "mp4");
        intent.putExtra("rating", it != null ? it.rating : "");
        startActivity(intent);
    }

    @Override
    protected String searchTitle() {
        return "Buscar filme";
    }

    @Override
    protected String searchHint() {
        return "Digite o nome do filme…";
    }
}
