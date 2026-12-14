package com.multitv.player.ui;

import android.content.Intent;

import com.multitv.player.data.CatalogStore;
import com.multitv.player.data.Models;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Séries: categorias + grade de pôsteres, tudo do cache local. */
public final class SeriesActivity extends CatalogActivity {

    private final Map<Integer, Models.SeriesItem> byId = new ConcurrentHashMap<>();

    @Override
    protected int sidebarIndex() {
        return 3;
    }

    @Override
    protected String section() {
        return CatalogStore.SEC_SERIES;
    }

    @Override
    protected List<PosterEntry> fetchPage(String catId, int offset, int limit) {
        return toEntries(catalog().seriesPage(catId, offset, limit));
    }

    @Override
    protected int fetchCount(String catId) {
        return catalog().count(CatalogStore.SEC_SERIES, catId);
    }

    @Override
    protected List<PosterEntry> fetchSearchPage(String q, int offset, int limit) {
        return toEntries(catalog().searchSeriesPage(q, offset, limit));
    }

    @Override
    protected int fetchSearchCount(String q) {
        return catalog().searchCount(CatalogStore.SEC_SERIES, q);
    }

    private List<PosterEntry> toEntries(List<Models.SeriesItem> items) {
        List<PosterEntry> out = new ArrayList<>();
        for (Models.SeriesItem it : items) {
            byId.put(it.seriesId, it);
            out.add(new PosterEntry(it.seriesId, it.name, it.cover, infoLine(it)));
        }
        return out;
    }

    /**
     * Linha de informação da lista: ano e nota. (O número de temporadas
     * NÃO vem na chamada de lista do servidor — só no detalhe da série —
     * então não é exibido aqui em vez de inventado.)
     */
    private static String infoLine(Models.SeriesItem it) {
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
            if ("series".equals(it.kind)) {
                out.add(new PosterEntry(it.id, it.name, it.image));
                if (!byId.containsKey(it.id)) {
                    byId.put(it.id, new Models.SeriesItem(it.id, it.name, it.image, "", "", "", ""));
                }
            }
        }
        return out;
    }

    @Override
    protected void onEntryClicked(PosterEntry entry) {
        Models.SeriesItem it = byId.get(entry.id);
        Intent intent = new Intent(this, SeriesDetailActivity.class);
        intent.putExtra("series_id", entry.id);
        intent.putExtra("name", entry.name);
        intent.putExtra("cover", entry.image);
        intent.putExtra("plot", it != null ? it.plot : "");
        intent.putExtra("rating", it != null ? it.rating : "");
        intent.putExtra("year", it != null ? it.year : "");
        startActivity(intent);
    }

    @Override
    protected String searchTitle() {
        return "Buscar série";
    }

    @Override
    protected String searchHint() {
        return "Digite o nome da série…";
    }
}
