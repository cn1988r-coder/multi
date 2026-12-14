package com.multitv.player.ui;

import android.content.Intent;
import android.net.TrafficStats;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.DisplayMetrics;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.ui.PlayerView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.multitv.player.R;
import com.multitv.player.data.CatalogStore;
import com.multitv.player.data.DataCache;
import com.multitv.player.data.HistoryStore;
import com.multitv.player.data.ImageLoader;
import com.multitv.player.data.Models;
import com.multitv.player.data.QualityGrouper;
import com.multitv.player.data.ResumeStore;
import com.multitv.player.data.XtreamApi;
import com.multitv.player.player.ExoEngine;
import com.multitv.player.player.PlayerEngine;
import com.multitv.player.player.ReconnectPolicy;
import com.multitv.player.player.SystemEngine;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Player em tela cheia com DOIS motores reais:
 *  - ExoPlayer (media3)
 *  - Player do Sistema (android.media.MediaPlayer)
 * A engrenagem abre o menu do motor; a escolha persiste e a troca
 * recarrega o stream atual sem sair do player.
 *
 * Ao vivo: barra com logo, nome, AO VIVO, EPG atual/seguinte,
 * seletor SD/HD/FHD (só quando há variantes), favorito, velocidade
 * no canto superior direito e ↑/↓ trocando de canal na categoria.
 */
public final class PlayerActivity extends BaseActivity {

    private PlayerView playerView;
    private SurfaceView surfaceView;
    private View overlay, gearPanel, epgRow, vodRow;
    private LinearLayout llQuality, bottomBar;
    private ImageView ivLogo;
    private TextView tvName, tvSpeed, tvEpgNow, tvEpgNext, tvPos, tvDur, tvError;
    private TextView tvClock, tvDate;
    private View clockBox;
    /** Relógio da barra de informações: atualiza a cada virada de minuto. */
    private final Runnable clockRunnable = new Runnable() {
        @Override public void run() {
            updateClock();
            if (overlayVisible) {
                long now = System.currentTimeMillis();
                handler.postDelayed(this, 60_000 - (now % 60_000) + 500);
            }
        }
    };
    private ImageButton btnFav, btnGear;
    private SeekBar sbSeek;
    private ProgressBar pbBuffer;
    private View optExo, optSystem, checkExo, checkSystem;

    private PlayerEngine engine;
    private boolean engineIsExo;

    private boolean isLive;
    private List<Models.ChannelGroup> groups;
    private int groupIndex;
    private int variantIndex;

    private String vodUrl, vodName, vodImage, favKind, favExtra;
    private int favId;
    private boolean ended;
    private long pendingSeek;

    // "Continuar de onde parou" (só VOD): chave/tipo do item e a loja
    // de posições. A posição é gravada ao pausar, ao sair e a cada 10s
    // de reprodução — nos DOIS motores (a leitura é via PlayerEngine).
    private ResumeStore resumeStore;
    private String resumeKey;
    private String resumeKind;
    private long lastSaveMs;
    private String episodeId;
    private String seriesName;

    // Histórico de verdade: o player registra cada reprodução (canal,
    // filme, episódio) com data/hora na HistoryStore.
    private HistoryStore historyStore;

    // Reconexão automática: em queda de stream, até ReconnectPolicy
    // tentativas com espera curta, nos dois motores (via Listener).
    private int reconnectAttempts;
    private boolean reconnectPending;
    private String lastErrorMessage;
    private final Runnable reconnectRunnable = () -> {
        reconnectPending = false;
        if (isFinishing() || engine == null) return;
        reconnectAttempts++;
        if (!isLive) {
            // Filme/série: retoma da posição em que caiu.
            long pos = engine.getPositionMs();
            if (pos > 0) pendingSeek = pos;
        }
        // Ao vivo: recarregar o stream já volta no "ao vivo".
        loadCurrent(false);
    };

    // GRADE de navegação (OK durante a reprodução): seções (TV/Filmes/
    // Séries) + categorias + itens, tudo do cache local, por cima do
    // vídeo, que continua tocando atrás. OK num canal zapeia na hora;
    // OK num filme/série abre o detalhe dele.
    private View panelChannels;
    private RecyclerView rvPanelSections, rvPanelCats, rvPanelChannels, rvPanelItems;
    private CategoryAdapter panelSectionAdapter;
    private CategoryAdapter panelCatAdapter;
    private ChannelAdapter panelChannelAdapter;
    private CatalogListAdapter panelRowAdapter;
    private ProgressBar pbPanel;
    private TextView tvPanelStatus;
    private final ExecutorService panelWorker = Executors.newSingleThreadExecutor();
    private List<Models.ChannelGroup> panelGroups = new ArrayList<>();
    private String panelSection = CatalogStore.SEC_LIVE;
    private String panelCatId;
    private int panelLoadSeq;
    private Runnable panelPendingLoad;
    private boolean panelOpen;
    private boolean panelFocusPending;
    private int panelFocusAttempts;
    private int panelFocusTarget;
    private int panelTotalCount;
    private boolean panelLoadingPage;
    private String pendingPanelCatId;
    private int pendingPanelTargetId = -1;
    private final Map<Integer, Models.VodItem> panelVodById = new ConcurrentHashMap<>();
    private final Map<Integer, Models.SeriesItem> panelSeriesById = new ConcurrentHashMap<>();
    private static final int PANEL_PAGE = 200;
    private static final int PANEL_ROW_PAGE = 60;
    private static final String PANEL_CAT_FAV = "__fav";
    private static final String PANEL_CAT_ALL = "";
    private static final String SEC_ID_LIVE = "__sec_live";
    private static final String SEC_ID_VOD = "__sec_vod";
    private static final String SEC_ID_SERIES = "__sec_series";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean overlayVisible;
    private boolean seeking;

    private final Runnable hideRunnable = () -> {
        if (!isGearOpen() && !seeking) hideOverlay();
    };
    private final Runnable progressRunnable = new Runnable() {
        @Override public void run() {
            updateProgress();
            handler.postDelayed(this, 500);
        }
    };
    private final Runnable speedRunnable = new Runnable() {
        @Override public void run() {
            updateSpeed();
            handler.postDelayed(this, 2000);
        }
    };
    private long lastRxBytes = -1;
    private long lastRxTime = 0;

