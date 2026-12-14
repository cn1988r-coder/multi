package com.multitv.player.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.View;
import android.widget.ImageButton;

import com.multitv.player.R;
import com.multitv.player.data.AppUpdater;
import com.multitv.player.data.CatalogStore;
import com.multitv.player.data.DataCache;
import com.multitv.player.data.ImageLoader;
import com.multitv.player.data.Prefs;
import com.multitv.player.data.ServerLists;
import com.multitv.player.data.XtreamApi;

import java.io.File;

/**
 * Base das telas com barra lateral: monta a API a partir das
 * credenciais salvas, aplica a margem de overscan e liga a navegação
 * da barra lateral teal (Início, TV, Filmes, Séries, Histórico, Ajustes).
 */
public abstract class BaseActivity extends Activity {

    protected Prefs prefs;
    private XtreamApi api;
    private CatalogStore store;
    /** Chave (lista|url|usuário) com que store/api atuais foram montados. */
    private String builtForKey;

    private final Handler sbHandler = new Handler(Looper.getMainLooper());
    private Runnable sbPending;

    private static final Class<?>[] SCREENS = {
        HomeActivity.class, LiveActivity.class, MoviesActivity.class,
        SeriesActivity.class, HistoryActivity.class, SettingsActivity.class
    };
    private static final int[] SB_IDS = {
        R.id.sb_home, R.id.sb_tv, R.id.sb_movies,
        R.id.sb_series, R.id.sb_history, R.id.sb_settings
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        ImageLoader.get().init(this);
        if (!prefs.hasCredentials()) {
            startActivity(new Intent(this, LoginActivity.class));
            finish();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Se o usuário foi liberar a permissão de instalar e voltou,
        // a instalação da atualização continua sozinha daqui.
        AppUpdater.resumePendingInstall(this);
        // Se a lista ativa (ou as credenciais dela) mudou enquanto
        // esta tela estava por baixo (Listas/edição), os objetos
        // montados ficam velhos: descarta pra remontar da lista certa.
        ServerLists.Entry e = activeEntry();
        String key = e == null ? "" : e.id + "|" + e.url + "|" + e.user;
        if (builtForKey != null && !builtForKey.equals(key)) {
            store = null;
            api = null;
            builtForKey = null;
        }
    }

    @Override
    protected void onDestroy() {
        if (sbPending != null) {
            sbHandler.removeCallbacks(sbPending);
            sbPending = null;
        }
        super.onDestroy();
    }

    // ---------------- listas de servidores (1.3) ----------------

    /** Lista ativa do app inteiro (com a migração da 1.2 garantida). */
    protected ServerLists.Entry activeEntry() {
        return ListSupport.ensureActive(this, prefs);
    }

    /** Arquivo de posições ("continuar") da lista ativa. */
    protected File resumeFile() {
        ServerLists.Entry e = activeEntry();
        return ListSupport.resumeFile(this, e != null ? e.id : ServerLists.FIRST_ID);
    }

    /** Arquivo de histórico da lista ativa. */
    protected File historyFile() {
        ServerLists.Entry e = activeEntry();
        return ListSupport.historyFile(this, e != null ? e.id : ServerLists.FIRST_ID);
    }

    /** Catálogo local (disco) DA LISTA ATIVA. As telas leem daqui — nunca da rede. */
    protected CatalogStore catalog() {
        if (store == null) {
            ServerLists.Entry e = activeEntry();
            if (e != null) {
                store = ListSupport.storeFor(this, e);
                builtForKey = e.id + "|" + e.url + "|" + e.user;
            } else {
                store = new CatalogStore(new File(getFilesDir(), "catalog"));
                store.bindAccount(prefs.url() + "|" + prefs.user());
                builtForKey = "|" + prefs.url() + "|" + prefs.user();
            }
            // Índices prontos em fundo, sem segurar a abertura.
            store.warmUp();
        }
        return store;
    }

    protected XtreamApi api() {
        if (api == null) {
            ServerLists.Entry e = activeEntry();
            if (e != null) {
                api = new XtreamApi(e.url, e.user, e.pass);
                DataCache.get().setAccount(e.id + "|" + e.url + "|" + e.user);
                if (builtForKey == null) {
                    builtForKey = e.id + "|" + e.url + "|" + e.user;
                }
            } else {
                api = new XtreamApi(prefs.url(), prefs.user(), prefs.pass());
                DataCache.get().setAccount(prefs.url() + "|" + prefs.user());
            }
        }
        return api;
    }

    /** Margem de segurança contra o corte das bordas da TV (~5%). */
    protected void applyOverscan(View content) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int right = Math.round(dm.widthPixels * 0.05f / dm.density);
        int top = Math.round(dm.heightPixels * 0.045f / dm.density);
        int bottom = Math.round(dm.heightPixels * 0.045f / dm.density);
        int left = content.getPaddingLeft();
        content.setPadding(left, top, right, bottom);
    }

    /**
     * Liga os botões da barra lateral. current = índice da tela atual
     * (0..5). firstContentFocusId = view do conteúdo que recebe o foco
     * ao sair da barra para a direita.
     */
    protected void setupSidebar(final int current, final int firstContentFocusId) {
        for (int i = 0; i < SB_IDS.length; i++) {
            final int idx = i;
            final ImageButton b = findViewById(SB_IDS[i]);
            if (b == null) continue;
            b.setSelected(idx == current);
            if (firstContentFocusId != 0) b.setNextFocusRightId(firstContentFocusId);
            b.setOnClickListener(v -> {
                if (idx != current) go(SCREENS[idx]);
            });
            // Navegação por FOCO (pedido do Carlos na 1.3): parou o
            // foco num ícone de outra tela por ~300ms, a tela troca
            // sozinha — sem precisar apertar OK. Passar rápido pela
            // barra não dispara nada: cada foco novo cancela o anterior.
            b.setOnFocusChangeListener((v, hasFocus) -> {
                if (sbPending != null) {
                    sbHandler.removeCallbacks(sbPending);
                    sbPending = null;
                }
                if (!hasFocus || idx == current || isFinishing()) return;
                sbPending = () -> {
                    sbPending = null;
                    if (b.hasFocus() && !isFinishing() && !isDestroyed()) {
                        go(SCREENS[idx]);
                    }
                };
                sbHandler.postDelayed(sbPending, 300);
            });
        }
    }

    /** Foco inicial da tela (depois que o layout assentou). */
    protected void focusFirst(int viewId) {
        final View v = findViewById(viewId);
        if (v != null) v.post(() -> v.requestFocus());
    }

    protected void go(Class<?> cls) {
        Intent it = new Intent(this, cls);
        it.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
        startActivity(it);
        finish();
        overridePendingTransition(0, 0);
    }

    /** Formata unix (segundos) como dd/MM/yyyy; "" se não houver data. */
    public static String formatDate(long unixSeconds) {
        if (unixSeconds <= 0) return "";
        java.text.SimpleDateFormat sdf =
            new java.text.SimpleDateFormat("dd/MM/yyyy", new java.util.Locale("pt", "BR"));
        sdf.setTimeZone(java.util.TimeZone.getTimeZone("America/Sao_Paulo"));
        return sdf.format(new java.util.Date(unixSeconds * 1000L));
    }
}
