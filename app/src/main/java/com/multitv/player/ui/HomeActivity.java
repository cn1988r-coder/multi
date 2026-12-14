package com.multitv.player.ui;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.multitv.player.R;
import com.multitv.player.data.AppUpdater;
import com.multitv.player.data.CatalogStore;
import com.multitv.player.data.DataCache;
import com.multitv.player.data.ImageLoader;
import com.multitv.player.data.Models;
import com.multitv.player.data.ResumeStore;
import com.multitv.player.data.ServerLists;
import com.multitv.player.data.SyncEngine;
import com.multitv.player.data.XtreamApi;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Início: topo com usuário e vencimento, "Filme em Destaque" em
 * carrossel, círculos das categorias de filmes e a seção
 * "Continuar assistindo".
 *
 * Os destaques saem do que a sincronização GARANTE (nome + pôster do
 * catálogo local, bem avaliados primeiro quando há nota) — nada de
 * campo que só existe no detalhe. Sem destaques possíveis, a seção
 * SOME e a tela diz o motivo (sincronizando / sem filmes) — nunca um
 * retângulo preto sem explicação.
 */
public final class HomeActivity extends BaseActivity {

    private TextView tvUser, tvExpiry, tvBannerTitle, tvStatus, tvFeaturedTitle, tvContinueTitle;
    private ImageView ivBanner;
    private LinearLayout llDots, llCats;
    private ProgressBar pbBanner;
    private View bannerBox;
    private RecyclerView rvContinue;
    private ContinueAdapter continueAdapter;
    private ResumeStore resumeStore;

