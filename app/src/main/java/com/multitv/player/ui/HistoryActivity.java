package com.multitv.player.ui;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.multitv.player.R;
import com.multitv.player.data.HistoryStore;
import com.multitv.player.data.Models;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Tela do relógio: Favoritos (persistidos) e Histórico DE VERDADE —
 * canais, filmes e episódios assistidos, com data/hora, registrados
 * pelo player a cada reprodução (HistoryStore). Abrir um item:
 * canal toca de novo; filme/série abre o detalhe.
 */
public final class HistoryActivity extends BaseActivity {

    private HistoryAdapter favAdapter;
    private WatchHistoryAdapter histAdapter;
    private TextView tvFavsEmpty, tvHistEmpty;
    private HistoryStore historyStore;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_history);
        applyOverscan(findViewById(R.id.history_content));

        RecyclerView rvFavs = findViewById(R.id.rv_favs);
        RecyclerView rvHistory = findViewById(R.id.rv_history);
        tvFavsEmpty = findViewById(R.id.tv_favs_empty);
        tvHistEmpty = findViewById(R.id.tv_hist_empty);
        historyStore = new HistoryStore(historyFile());

        rvFavs.setLayoutManager(new LinearLayoutManager(this));
        rvHistory.setLayoutManager(new LinearLayoutManager(this));
        rvFavs.setItemAnimator(null);
        rvHistory.setItemAnimator(null);

        favAdapter = new HistoryAdapter(this::openItem);
        histAdapter = new WatchHistoryAdapter(this::openHistoryItem);
        rvFavs.setAdapter(favAdapter);
        rvHistory.setAdapter(histAdapter);

        setupSidebar(4, R.id.rv_favs);
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        List<Models.SavedItem> favs = prefs.favorites();
        List<Models.HistoryEntry> hist = historyStore.list();
        favAdapter.setItems(favs);
        histAdapter.setItems(hist);
        tvFavsEmpty.setVisibility(favs.isEmpty() ? View.VISIBLE : View.GONE);
        tvHistEmpty.setVisibility(hist.isEmpty() ? View.VISIBLE : View.GONE);
        if (!favs.isEmpty()) {
            findViewById(R.id.rv_favs).post(() -> {
                RecyclerView rv = findViewById(R.id.rv_favs);
                RecyclerView.ViewHolder vh = rv.findViewHolderForAdapterPosition(0);
                if (vh != null) vh.itemView.requestFocus();
            });
        }
    }

    /** Favorito: canal abre o player; filme/série abre o detalhe. */
    private void openItem(Models.SavedItem item) {
        if ("live".equals(item.kind)) {
            openLive(item.id, item.name, item.image);
        } else if ("movie".equals(item.kind)) {
            Intent it = new Intent(this, MovieDetailActivity.class);
            it.putExtra("stream_id", item.id);
            it.putExtra("name", item.name);
            it.putExtra("icon", item.image);
            it.putExtra("ext", item.extra);
            startActivity(it);
        } else if ("series".equals(item.kind)) {
            Intent it = new Intent(this, SeriesDetailActivity.class);
            it.putExtra("series_id", item.id);
            it.putExtra("name", item.name);
            it.putExtra("cover", item.image);
            startActivity(it);
        }
    }

    /** Histórico: canal toca de novo; filme abre o detalhe; episódio abre o detalhe da série. */
    private void openHistoryItem(Models.HistoryEntry e) {
        if ("live".equals(e.kind)) {
            openLive(e.contentId, e.title, e.image);
        } else if ("movie".equals(e.kind)) {
            Intent it = new Intent(this, MovieDetailActivity.class);
            it.putExtra("stream_id", e.contentId);
            it.putExtra("name", e.title);
            it.putExtra("icon", e.image);
            it.putExtra("ext", e.favExtra);
            startActivity(it);
        } else if ("episode".equals(e.kind)) {
            Intent it = new Intent(this, SeriesDetailActivity.class);
            it.putExtra("series_id", e.favId);
            it.putExtra("name",
                e.parentName != null && !e.parentName.isEmpty() ? e.parentName : e.title);
            it.putExtra("cover", e.image);
            startActivity(it);
        }
    }

    private void openLive(int streamId, String name, String image) {
        Models.LiveChannel ch = new Models.LiveChannel(streamId, name, image, "", "");
        Models.ChannelGroup g = new Models.ChannelGroup();
        g.baseName = name;
        g.variants.add(ch);
        g.defaultIndex = 0;
        List<Models.ChannelGroup> groups = new ArrayList<>();
        groups.add(g);
        Intent it = new Intent(this, PlayerActivity.class);
        it.putExtra("mode", "live");
        it.putExtra("groups", new ArrayList<>(groups));
        it.putExtra("index", 0);
        startActivity(it);
    }
}
