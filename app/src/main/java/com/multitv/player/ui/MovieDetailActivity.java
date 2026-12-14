package com.multitv.player.ui;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import com.multitv.player.R;
import com.multitv.player.data.ImageLoader;
import com.multitv.player.data.Models;
import com.multitv.player.data.ResumeStore;
import com.multitv.player.data.XtreamApi;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Detalhe do filme: pôster, sinopse, Assistir/Continuar e favorito. */
public final class MovieDetailActivity extends BaseActivity {

    private int streamId;
    private String name, icon, ext, rating;
    private TextView tvTitle, tvMeta, tvPlot, tvResume;
    private ImageButton btnFav;
    private Button btnWatch;
    private ProgressBar pb, pbResume;
    private View rowResume;
    private ResumeStore resumeStore;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_movie_detail);
        applyOverscan(findViewById(R.id.detail_content));

        streamId = getIntent().getIntExtra("stream_id", 0);
        name = getIntent().getStringExtra("name");
        icon = getIntent().getStringExtra("icon");
        ext = getIntent().getStringExtra("ext");
        rating = getIntent().getStringExtra("rating");

        tvTitle = findViewById(R.id.tv_title);
        tvMeta = findViewById(R.id.tv_meta);
        tvPlot = findViewById(R.id.tv_plot);
        btnFav = findViewById(R.id.btn_fav);
        btnWatch = findViewById(R.id.btn_watch);
        pb = findViewById(R.id.pb_detail);
        rowResume = findViewById(R.id.row_resume);
        pbResume = findViewById(R.id.pb_resume);
        tvResume = findViewById(R.id.tv_resume);
        resumeStore = new ResumeStore(resumeFile());
        ImageView ivPoster = findViewById(R.id.iv_poster);

        tvTitle.setText(name);
        ImageLoader.get().loadSized(ivPoster, icon, 196, 290);
        tvMeta.setText(metaLine(rating, "", ""));
        tvPlot.setText("Carregando informações…");

        btnFav.setSelected(prefs.isFavorite("movie", streamId));
        btnFav.setOnClickListener(v -> {
            boolean now = prefs.toggleFavorite(
                new Models.SavedItem("movie", streamId, name, icon, ext));
            btnFav.setSelected(now);
            Toast.makeText(this, now ? "Adicionado aos favoritos" : "Removido dos favoritos",
                Toast.LENGTH_SHORT).show();
        });

        btnWatch.setOnClickListener(v -> {
            // O histórico é registrado pelo próprio player ao tocar.
            Intent it = new Intent(this, PlayerActivity.class);
            it.putExtra("mode", "vod");
            it.putExtra("url", api().movieUrl(streamId, ext));
            it.putExtra("name", name);
            it.putExtra("image", icon);
            it.putExtra("fav_kind", "movie");
            it.putExtra("fav_id", streamId);
            it.putExtra("fav_extra", ext);
            it.putExtra("resume_key", "movie:" + streamId);
            it.putExtra("resume_kind", "movie");
            startActivity(it);
        });
        refreshResume();

        setupSidebar(2, R.id.btn_watch);
        focusFirst(R.id.btn_watch);

        api().vodInfo(streamId, new XtreamApi.Callback<Models.VodInfo>() {
            @Override public void onOk(Models.VodInfo info) {
                pb.setVisibility(View.GONE);
                tvPlot.setText(info.plot != null && !info.plot.isEmpty()
                    ? info.plot : "Sem sinopse disponível.");
                String r = info.rating != null && !info.rating.isEmpty() ? info.rating : rating;
                tvMeta.setText(metaLine(r, info.year, info.duration));
            }
            @Override public void onError(String message) {
                pb.setVisibility(View.GONE);
                tvPlot.setText("Sem sinopse disponível.");
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshResume();
    }

    /** Mostra o progresso salvo e troca o botão pra "Continuar", se houver. */
    private void refreshResume() {
        if (resumeStore == null || btnWatch == null) return;
        Models.ResumeEntry e = resumeStore.get("movie:" + streamId);
        if (e != null && e.positionMs > 0) {
            btnWatch.setText("▶  Continuar");
            rowResume.setVisibility(View.VISIBLE);
            pbResume.setProgress((int) Math.round(e.fraction() * 1000));
            tvResume.setText("Parou em " + formatTime(e.positionMs)
                + " de " + formatTime(e.durationMs));
        } else {
            btnWatch.setText("▶  Assistir");
            rowResume.setVisibility(View.GONE);
        }
    }

    private static String formatTime(long ms) {
        if (ms <= 0) return "0:00";
        long totalSec = ms / 1000;
        long h = totalSec / 3600;
        long m = (totalSec % 3600) / 60;
        long s = totalSec % 60;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    private String metaLine(String rating, String year, String duration) {
        List<String> parts = new ArrayList<>();
        if (year != null && !year.isEmpty()) parts.add(year);
        if (duration != null && !duration.isEmpty()) parts.add(duration);
        if (rating != null && !rating.isEmpty() && !"0".equals(rating)) {
            parts.add("Nota " + rating);
        }
        return android.text.TextUtils.join("  •  ", parts);
    }
}