    private final List<Models.VodItem> featured = new ArrayList<>();
    private int featuredIndex = 0;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable autoAdvance = new Runnable() {
        @Override public void run() {
            if (featured.size() > 1) {
                showFeatured((featuredIndex + 1) % featured.size());
            }
            handler.postDelayed(this, 7000);
        }
    };
    /** Se um refresh em 2º plano terminar, recarrega os dados do cache novo. */
    private final SyncEngine.Listener syncListener = new SyncEngine.Listener() {
        @Override
        public void onProgress(String s, int d, int t, int i) {
        }

        @Override
        public void onFinished(boolean ok, String error) {
            if (ok) loadContent();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_home);
        applyOverscan(findViewById(R.id.home_content));

        tvUser = findViewById(R.id.tv_user);
        tvExpiry = findViewById(R.id.tv_expiry);
        tvBannerTitle = findViewById(R.id.tv_banner_title);
        tvStatus = findViewById(R.id.tv_home_status);
        tvFeaturedTitle = findViewById(R.id.tv_featured_title);
        tvContinueTitle = findViewById(R.id.tv_continue_title);
        ivBanner = findViewById(R.id.iv_banner);
        llDots = findViewById(R.id.ll_dots);
        llCats = findViewById(R.id.ll_cats);
        pbBanner = findViewById(R.id.pb_banner);
        bannerBox = findViewById(R.id.banner_box);
        rvContinue = findViewById(R.id.rv_continue);

        resumeStore = new ResumeStore(resumeFile());
        rvContinue.setLayoutManager(new LinearLayoutManager(this));
        rvContinue.setItemAnimator(null);
        continueAdapter = new ContinueAdapter(this::openContinue);
        rvContinue.setAdapter(continueAdapter);

        bindHeader(DataCache.get().auth());

        bannerBox.setOnClickListener(v -> {
            if (!featured.isEmpty()) openMovie(featured.get(featuredIndex));
        });
        bannerBox.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && featured.size() > 1) {
                showFeatured((featuredIndex - 1 + featured.size()) % featured.size());
                restartAuto();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && featured.size() > 1) {
                showFeatured((featuredIndex + 1) % featured.size());
                restartAuto();
                return true;
            }
            return false;
        });

        setupSidebar(0, R.id.banner_box);
        focusFirst(R.id.banner_box);
        loadContent();
        // NADA de rede na abertura: refresh do catálogo, checagem de
        // atualização e autenticação silenciosa só rodam DEPOIS da
        // primeira tela montada (ver runDeferredStartup, chamado no
        // fim da primeira carga) — a Início abre do cache, instantânea.
    }

    private boolean deferredDone;

    /** Cabeçalho: lista ativa + usuário + vencimento. */
    private void bindHeader(Models.AuthInfo auth) {
        ServerLists.Entry e = activeEntry();
        String user = auth != null && auth.username != null && !auth.username.isEmpty()
            ? auth.username : prefs.user();
        String listName = e != null ? e.name : "";
        tvUser.setText(listName.isEmpty() ? user : listName + "  •  " + user);
        String exp = auth != null ? formatDate(auth.expDate) : "";
        tvExpiry.setText(exp.isEmpty() ? "Sem vencimento" : exp);
    }

    /**
     * Trabalho de fundo adiado pra depois da primeira tela montada:
     * refresh do catálogo se velho, checagem de atualização do app e
     * autenticação silenciosa (preenche vencimento/status). Roda uma
     * vez por abertura da Início; nada disso segura a abertura.
     */
    private void runDeferredStartup() {
        if (deferredDone) return;
        deferredDone = true;
        SyncEngine.refreshIfStale(api(), catalog());
        AppUpdater.checkOnOpen(this);
        if (DataCache.get().auth() == null) {
            api().authenticate(new XtreamApi.Callback<Models.AuthInfo>() {
                @Override public void onOk(Models.AuthInfo info) {
                    DataCache.get().setAuth(info);
                    if (!isFinishing()) bindHeader(info);
                }

                @Override public void onError(String message) {
                    // Silencioso: a tela já abriu do cache; o erro
                    // aparece quando a sync/uso de verdade precisar.
                }
            });
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        SyncEngine.addListener(syncListener);
        restartAuto();
        refreshContinue();
    }

    @Override
    protected void onPause() {
        super.onPause();
        SyncEngine.removeListener(syncListener);
        handler.removeCallbacks(autoAdvance);
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    private void restartAuto() {
        handler.removeCallbacks(autoAdvance);
        if (featured.size() > 1) handler.postDelayed(autoAdvance, 7000);
    }

    /**
     * Tudo vem do cache local (CatalogStore), fora da main thread:
     * categorias de filmes pros círculos e os destaques garantidos
     * (featuredVod). NADA de rede aqui — nem get_vod_info em cadeia.
     */
    private void loadContent() {
        worker.execute(() -> {
            CatalogStore store = catalog();
            final List<Models.Category> cats = store.categories(CatalogStore.SEC_VOD);
            final List<Models.VodItem> top = store.featuredVod(6);
            final List<Models.ResumeEntry> cont = resumeStore.list();
            final boolean hasData = store.hasData();
            final boolean syncing = SyncEngine.isRunning();
            handler.post(() -> {
                if (isFinishing()) return;
                buildCircles(cats);
                buildContinue(cont);
                // Primeira tela montada: libera o trabalho de fundo.
                runDeferredStartup();
                if (!top.isEmpty()) {
                    tvFeaturedTitle.setVisibility(View.VISIBLE);
                    bannerBox.setVisibility(View.VISIBLE);
                    tvStatus.setText("");
                    pickFeatured(top);
                } else {
                    // Sem destaque possível: a seção SOME e a tela
                    // explica o porquê — nada de buraco preto morto.
                    tvFeaturedTitle.setVisibility(View.GONE);
                    bannerBox.setVisibility(View.GONE);
                    pbBanner.setVisibility(View.GONE);
                    featured.clear();
                    if (!hasData || syncing) {
                        tvStatus.setText("Sincronizando catálogo…");
                    } else if (cats.isEmpty()) {
                        tvStatus.setText("Este servidor não tem filmes.");
                    } else {
                        tvStatus.setText("Nenhum filme em destaque neste servidor.");
                    }
                }
            });
        });
    }

    private void refreshContinue() {
        worker.execute(() -> {
            final List<Models.ResumeEntry> cont = resumeStore.list();
            handler.post(() -> {
                if (!isFinishing()) buildContinue(cont);
            });
        });
    }

    private void buildContinue(List<Models.ResumeEntry> cont) {
        if (cont == null || cont.isEmpty()) {
            tvContinueTitle.setVisibility(View.GONE);
            rvContinue.setVisibility(View.GONE);
            continueAdapter.setItems(new ArrayList<>());
            return;
        }
        tvContinueTitle.setVisibility(View.VISIBLE);
        rvContinue.setVisibility(View.VISIBLE);
        continueAdapter.setItems(cont);
    }

    /** Abrir um item do "Continuar assistindo": o player retoma da posição salva. */
    private void openContinue(Models.ResumeEntry e) {
        Intent it = new Intent(this, PlayerActivity.class);
        it.putExtra("mode", "vod");
        it.putExtra("url", e.playUrl);
        it.putExtra("name", e.title);
        it.putExtra("image", e.image);
        it.putExtra("fav_kind", e.favKind);
        it.putExtra("fav_id", e.favId);
        it.putExtra("fav_extra", e.favExtra);
        it.putExtra("resume_key", e.key);
        it.putExtra("resume_kind", e.kind);
        if ("episode".equals(e.kind) && e.key != null && e.key.startsWith("episode:")) {
            it.putExtra("episode_id", e.key.substring("episode:".length()));
        }
        startActivity(it);
    }

    private void pickFeatured(List<Models.VodItem> chosen) {
        featured.clear();
        featured.addAll(chosen);
        if (featured.isEmpty()) {
            pbBanner.setVisibility(View.GONE);
            return;
        }
        showFeatured(0);
        restartAuto();
    }

    private void showFeatured(int idx) {
        if (featured.isEmpty()) return;
        featuredIndex = idx;
        Models.VodItem f = featured.get(idx);
        // Mantém a imagem atual enquanto a próxima não chega (sem flash).
        ImageLoader.get().loadKeepCurrent(ivBanner, f.icon, 880, 230);
        tvBannerTitle.setText(f.name);
        pbBanner.setVisibility(View.GONE);
        llDots.removeAllViews();
        int density = Math.round(getResources().getDisplayMetrics().density);
        for (int i = 0; i < featured.size(); i++) {
            View dot = new View(this);
            int w = (i == idx ? 22 : 8) * density;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, 8 * density);
            lp.leftMargin = i == 0 ? 0 : 6 * density;
            dot.setLayoutParams(lp);
            dot.setBackgroundColor(getColor(i == idx ? R.color.white : R.color.text_dim));
            llDots.addView(dot);
        }
    }

    private void buildCircles(List<Models.Category> cats) {
        llCats.removeAllViews();
        int size = Math.round(104 * getResources().getDisplayMetrics().density);
        int margin = Math.round(12 * getResources().getDisplayMetrics().density);
        boolean first = true;
        for (final Models.Category c : cats) {
            TextView t = new TextView(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
            if (!first) lp.leftMargin = margin;
            first = false;
            t.setLayoutParams(lp);
            t.setBackgroundResource(R.drawable.bg_circle_cat);
            t.setGravity(Gravity.CENTER);
            t.setPadding(margin / 2, margin / 2, margin / 2, margin / 2);
            t.setText(c.name);
            t.setTextColor(getColor(R.color.white));
            t.setTextSize(13);
            t.setMaxLines(3);
            t.setFocusable(true);
            t.setNextFocusUpId(R.id.banner_box);
            t.setOnClickListener(v -> {
                Intent it = new Intent(this, MoviesActivity.class);
                it.putExtra("category_id", c.id);
                it.putExtra("category_name", c.name);
                it.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
                startActivity(it);
                finish();
                overridePendingTransition(0, 0);
            });
            llCats.addView(t);
        }
        if (llCats.getChildCount() > 0) {
            View firstCircle = llCats.getChildAt(0);
            int id = View.generateViewId();
            firstCircle.setId(id);
            bannerBox.setNextFocusDownId(id);
        }
    }

    private void openMovie(Models.VodItem item) {
        Intent it = new Intent(this, MovieDetailActivity.class);
        it.putExtra("stream_id", item.streamId);
        it.putExtra("name", item.name);
        it.putExtra("icon", item.icon);
        it.putExtra("ext", item.containerExtension);
        it.putExtra("rating", item.rating);
        startActivity(it);
    }
}
