package com.multitv.player.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.multitv.player.R;
import com.multitv.player.data.CatalogStore;
import com.multitv.player.data.DataCache;
import com.multitv.player.data.Prefs;
import com.multitv.player.data.SyncEngine;
import com.multitv.player.data.XtreamApi;

import java.io.File;

/**
 * Sincronização inicial do catálogo: barra e contagem honestas, rodando
 * fora da main thread (SyncEngine). Se a sync cair no meio, a próxima
 * tentativa retoma sem duplicar. O usuário pode entrar mesmo assim —
 * a sincronização continua em segundo plano.
 */
public final class SyncActivity extends Activity implements SyncEngine.Listener {

    private ProgressBar pb;
    private TextView tvDetail;
    private TextView tvCount;
    private Button btnRetry;
    private Button btnSkip;
    private CatalogStore store;
    private XtreamApi api;
    private boolean errorState = false;
    private boolean waiting = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Prefs prefs = new Prefs(this);
        if (!prefs.hasCredentials()) {
            startActivity(new Intent(this, LoginActivity.class));
            finish();
            return;
        }
        setContentView(R.layout.activity_sync);
        pb = findViewById(R.id.pb_sync);
        tvDetail = findViewById(R.id.tv_sync_detail);
        tvCount = findViewById(R.id.tv_sync_count);
        btnRetry = findViewById(R.id.btn_sync_retry);
        btnSkip = findViewById(R.id.btn_sync_skip);

        // A sync é da LISTA ATIVA (1.3): catálogo e credenciais dela.
        com.multitv.player.data.ServerLists.Entry active =
                ListSupport.ensureActive(this, prefs);
        if (active != null) {
            store = ListSupport.storeFor(this, active);
            api = new XtreamApi(active.url, active.user, active.pass);
            DataCache.get().setAccount(active.id + "|" + active.url + "|" + active.user);
        } else {
            store = new CatalogStore(new File(getFilesDir(), "catalog"));
            store.bindAccount(prefs.url() + "|" + prefs.user());
            api = new XtreamApi(prefs.url(), prefs.user(), prefs.pass());
            DataCache.get().setAccount(prefs.url() + "|" + prefs.user());
        }

        btnRetry.setOnClickListener(v -> {
            errorState = false;
            btnRetry.setVisibility(View.GONE);
            tvDetail.setText("Conectando ao servidor…");
            SyncEngine.start(api, store);
        });
        btnSkip.setOnClickListener(v -> goHome());
        btnSkip.post(() -> btnSkip.requestFocus());

        SyncEngine.addListener(this);
        if (!SyncEngine.isRunning()) {
            SyncEngine.start(api, store);
        } else {
            tvDetail.setText("Sincronização em andamento…");
        }
    }

    @Override
    protected void onDestroy() {
        SyncEngine.removeListener(this);
        super.onDestroy();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK
                && event.getAction() == KeyEvent.ACTION_DOWN) {
            goHome(); // a sync continua em segundo plano
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    // ------------------------------------------------------------ SyncEngine.Listener

    @Override
    public void onProgress(String sectionLabel, int catsDone, int catsTotal, int itemsDone) {
        if (errorState) return;
        waiting = false; // progresso de novo = a pausa acabou
        int idx = sectionIndex(sectionLabel);
        float frac = catsTotal > 0 ? (float) catsDone / catsTotal : 0f;
        int overall = Math.round(((idx + frac) / 3f) * 1000f);
        pb.setProgress(Math.max(pb.getProgress(), overall));
        tvDetail.setText(sectionLabel + " — categoria "
                + Math.min(catsDone, catsTotal) + " de " + catsTotal);
        if (itemsDone > 0) {
            tvCount.setText(itemsDone + " itens baixados nesta seção");
        }
    }

    @Override
    public void onWaiting(String message) {
        if (errorState) return;
        waiting = true;
        tvDetail.setText(message);
        tvCount.setText("A sincronização continua sozinha quando o servidor liberar.");
    }

    private boolean restartedAfterEmpty;

    @Override
    public void onFinished(boolean ok, String error) {
        if (ok) {
            // Uma sync de OUTRA lista pode ter terminado enquanto esta
            // tela esperava a sua (troca de lista no meio): se ESTA
            // lista continua sem catálogo, roda a dela uma vez em vez
            // de entrar numa Início vazia.
            if (!store.hasData() && !restartedAfterEmpty) {
                restartedAfterEmpty = true;
                SyncEngine.start(api, store);
                return;
            }
            pb.setProgress(1000);
            goHome();
        } else {
            errorState = true;
            tvDetail.setText(error != null ? error : "A sincronização falhou.");
            tvCount.setText("O que já baixou fica guardado — tentar de novo continua de onde parou.");
            btnRetry.setVisibility(View.VISIBLE);
            btnRetry.requestFocus();
        }
    }

    private static int sectionIndex(String label) {
        if ("Filmes".equals(label)) return 1;
        if ("Séries".equals(label)) return 2;
        return 0;
    }

    private void goHome() {
        Intent it = new Intent(this, HomeActivity.class);
        it.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
        startActivity(it);
        finish();
        overridePendingTransition(0, 0);
    }
}
