package com.multitv.player.ui;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.multitv.player.R;
import com.multitv.player.data.ImageLoader;
import com.multitv.player.data.Models;
import com.multitv.player.data.ResumeStore;
import com.multitv.player.data.XtreamApi;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Detalhe da série: favorito, temporadas (chips) e episódios tocáveis
 *  (com a barrinha de progresso de cada episódio já começado). */
public final class SeriesDetailActivity extends BaseActivity {

    private int seriesId;
    private String name, cover;
    private LinearLayout llSeasons;
    private RecyclerView rvEpisodes;
    private EpisodeAdapter epAdapter;
    private ProgressBar pb;
    private TextView tvStatus;
    private ImageButton btnFav;
    private ResumeStore resumeStore;
    private Models.SeriesInfo info;
    private int selectedSeasonPos = 0;
    private final List<Button> seasonButtons = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_series_detail);
        applyOverscan(findViewById(R.id.sdetail_content));

        seriesId = getIntent().getIntExtra("series_id", 0);
        name = getIntent().getStringExtra("name");
        cover = getIntent().getStringExtra("cover");
        String plot = getIntent().getStringExtra("plot");
        String rating = getIntent().getStringExtra("rating");
        String year = getIntent().getStringExtra("year");

        TextView tvTitle = findViewById(R.id.tv_title);
        TextView tvMeta = findViewById(R.id.tv_meta);
        TextView tvPlot = findViewById(R.id.tv_plot);
        ImageView ivPoster = findViewById(R.id.iv_poster);
        llSeasons = findViewById(R.id.ll_seasons);
        rvEpisodes = findViewById(R.id.rv_episodes);
        pb = findViewById(R.id.pb_sdetail);
        tvStatus = findViewById(R.id.tv_status);
        btnFav = findViewById(R.id.btn_fav);
        resumeStore = new ResumeStore(resumeFile());

        btnFav.setSelected(prefs.isFavorite("series", seriesId));
        btnFav.setOnClickListener(v -> {
            boolean now = prefs.toggleFavorite(
                new Models.SavedItem("series", seriesId, name, cover, ""));
            btnFav.setSelected(now);
            Toast.makeText(this, now ? "Adicionado aos favoritos" : "Removido dos favoritos",
                Toast.LENGTH_SHORT).show();
        });

        tvTitle.setText(name);
        ImageLoader.get().loadSized(ivPoster, cover, 110, 162);
        List<String> meta = new ArrayList<>();
        if (year != null && !year.isEmpty()) meta.add(year);
        if (rating != null && !rating.isEmpty() && !"0".equals(rating)) meta.add("Nota " + rating);
        tvMeta.setText(android.text.TextUtils.join("  •  ", meta));
        tvPlot.setText(plot != null && !plot.isEmpty() ? plot : "Sem sinopse disponível.");

        rvEpisodes.setLayoutManager(new LinearLayoutManager(this));
        epAdapter = new EpisodeAdapter(this::playEpisode);
        rvEpisodes.setAdapter(epAdapter);

        setupSidebar(3, 0);

        api().seriesInfo(seriesId, new XtreamApi.Callback<Models.SeriesInfo>() {
            @Override public void onOk(Models.SeriesInfo si) {
                info = si;
                pb.setVisibility(View.GONE);
                if (si.seasons.isEmpty()) {
                    tvStatus.setText("Nenhum episódio encontrado.");
                    tvStatus.setVisibility(View.VISIBLE);
                    return;
                }
                buildSeasonChips();
                refreshEpisodeProgress();
                selectSeason(0, true);
            }
            @Override public void onError(String message) {
                pb.setVisibility(View.GONE);
                tvStatus.setText(message);
                tvStatus.setVisibility(View.VISIBLE);
            }
        });
    }

    private void buildSeasonChips() {
        llSeasons.removeAllViews();
        seasonButtons.clear();
        int density = Math.round(getResources().getDisplayMetrics().density);
        for (int i = 0; i < info.seasons.size(); i++) {
            final int pos = i;
            Button b = new Button(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, 48 * density);
            if (i > 0) lp.leftMargin = 10 * density;
            b.setLayoutParams(lp);
            b.setText("Temporada " + info.seasons.get(i));
            b.setTextSize(16);
            b.setTextColor(getColor(R.color.white));
            b.setBackgroundResource(R.drawable.bg_button_dark);
            b.setFocusable(true);
            b.setOnClickListener(v -> selectSeason(pos, true));
            llSeasons.addView(b);
            seasonButtons.add(b);
        }
    }

    private void selectSeason(int pos, boolean focusEpisodes) {
        selectedSeasonPos = pos;
        for (int i = 0; i < seasonButtons.size(); i++) {
            seasonButtons.get(i).setSelected(i == pos);
        }
        epAdapter.setItems(info.episodes.get(pos));
        if (focusEpisodes && !info.episodes.get(pos).isEmpty()) {
            rvEpisodes.post(() -> {
                RecyclerView.ViewHolder vh = rvEpisodes.findViewHolderForAdapterPosition(0);
                if (vh != null) vh.itemView.requestFocus();
            });
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshEpisodeProgress();
    }

    /** Recarrega as barrinhas de progresso dos episódios da loja de posições. */
    private void refreshEpisodeProgress() {
        if (epAdapter == null || resumeStore == null) return;
        Map<String, Integer> map = new HashMap<>();
        for (Models.ResumeEntry e : resumeStore.list()) {
            if ("episode".equals(e.kind) && e.key != null && e.key.startsWith("episode:")) {
                map.put(e.key.substring("episode:".length()),
                    (int) Math.round(e.fraction() * 1000));
            }
        }
        epAdapter.setProgress(map);
    }

    private void playEpisode(Models.Episode ep) {
        // O histórico é registrado pelo próprio player ao tocar.
        Intent it = new Intent(this, PlayerActivity.class);
        it.putExtra("mode", "vod");
        it.putExtra("url", api().episodeUrl(ep.id, ep.containerExtension));
        String epName = name + " — T" + ep.season + " E" + ep.episodeNum;
        if (ep.title != null && !ep.title.isEmpty()) epName += ": " + ep.title;
        it.putExtra("name", epName);
        it.putExtra("image", cover);
        it.putExtra("fav_kind", "series");
        it.putExtra("fav_id", seriesId);
        it.putExtra("fav_extra", "");
        it.putExtra("episode_id", ep.id);
        it.putExtra("series_name", name);
        it.putExtra("resume_key", "episode:" + ep.id);
        it.putExtra("resume_kind", "episode");
        startActivity(it);
    }
}