    @SuppressWarnings("unchecked")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_player);

        playerView = findViewById(R.id.player_view);
        surfaceView = findViewById(R.id.surface_view);
        overlay = findViewById(R.id.overlay);
        gearPanel = findViewById(R.id.gear_panel);
        epgRow = findViewById(R.id.epg_row);
        vodRow = findViewById(R.id.vod_row);
        llQuality = findViewById(R.id.ll_quality);
        bottomBar = findViewById(R.id.bottom_bar);
        ivLogo = findViewById(R.id.iv_logo);
        tvName = findViewById(R.id.tv_name);
        tvSpeed = findViewById(R.id.tv_speed);
        tvEpgNow = findViewById(R.id.tv_epg_now);
        tvEpgNext = findViewById(R.id.tv_epg_next);
        tvPos = findViewById(R.id.tv_pos);
        tvDur = findViewById(R.id.tv_dur);
        tvError = findViewById(R.id.tv_error);
        tvClock = findViewById(R.id.tv_clock);
        tvDate = findViewById(R.id.tv_date);
        clockBox = findViewById(R.id.clock_box);
        btnFav = findViewById(R.id.btn_fav);
        btnGear = findViewById(R.id.btn_gear);
        sbSeek = findViewById(R.id.sb_seek);
        pbBuffer = findViewById(R.id.pb_buffer);
        optExo = findViewById(R.id.opt_exo);
        optSystem = findViewById(R.id.opt_system);
        checkExo = findViewById(R.id.check_exo);
        checkSystem = findViewById(R.id.check_system);

        panelChannels = findViewById(R.id.panel_channels);
        rvPanelSections = findViewById(R.id.rv_panel_sections);
        rvPanelCats = findViewById(R.id.rv_panel_cats);
        rvPanelChannels = findViewById(R.id.rv_panel_channels);
        rvPanelItems = findViewById(R.id.rv_panel_items);
        pbPanel = findViewById(R.id.pb_panel);
        tvPanelStatus = findViewById(R.id.tv_panel_status);

        applyPlayerOverscan();
        applyPanelOverscan();

        historyStore = new HistoryStore(historyFile());
        setupChannelPanel();

        isLive = "live".equals(getIntent().getStringExtra("mode"));
        if (isLive) {
            epgRow.setVisibility(View.VISIBLE);
            vodRow.setVisibility(View.GONE);
            if (GroupHandoff.has()) {
                // Caminho normal (1.3): grupos por passagem em
                // memória — nada serializado atravessa o Binder.
                groups = GroupHandoff.groups;
                groupIndex = GroupHandoff.index;
                GroupHandoff.clear();
            } else if (getIntent().hasExtra("groups")) {
                // Intent antigo (1.2): ainda aceito.
                groups = (List<Models.ChannelGroup>) getIntent().getSerializableExtra("groups");
                groupIndex = getIntent().getIntExtra("index", 0);
            }
            if (groups != null && !groups.isEmpty()) {
                if (groupIndex < 0 || groupIndex >= groups.size()) groupIndex = 0;
                variantIndex = groups.get(groupIndex).defaultIndex;
            } else if (getIntent().hasExtra("cat_id")) {
                // Processo recriado pelo sistema: reconstrói os
                // grupos do catálogo em fundo (rebuildLiveGroups,
                // chamado no fim do onCreate) e toca quando prontos.
                groups = null;
            } else {
                finish();
                return;
            }
        } else {
            vodUrl = getIntent().getStringExtra("url");
            vodName = getIntent().getStringExtra("name");
            vodImage = getIntent().getStringExtra("image");
            favKind = getIntent().getStringExtra("fav_kind");
            favId = getIntent().getIntExtra("fav_id", 0);
            favExtra = getIntent().getStringExtra("fav_extra");
            epgRow.setVisibility(View.GONE);
            vodRow.setVisibility(View.VISIBLE);

            episodeId = getIntent().getStringExtra("episode_id");
            seriesName = getIntent().getStringExtra("series_name");

            // Continuar de onde parou: identifica o item e, se houver
            // posição salva, agenda o seek para quando o motor ficar
            // pronto (onReady aplica o pendingSeek — nos dois motores).
            resumeKey = getIntent().getStringExtra("resume_key");
            resumeKind = getIntent().getStringExtra("resume_kind");
            if (resumeKey == null && "movie".equals(favKind)) {
                resumeKey = "movie:" + favId;
                resumeKind = "movie";
            }
            if (resumeKey == null && "series".equals(favKind)) {
                if (episodeId != null && !episodeId.isEmpty()) {
                    resumeKey = "episode:" + episodeId;
                    resumeKind = "episode";
                }
            }
            if (resumeKey != null) {
                resumeStore = new ResumeStore(resumeFile());
                Models.ResumeEntry saved = resumeStore.get(resumeKey);
                if (saved != null && saved.positionMs > 0) {
                    pendingSeek = saved.positionMs;
                }
            }
        }

        btnFav.setOnClickListener(v -> toggleFavorite());
        btnGear.setOnClickListener(v -> openGear());
        optExo.setOnClickListener(v -> chooseEngine(true));
        optSystem.setOnClickListener(v -> chooseEngine(false));

        sbSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && engine != null) {
                    long dur = engine.getDurationMs();
                    if (dur > 0) tvPos.setText(formatTime(progress * dur / 1000));
                }
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { seeking = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                seeking = false;
                if (engine != null) {
                    long dur = engine.getDurationMs();
                    if (dur > 0) engine.seekTo(bar.getProgress() * dur / 1000);
                    ended = false;
                }
                scheduleHide();
            }
        });

        createEngine(prefs.isExo());
        if (!isLive || groups != null) {
            loadCurrent(true);
            showOverlay();
        } else {
            // Grupos sendo reconstruídos em fundo (processo recriado):
            // o overlay aparece quando eles chegarem.
            rebuildLiveGroups();
        }
        handler.post(progressRunnable);
        handler.post(speedRunnable);
    }

    /**
     * Recriação do processo com o player aberto (o sistema matou o
     * app em fundo): os grupos não vieram na passagem — reconstrói da
     * categoria no catálogo, em fundo, e toca quando ficarem prontos.
     */
    private void rebuildLiveGroups() {
        final String catId = getIntent().getStringExtra("cat_id");
        final int target = getIntent().getIntExtra("target_stream", 0);
        final CatalogStore store = catalog();
        panelWorker.execute(() -> {
            List<Models.ChannelGroup> built = null;
            try {
                int n = store.count(CatalogStore.SEC_LIVE, catId);
                if (n > 0) {
                    List<Models.LiveChannel> all = store.livePage(catId, 0, n);
                    built = com.multitv.player.data.QualityGrouper.group(all);
                }
            } catch (Throwable ignored) {
                built = null;
            }
            final List<Models.ChannelGroup> result = built;
            handler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (result == null || result.isEmpty()) { finish(); return; }
                groups = result;
                int idx = getIntent().getIntExtra("index", 0);
                for (int i = 0; i < result.size(); i++) {
                    if (result.get(i).defaultChannel().streamId == target) { idx = i; break; }
                }
                if (idx < 0 || idx >= result.size()) idx = 0;
                groupIndex = idx;
                variantIndex = result.get(idx).defaultIndex;
                loadCurrent(true);
                showOverlay();
            });
        });
    }

    // ---------------- motores ----------------

    private void createEngine(boolean exo) {
        engineIsExo = exo;
        if (exo) {
            surfaceView.setVisibility(View.GONE);
            playerView.setVisibility(View.VISIBLE);
            engine = new ExoEngine(this, playerView);
        } else {
            playerView.setVisibility(View.GONE);
            surfaceView.setVisibility(View.VISIBLE);
            engine = new SystemEngine(surfaceView);
        }
        engine.setListener(engineListener);
    }

    private void releaseEngine() {
        if (engine == null) return;
        if (engineIsExo) playerView.setPlayer(null);
        engine.release();
        engine = null;
    }

    private void chooseEngine(boolean exo) {
        closeGear();
        if (exo == engineIsExo) {
            btnGear.requestFocus();
            return;
        }
        savePosition();
        prefs.setEngine(exo ? "exo" : "system");
        long resume = (!isLive && engine != null) ? engine.getPositionMs() : 0;
        releaseEngine();
        createEngine(exo);
        pendingSeek = resume;
        resetReconnect();
        loadCurrent(false);
        Toast.makeText(this, exo ? "Motor: ExoPlayer" : "Motor: Player do Sistema",
            Toast.LENGTH_SHORT).show();
        btnGear.requestFocus();
        showOverlay();
    }

    private final PlayerEngine.Listener engineListener = new PlayerEngine.Listener() {
        @Override public void onBuffering(boolean buffering) {
            pbBuffer.setVisibility(buffering ? View.VISIBLE : View.GONE);
        }
        @Override public void onReady() {
            // Tocou: zera a reconexão e cancela qualquer tentativa pendente.
            reconnectAttempts = 0;
            reconnectPending = false;
            handler.removeCallbacks(reconnectRunnable);
            tvError.setVisibility(View.GONE);
            if (pendingSeek > 0 && engine != null) {
                engine.seekTo(pendingSeek);
                pendingSeek = 0;
            }
        }
        @Override public void onEnded() {
            if (isLive) {
                // Ao vivo não "termina": fim do stream é queda — reconecta.
                lastErrorMessage = "O sinal caiu.";
                if (!scheduleReconnect()) showError(lastErrorMessage);
                return;
            }
            ended = true;
            // Terminou de assistir: sai da lista "Continuar assistindo".
            if (resumeStore != null && resumeKey != null) resumeStore.remove(resumeKey);
            showOverlay();
        }
        @Override public void onError(String message) {
            lastErrorMessage = message;
            if (!scheduleReconnect()) showError(message);
        }
    };

    /**
     * Agenda uma reconexão automática (até o teto da ReconnectPolicy).
     * Retorna true se agendou — nesse caso a tela mostra só o aviso
     * discreto "Reconectando…", sem tela morta.
     */
    private boolean scheduleReconnect() {
        if (reconnectPending || isFinishing() || engine == null) return reconnectPending;
        if (!ReconnectPolicy.canRetry(reconnectAttempts)) return false;
        reconnectPending = true;
        pbBuffer.setVisibility(View.VISIBLE);
        tvError.setTextColor(getColor(R.color.white));
        tvError.setText("Reconectando…");
        tvError.setVisibility(View.VISIBLE);
        handler.postDelayed(reconnectRunnable,
            ReconnectPolicy.delayMs(reconnectAttempts + 1));
        return true;
    }

    private void showError(String message) {
        pbBuffer.setVisibility(View.GONE);
        tvError.setTextColor(0xFFEF9A9A);
        tvError.setText(message);
        tvError.setVisibility(View.VISIBLE);
        handler.postDelayed(() -> tvError.setVisibility(View.GONE), 6000);
    }

    /** Ação manual (troca de canal/motor): a reconexão recomeça do zero. */
    private void resetReconnect() {
        reconnectAttempts = 0;
        reconnectPending = false;
        handler.removeCallbacks(reconnectRunnable);
        tvError.setVisibility(View.GONE);
    }

    // ---------------- conteúdo atual ----------------

    private String currentUrl() {
        if (isLive) {
            Models.LiveChannel ch = groups.get(groupIndex).variants.get(variantIndex);
            return api().liveUrl(ch.streamId);
        }
        return vodUrl;
    }

    private void loadCurrent(boolean recordHistory) {
        ended = false;
        if (isLive && groups == null) {
            // Reconstrução pós-recriação do processo ainda rodando
            // em fundo: nada a tocar até os grupos chegarem.
            return;
        }
        if (isLive) {
            Models.ChannelGroup g = groups.get(groupIndex);
            Models.LiveChannel ch = g.variants.get(variantIndex);
            tvName.setText(g.baseName);
            ImageLoader.get().loadSized(ivLogo, ch.icon, 86, 54);
            buildQualityChips(g);
            updateFavButton();
            if (recordHistory) {
                Models.LiveChannel def = g.defaultChannel();
                historyStore.record(new Models.HistoryEntry(
                    "live:" + def.streamId, "live", def.streamId, g.baseName, "",
                    def.icon, "live", def.streamId, "", System.currentTimeMillis()));
            }
            loadEpg(ch.streamId);
        } else {
            tvName.setText(vodName);
            ImageLoader.get().loadSized(ivLogo, vodImage, 86, 54);
            llQuality.setVisibility(View.GONE);
            updateFavButton();
            if (recordHistory) recordVodHistory();
        }
        if (engine != null) engine.load(currentUrl());
    }

    /** Registra filme/episódio no histórico com data/hora de agora. */
    private void recordVodHistory() {
        long now = System.currentTimeMillis();
        if ("movie".equals(resumeKind)) {
            historyStore.record(new Models.HistoryEntry(
                "movie:" + favId, "movie", favId, vodName, "", vodImage,
                "movie", favId, favExtra, now));
        } else if ("episode".equals(resumeKind) && resumeKey != null) {
            historyStore.record(new Models.HistoryEntry(
                resumeKey, "episode", favId, vodName,
                seriesName == null ? "" : seriesName, vodImage,
                "series", favId, favExtra, now));
        }
    }

    private void buildQualityChips(final Models.ChannelGroup g) {
        llQuality.removeAllViews();
        if (!g.isMultiRate()) {
            llQuality.setVisibility(View.GONE);
            return;
        }
        llQuality.setVisibility(View.VISIBLE);
        int density = Math.round(getResources().getDisplayMetrics().density);
        for (int i = 0; i < g.variants.size(); i++) {
            final int idx = i;
            String q = QualityGrouper.parse(g.variants.get(i).name).quality;
            TextView chip = new TextView(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, 40 * density);
            if (i > 0) lp.leftMargin = 6 * density;
            chip.setLayoutParams(lp);
            chip.setText(q != null ? q : ("V" + (i + 1)));
            chip.setTextSize(15);
            chip.setTextColor(getColor(R.color.white));
            chip.setGravity(android.view.Gravity.CENTER);
            chip.setPadding(14 * density, 0, 14 * density, 0);
            chip.setBackgroundResource(R.drawable.bg_chip_quality);
            chip.setFocusable(true);
            chip.setSelected(i == variantIndex);
            chip.setOnClickListener(v -> {
                if (idx != variantIndex) {
                    variantIndex = idx;
                    loadCurrent(false);
                    showOverlay();
                    // Devolve o foco ao chip da variante escolhida
                    if (idx < llQuality.getChildCount()) {
                        llQuality.getChildAt(idx).requestFocus();
                    }
                }
            });
            llQuality.addView(chip);
        }
    }

    private void loadEpg(int streamId) {
        tvEpgNow.setText("Sem guia");
        tvEpgNext.setText("Sem guia");
        api().shortEpg(streamId, new XtreamApi.Callback<List<Models.EpgItem>>() {
            @Override public void onOk(List<Models.EpgItem> list) {
                if (list.isEmpty()) return;
                Models.EpgItem now = list.get(0);
                tvEpgNow.setText(epgText(now));
                if (list.size() > 1) tvEpgNext.setText(epgText(list.get(1)));
            }
            @Override public void onError(String message) { /* mantém "Sem guia" */ }
        });
    }

    private String epgText(Models.EpgItem e) {
        String t = e.title == null || e.title.isEmpty() ? "Sem guia" : e.title;
        if (e.start != null && !e.start.isEmpty()) {
            return e.start + "–" + e.end + "  " + t;
        }
        return t;
    }

    // ---------------- favorito ----------------

    private Models.SavedItem currentSavedItem() {
        if (isLive) {
            Models.ChannelGroup g = groups.get(groupIndex);
            Models.LiveChannel def = g.defaultChannel();
            return new Models.SavedItem("live", def.streamId, g.baseName, def.icon, "");
        }
        return new Models.SavedItem(favKind, favId, vodName, vodImage, favExtra);
    }

    private void updateFavButton() {
        Models.SavedItem it = currentSavedItem();
        btnFav.setSelected(prefs.isFavorite(it.kind, it.id));
    }

    private void toggleFavorite() {
        boolean now = prefs.toggleFavorite(currentSavedItem());
        btnFav.setSelected(now);
        Toast.makeText(this, now ? "Adicionado aos favoritos" : "Removido dos favoritos",
            Toast.LENGTH_SHORT).show();
        scheduleHide();
    }

    // ---------------- engrenagem (motor) ----------------

    private boolean isGearOpen() { return gearPanel.getVisibility() == View.VISIBLE; }

    private void openGear() {
        checkExo.setVisibility(engineIsExo ? View.VISIBLE : View.INVISIBLE);
        checkSystem.setVisibility(engineIsExo ? View.INVISIBLE : View.VISIBLE);
        gearPanel.setVisibility(View.VISIBLE);
        (engineIsExo ? optExo : optSystem).requestFocus();
        handler.removeCallbacks(hideRunnable);
    }

    private void closeGear() {
        gearPanel.setVisibility(View.GONE);
        scheduleHide();
    }

    // ---------------- overlay ----------------

    private void showOverlay() {
        overlay.setVisibility(View.VISIBLE);
        overlayVisible = true;
        updateClock();
        handler.removeCallbacks(clockRunnable);
        handler.post(clockRunnable);
        scheduleHide();
    }

    private void hideOverlay() {
        overlay.setVisibility(View.GONE);
        overlayVisible = false;
        handler.removeCallbacks(clockRunnable);
    }

    /** Hora (24h) e data (DD/MM/AAAA) da barra de informações. */
    private void updateClock() {
        java.util.Date now = new java.util.Date();
        java.util.Locale ptBr = new java.util.Locale("pt", "BR");
        tvClock.setText(new java.text.SimpleDateFormat("HH:mm", ptBr).format(now));
        tvDate.setText(new java.text.SimpleDateFormat("dd/MM/yyyy", ptBr).format(now));
    }

    private void scheduleHide() {
        handler.removeCallbacks(hideRunnable);
        handler.postDelayed(hideRunnable, 4500);
    }

    // ---------------- progresso / velocidade ----------------

    private void updateProgress() {
        if (isLive || engine == null || seeking) return;
        long dur = engine.getDurationMs();
        long pos = engine.getPositionMs();
        if (dur > 0) {
            sbSeek.setProgress((int) (pos * 1000 / dur));
            tvPos.setText(formatTime(pos));
            tvDur.setText(formatTime(dur));
        }
        // Grava a posição a cada ~10s de reprodução (vale pros dois motores).
        long now = System.currentTimeMillis();
        if (now - lastSaveMs >= 10_000) {
            lastSaveMs = now;
            savePosition();
        }
    }

    /**
     * Grava a posição atual do VOD na loja de posições. A própria loja
     * aplica a regra dos 95%: passou disso, o item sai da lista.
     */
    private void savePosition() {
        if (isLive || engine == null || resumeStore == null || resumeKey == null) return;
        long pos = engine.getPositionMs();
        long dur = engine.getDurationMs();
        if (pos <= 0) return;
        resumeStore.put(new Models.ResumeEntry(
            resumeKey, resumeKind, favId, vodName, vodImage, vodUrl,
            favKind, favId, favExtra, pos, dur, System.currentTimeMillis()));
    }

    private void updateSpeed() {
        if (engine == null) { tvSpeed.setText(""); return; }
        long bps = engine.getBitrateBps();
        if (bps < 0) {
            // Player do sistema: estima pelo tráfego recebido pelo app
            int uid = Process.myUid();
            long rx = TrafficStats.getUidRxBytes(uid);
            long now = System.currentTimeMillis();
            if (lastRxBytes >= 0 && rx >= 0 && now > lastRxTime) {
                double seconds = (now - lastRxTime) / 1000.0;
                bps = (long) ((rx - lastRxBytes) * 8.0 / seconds);
            } else {
                bps = -1;
            }
            lastRxBytes = rx;
            lastRxTime = now;
        }
        if (bps > 0) {
            tvSpeed.setText(String.format(Locale.US, "%.1f M/S", bps / 1_000_000.0));
        } else {
            tvSpeed.setText("");
        }
    }

    private static String formatTime(long ms) {
        long totalSec = ms / 1000;
        long h = totalSec / 3600;
        long m = (totalSec % 3600) / 60;
        long s = totalSec % 60;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    // ---------------- canais ↑/↓ e teclas ----------------

    private void changeChannel(int delta) {
        if (!isLive || groups == null || groups.size() < 2) return;
        groupIndex = (groupIndex + delta + groups.size()) % groups.size();
        variantIndex = groups.get(groupIndex).defaultIndex;
        pendingSeek = 0;
        resetReconnect();
        loadCurrent(true);
        showOverlay();
    }

    /**
     * Mapa de teclas do player (palavra final do Carlos na 1.2):
     *  - ↓ (e ↑), um toque: mostra as INFORMAÇÕES do canal (a barra) —
     *    as setas NÃO zapeiam mais;
     *  - OK: abre a GRADE de navegação por cima do vídeo — exceto se um
     *    controle da barra estiver focado (aí o OK é do controle);
     *  - CH+/CH−: zapeiam direto (quando o controle envia esses códigos);
     *  - BACK: fecha a grade/engrenagem/barra nessa ordem, senão sai.
     * Com a GRADE aberta, só o BACK é interceptado (fecha só a grade);
     * todo o resto é navegação interna — nenhum foco vaza pro vídeo.
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int code = event.getKeyCode();
            if (panelOpen) {
                if (code == KeyEvent.KEYCODE_BACK) {
                    closeGridPanel();
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
            if (code == KeyEvent.KEYCODE_BACK) {
                if (isGearOpen()) {
                    closeGear();
                    btnGear.requestFocus();
                    return true;
                }
                if (overlayVisible) {
                    hideOverlay();
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
            if (isGearOpen()) {
                return super.dispatchKeyEvent(event);
            }
            if (isLive && code == KeyEvent.KEYCODE_CHANNEL_DOWN) {
                changeChannel(1);
                return true;
            }
            if (isLive && code == KeyEvent.KEYCODE_CHANNEL_UP) {
                changeChannel(-1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                    || code == KeyEvent.KEYCODE_MEDIA_PLAY
                    || code == KeyEvent.KEYCODE_MEDIA_PAUSE) {
                togglePlayPause();
                showOverlay();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER
                    || code == KeyEvent.KEYCODE_ENTER) {
                if (overlayVisible && focusOnOverlayControl()) {
                    return super.dispatchKeyEvent(event);
                }
                openGridPanel();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN
                    || code == KeyEvent.KEYCODE_DPAD_UP) {
                if (!overlayVisible) {
                    showOverlay();
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
            if (!overlayVisible) {
                showOverlay();
            } else {
                scheduleHide();
            }
        }
        return super.dispatchKeyEvent(event);
    }

    /** true se o foco está num controle da barra de informações. */
    private boolean focusOnOverlayControl() {
        View f = getCurrentFocus();
        if (f == null) return false;
        return f == btnFav || f == btnGear || f == sbSeek
            || f == optExo || f == optSystem || f.getParent() == llQuality;
    }

    private void togglePlayPause() {
        if (engine == null) return;
        if (ended) {
            engine.seekTo(0);
            engine.play();
            ended = false;
        } else if (engine.isPlaying()) {
            engine.pause();
        } else {
            engine.play();
        }
    }

    // ---------------- GRADE de navegação (OK) ----------------

    private void applyPanelOverscan() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int side = Math.round(dm.widthPixels * 0.05f);
        int vert = Math.round(dm.heightPixels * 0.045f);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) panelChannels.getLayoutParams();
        lp.leftMargin = side;
        lp.rightMargin = side;
        lp.topMargin = vert;
        lp.bottomMargin = vert;
        panelChannels.setLayoutParams(lp);
    }

    private void setupChannelPanel() {
        rvPanelSections.setLayoutManager(new LinearLayoutManager(this));
        rvPanelCats.setLayoutManager(new LinearLayoutManager(this));
        rvPanelChannels.setLayoutManager(new LinearLayoutManager(this));
        rvPanelItems.setLayoutManager(new LinearLayoutManager(this));
        rvPanelSections.setItemAnimator(null);
        rvPanelCats.setItemAnimator(null);
        rvPanelChannels.setItemAnimator(null);
        rvPanelItems.setItemAnimator(null);

        panelSectionAdapter = new CategoryAdapter(new CategoryAdapter.Listener() {
            @Override public void onCategoryFocused(int pos, Models.Category c) {
                schedulePanelLoad(() -> switchPanelSection(c.id, false));
            }
            @Override public void onCategoryClicked(int pos, Models.Category c) {
                switchPanelSection(c.id, true);
            }
        });
        List<Models.Category> secs = new ArrayList<>();
        secs.add(new Models.Category(SEC_ID_LIVE, "Canais de TV"));
        secs.add(new Models.Category(SEC_ID_VOD, "Filmes"));
        secs.add(new Models.Category(SEC_ID_SERIES, "Séries"));
        panelSectionAdapter.setItems(secs);
        rvPanelSections.setAdapter(panelSectionAdapter);

        panelCatAdapter = new CategoryAdapter(new CategoryAdapter.Listener() {
            @Override public void onCategoryFocused(int pos, Models.Category c) {
                schedulePanelLoad(() -> loadPanelCategory(c, false, -1));
            }
            @Override public void onCategoryClicked(int pos, Models.Category c) {
                loadPanelCategory(c, true, -1);
            }
        });
        rvPanelCats.setAdapter(panelCatAdapter);

        panelChannelAdapter = new ChannelAdapter((pos, group) -> onPanelChannelChosen(group),
            R.layout.item_channel_panel);
        rvPanelChannels.setAdapter(panelChannelAdapter);
        rvPanelChannels.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(RecyclerView rv, int dx, int dy) {
                LinearLayoutManager lm = (LinearLayoutManager) rv.getLayoutManager();
                if (lm != null && lm.findLastVisibleItemPosition()
                        >= panelChannelAdapter.getItemCount() - 20) {
                    appendPanelChannelPage();
                }
            }
        });

        panelRowAdapter = new CatalogListAdapter((pos, entry) -> onPanelEntryChosen(entry));
        rvPanelItems.setAdapter(panelRowAdapter);
        rvPanelItems.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(RecyclerView rv, int dx, int dy) {
                LinearLayoutManager lm = (LinearLayoutManager) rv.getLayoutManager();
                if (lm != null && lm.findLastVisibleItemPosition()
                        >= panelRowAdapter.getItemCount() - 15) {
                    appendPanelRowPage();
                }
            }
        });
    }

    private void schedulePanelLoad(Runnable r) {
        if (panelPendingLoad != null) handler.removeCallbacks(panelPendingLoad);
        panelPendingLoad = r;
        handler.postDelayed(r, 280);
    }

    private static String sectionOf(String secId) {
        if (SEC_ID_VOD.equals(secId)) return CatalogStore.SEC_VOD;
        if (SEC_ID_SERIES.equals(secId)) return CatalogStore.SEC_SERIES;
        return CatalogStore.SEC_LIVE;
    }

    /** Abre a GRADE já na seção/categoria/item do que está tocando. */
    private void openGridPanel() {
        if (panelOpen || isFinishing()) return;
        panelOpen = true;
        hideOverlay();
        panelChannels.setVisibility(View.VISIBLE);
        pbPanel.setVisibility(View.VISIBLE);
        tvPanelStatus.setVisibility(View.GONE);
        final String secId = isLive ? SEC_ID_LIVE
            : ("movie".equals(resumeKind) ? SEC_ID_VOD : SEC_ID_SERIES);
        final int curId = isLive
            ? groups.get(groupIndex).defaultChannel().streamId : favId;
        panelWorker.execute(() -> {
            String catId = null;
            if (isLive) {
                Models.LiveChannel r = catalog().liveById(curId);
                if (r != null) catId = r.categoryId;
            } else if ("movie".equals(resumeKind)) {
                Models.VodItem r = catalog().vodById(curId);
                if (r != null) catId = r.categoryId;
            } else {
                Models.SeriesItem r = catalog().seriesById(curId);
                if (r != null) catId = r.categoryId;
            }
            final String fCat = catId;
            handler.post(() -> {
                if (!panelOpen || isFinishing()) return;
                pendingPanelCatId = fCat;
                pendingPanelTargetId = curId;
                switchPanelSection(secId, false);
            });
        });
    }

    private void closeGridPanel() {
        if (!panelOpen) return;
        panelOpen = false;
        panelFocusPending = false;
        ++panelLoadSeq;
        if (panelPendingLoad != null) {
            handler.removeCallbacks(panelPendingLoad);
            panelPendingLoad = null;
        }
        panelChannels.setVisibility(View.GONE);
    }

    private void switchPanelSection(final String secId, final boolean focusCats) {
        panelSection = sectionOf(secId);
        for (int i = 0; i < panelSectionAdapter.size(); i++) {
            if (panelSectionAdapter.get(i).id.equals(secId)) {
                panelSectionAdapter.setSelected(i);
            }
        }
        final int seq = ++panelLoadSeq;
        pbPanel.setVisibility(View.VISIBLE);
        tvPanelStatus.setVisibility(View.GONE);
        final String sec = panelSection;
        panelWorker.execute(() -> {
            final List<Models.Category> cats = catalog().categories(sec);
            handler.post(() -> {
                if (seq != panelLoadSeq || !panelOpen || isFinishing()) return;
                List<Models.Category> all = new ArrayList<>();
                all.add(new Models.Category(PANEL_CAT_FAV, "Favoritos"));
                if (CatalogStore.SEC_LIVE.equals(sec)) {
                    all.add(new Models.Category(PANEL_CAT_ALL, "Todos os canais"));
                }
                all.addAll(cats);
                panelCatAdapter.setItems(all);
                int initial = initialPanelCatIndex(all);
                panelCatAdapter.setSelected(initial);
                final int target = pendingPanelTargetId;
                pendingPanelTargetId = -1;
                pendingPanelCatId = null;
                loadPanelCategory(all.get(initial), false, target);
                if (focusCats) focusPanelRow(rvPanelCats, initial);
            });
        });
    }

    private int initialPanelCatIndex(List<Models.Category> all) {
        if (pendingPanelCatId != null) {
            for (int i = 0; i < all.size(); i++) {
                if (all.get(i).id.equals(pendingPanelCatId)) return i;
            }
        }
        return all.size() > 1 ? 1 : 0;
    }

    private void loadPanelCategory(Models.Category c, boolean focusFirst, int targetId) {
        panelCatId = c.id;
        for (int i = 0; i < panelCatAdapter.size(); i++) {
            if (panelCatAdapter.get(i).id.equals(c.id)) {
                panelCatAdapter.setSelected(i);
            }
        }
        if (CatalogStore.SEC_LIVE.equals(panelSection)) {
            loadPanelChannels(c, focusFirst, targetId);
        } else {
            loadPanelRows(c, focusFirst, targetId);
        }
    }

    // ---- grade: canais ----

    private void loadPanelChannels(final Models.Category c, final boolean focusFirst,
                                   final int targetId) {
        final int seq = ++panelLoadSeq;
        pbPanel.setVisibility(View.VISIBLE);
        tvPanelStatus.setVisibility(View.GONE);
        if (PANEL_CAT_FAV.equals(c.id)) {
            final List<Models.LiveChannel> favs = new ArrayList<>();
            for (Models.SavedItem it : prefs.favorites()) {
                if ("live".equals(it.kind)) {
                    favs.add(new Models.LiveChannel(it.id, it.name, it.image, "", ""));
                }
            }
            panelWorker.execute(() -> {
                final List<Models.ChannelGroup> groups = QualityGrouper.group(favs);
                handler.post(() -> {
                    if (seq != panelLoadSeq || !panelOpen || isFinishing()) return;
                    showPanelGroups(groups, focusFirst, targetId);
                });
            });
            return;
        }
        final String key = "live@" + catalog().lastSyncMillis() + ":" + c.id;
        List<Models.ChannelGroup> cachedGroups = DataCache.get().liveGroups(key);
        if (cachedGroups != null) {
            showPanelGroups(cachedGroups, focusFirst, targetId);
            return;
        }
        final String catId = c.id;
        panelWorker.execute(() -> {
            List<Models.LiveChannel> records = PANEL_CAT_ALL.equals(catId)
                    ? catalog().liveAll(null) : catalog().liveAll(catId);
            final List<Models.ChannelGroup> groups = QualityGrouper.group(records);
            DataCache.get().putLiveGroups(key, groups);
            handler.post(() -> {
                if (seq != panelLoadSeq || !panelOpen || isFinishing()) return;
                if (catId.equals(panelCatId)) showPanelGroups(groups, focusFirst, targetId);
            });
        });
    }

    private void showPanelGroups(List<Models.ChannelGroup> groups, boolean focusFirst,
                                 int targetId) {
        panelGroups = groups;
        rvPanelChannels.setVisibility(View.VISIBLE);
        rvPanelItems.setVisibility(View.GONE);
        pbPanel.setVisibility(View.GONE);
        int target = -1;
        if (targetId >= 0) {
            for (int i = 0; i < groups.size(); i++) {
                if (groups.get(i).defaultChannel().streamId == targetId) {
                    target = i;
                    break;
                }
            }
        }
        int upto = Math.min(groups.size(), PANEL_PAGE);
        if (target >= upto) {
            upto = Math.min(groups.size(), ((target / PANEL_PAGE) + 1) * PANEL_PAGE);
        }
        panelChannelAdapter.setItems(new ArrayList<>(groups.subList(0, upto)));
        if (groups.isEmpty()) {
            tvPanelStatus.setText("Nenhum canal aqui.");
            tvPanelStatus.setVisibility(View.VISIBLE);
        } else {
            tvPanelStatus.setVisibility(View.GONE);
        }
        if (target >= 0) focusPanelRow(rvPanelChannels, target);
        else if (focusFirst && !groups.isEmpty()) focusPanelRow(rvPanelChannels, 0);
    }

    private void appendPanelChannelPage() {
        int shown = panelChannelAdapter.getItemCount();
        if (shown >= panelGroups.size()) return;
        int n = Math.min(PANEL_PAGE, panelGroups.size() - shown);
        panelChannelAdapter.appendItems(
            new ArrayList<>(panelGroups.subList(shown, shown + n)));
    }

    // ---- grade: filmes/séries ----

    private void loadPanelRows(final Models.Category c, final boolean focusFirst,
                               final int targetId) {
        final int seq = ++panelLoadSeq;
        pbPanel.setVisibility(View.VISIBLE);
        tvPanelStatus.setVisibility(View.GONE);
        final boolean fav = PANEL_CAT_FAV.equals(c.id);
        final String sec = panelSection;
        final String catId = c.id;
        panelWorker.execute(() -> {
            final List<PosterEntry> acc = new ArrayList<>();
            final int total;
            if (fav) {
                acc.addAll(panelFavoriteEntries(sec));
                total = acc.size();
            } else {
                total = catalog().count(sec, catId);
                int offset = 0;
                while (offset < total) {
                    List<PosterEntry> page = panelFetchPage(sec, catId, offset, PANEL_ROW_PAGE);
                    if (page.isEmpty()) break;
                    acc.addAll(page);
                    offset += page.size();
                    if (targetId >= 0) {
                        boolean found = false;
                        for (PosterEntry e : page) {
                            if (e.id == targetId) { found = true; break; }
                        }
                        if (found) break;
                    } else {
                        break; // sem alvo: só a 1ª página; o resto vem ao rolar
                    }
                }
            }
            handler.post(() -> {
                if (seq != panelLoadSeq || !panelOpen || isFinishing()) return;
                if (!catId.equals(panelCatId)) return;
                panelTotalCount = total;
                rvPanelItems.setVisibility(View.VISIBLE);
                rvPanelChannels.setVisibility(View.GONE);
                pbPanel.setVisibility(View.GONE);
                panelRowAdapter.setItems(acc);
                if (acc.isEmpty()) {
                    tvPanelStatus.setText(fav
                        ? "Nenhum favorito aqui ainda." : "Nada nesta categoria.");
                    tvPanelStatus.setVisibility(View.VISIBLE);
                } else {
                    tvPanelStatus.setVisibility(View.GONE);
                }
                int target = -1;
                if (targetId >= 0) {
                    for (int i = 0; i < acc.size(); i++) {
                        if (acc.get(i).id == targetId) { target = i; break; }
                    }
                }
                if (target >= 0) focusPanelRow(rvPanelItems, target);
                else if (focusFirst && !acc.isEmpty()) focusPanelRow(rvPanelItems, 0);
            });
        });
    }

    private List<PosterEntry> panelFetchPage(String sec, String catId, int offset, int limit) {
        List<PosterEntry> out = new ArrayList<>();
        if (CatalogStore.SEC_VOD.equals(sec)) {
            for (Models.VodItem it : catalog().vodPage(catId, offset, limit)) {
                panelVodById.put(it.streamId, it);
                out.add(new PosterEntry(it.streamId, it.name, it.icon, panelVodInfo(it)));
            }
        } else {
            for (Models.SeriesItem it : catalog().seriesPage(catId, offset, limit)) {
                panelSeriesById.put(it.seriesId, it);
                out.add(new PosterEntry(it.seriesId, it.name, it.cover, panelSeriesInfo(it)));
            }
        }
        return out;
    }

    private List<PosterEntry> panelFavoriteEntries(String sec) {
        List<PosterEntry> out = new ArrayList<>();
        for (Models.SavedItem it : prefs.favorites()) {
            if (CatalogStore.SEC_VOD.equals(sec) && "movie".equals(it.kind)) {
                out.add(new PosterEntry(it.id, it.name, it.image));
                if (!panelVodById.containsKey(it.id)) {
                    Models.VodItem full = catalog().vodById(it.id);
                    panelVodById.put(it.id, full != null ? full
                        : new Models.VodItem(it.id, it.name, it.image, "", it.extra, "", ""));
                }
            } else if (CatalogStore.SEC_SERIES.equals(sec) && "series".equals(it.kind)) {
                out.add(new PosterEntry(it.id, it.name, it.image));
                if (!panelSeriesById.containsKey(it.id)) {
                    panelSeriesById.put(it.id,
                        new Models.SeriesItem(it.id, it.name, it.image, "", "", "", ""));
                }
            }
        }
        return out;
    }

    private void appendPanelRowPage() {
        if (panelLoadingPage || CatalogStore.SEC_LIVE.equals(panelSection)) return;
        if (PANEL_CAT_FAV.equals(panelCatId)) return;
        final int shown = panelRowAdapter.getItemCount();
        if (shown >= panelTotalCount) return;
        final int seq = panelLoadSeq;
        panelLoadingPage = true;
        final String sec = panelSection;
        final String catId = panelCatId;
        panelWorker.execute(() -> {
            final List<PosterEntry> page = panelFetchPage(sec, catId, shown, PANEL_ROW_PAGE);
            handler.post(() -> {
                panelLoadingPage = false;
                if (seq != panelLoadSeq || !panelOpen || isFinishing()) return;
                panelRowAdapter.appendItems(page);
            });
        });
    }

    private static String panelVodInfo(Models.VodItem it) {
        List<String> parts = new ArrayList<>();
        if (it.year != null && !it.year.isEmpty()) parts.add(it.year);
        if (it.rating != null && !it.rating.isEmpty() && !"0".equals(it.rating)) {
            parts.add("Nota " + it.rating);
        }
        return android.text.TextUtils.join("  •  ", parts);
    }

    private static String panelSeriesInfo(Models.SeriesItem it) {
        List<String> parts = new ArrayList<>();
        if (it.year != null && !it.year.isEmpty()) parts.add(it.year);
        if (it.rating != null && !it.rating.isEmpty() && !"0".equals(it.rating)) {
            parts.add("Nota " + it.rating);
        }
        return android.text.TextUtils.join("  •  ", parts);
    }

    // ---- grade: foco e escolhas ----

    private void focusPanelRow(final RecyclerView rv, final int position) {
        panelFocusTarget = position;
        panelFocusPending = true;
        panelFocusAttempts = 0;
        rv.scrollToPosition(position);
        tryPanelFocus(rv);
    }

    private void tryPanelFocus(final RecyclerView rv) {
        if (!panelFocusPending || !panelOpen || isFinishing()) return;
        RecyclerView.ViewHolder vh = rv.findViewHolderForAdapterPosition(panelFocusTarget);
        if (vh != null) {
            panelFocusPending = false;
            vh.itemView.requestFocus();
            return;
        }
        if (++panelFocusAttempts <= 6) {
            rv.postDelayed(() -> tryPanelFocus(rv), 120);
            rv.requestFocus();
        } else {
            panelFocusPending = false;
        }
    }

    /** OK num canal da grade: zapeia pra ele (no mesmo player, se já é ao vivo). */
    private void onPanelChannelChosen(Models.ChannelGroup group) {
        int idx = panelGroups.indexOf(group);
        if (idx < 0) return;
        if (isLive) {
            int curStream = groups.get(groupIndex).defaultChannel().streamId;
            if (group.defaultChannel().streamId == curStream) {
                closeGridPanel();
                return;
            }
            groups = new ArrayList<>(panelGroups);
            groupIndex = idx;
            variantIndex = group.defaultIndex;
            pendingSeek = 0;
            resetReconnect();
            closeGridPanel();
            loadCurrent(true);
            showOverlay();
        } else {
            // 1.3: passagem em memória, nunca serializar no Intent.
            GroupHandoff.set(new ArrayList<>(panelGroups), idx);
            Intent it = new Intent(this, PlayerActivity.class);
            it.putExtra("mode", "live");
            it.putExtra("index", idx);
            it.putExtra("cat_id", panelCatId);
            it.putExtra("target_stream", group.defaultChannel().streamId);
            startActivity(it);
            finish();
        }
    }

    /** OK num filme/série da grade: abre o detalhe dele. */
    private void onPanelEntryChosen(PosterEntry entry) {
        if (CatalogStore.SEC_VOD.equals(panelSection)) {
            Models.VodItem it = panelVodById.get(entry.id);
            Intent intent = new Intent(this, MovieDetailActivity.class);
            intent.putExtra("stream_id", entry.id);
            intent.putExtra("name", entry.name);
            intent.putExtra("icon", entry.image);
            intent.putExtra("ext", it != null ? it.containerExtension : "mp4");
            intent.putExtra("rating", it != null ? it.rating : "");
            startActivity(intent);
            finish();
        } else {
            Models.SeriesItem it = panelSeriesById.get(entry.id);
            Intent intent = new Intent(this, SeriesDetailActivity.class);
            intent.putExtra("series_id", entry.id);
            intent.putExtra("name", entry.name);
            intent.putExtra("cover", entry.image);
            intent.putExtra("plot", it != null ? it.plot : "");
            intent.putExtra("rating", it != null ? it.rating : "");
            intent.putExtra("year", it != null ? it.year : "");
            startActivity(intent);
            finish();
        }
    }

    // ---------------- ciclo de vida ----------------

    private void applyPlayerOverscan() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int side = Math.round(dm.widthPixels * 0.05f);
        int bottom = Math.round(dm.heightPixels * 0.045f);
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) bottomBar.getLayoutParams();
        lp.leftMargin = side;
        lp.rightMargin = side;
        lp.bottomMargin = bottom;
        bottomBar.setLayoutParams(lp);
        tvSpeed.setPadding(0, Math.round(dm.heightPixels * 0.03f), side, 0);
        // Relógio/data agora são CENTRAIS (1.3): sem padding lateral,
        // que era o que segurava o bloco no canto na 1.2.
        clockBox.setPadding(0, Math.round(dm.heightPixels * 0.03f), 0, 0);
    }

    @Override
    protected void onPause() {
        // Grava ANTES de pausar/soltar o motor (a posição ainda é válida).
        savePosition();
        super.onPause();
        if (engine != null) engine.pause();
    }

    @Override
    protected void onDestroy() {
        savePosition();
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        panelWorker.shutdownNow();
        releaseEngine();
    }
}
