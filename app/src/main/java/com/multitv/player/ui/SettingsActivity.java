package com.multitv.player.ui;

import android.content.Intent;
import android.os.Bundle;
import android.widget.TextView;

import com.multitv.player.R;
import com.multitv.player.data.AppUpdater;
import com.multitv.player.data.DataCache;
import com.multitv.player.data.Models;
import com.multitv.player.data.SyncEngine;
import com.multitv.player.data.XtreamApi;

/** Ajustes: dados da conta, vencimento e sair/trocar servidor. */
public final class SettingsActivity extends BaseActivity {

    private TextView tvUser, tvServer, tvStatus, tvExpiry, tvEngine, tvMsg;

    /** Acompanha a atualização do catálogo disparada pelo botão. */
    private final SyncEngine.Listener syncListener = new SyncEngine.Listener() {
        @Override
        public void onProgress(String section, int done, int total, int items) {
            tvMsg.setText("Atualizando o catálogo: " + section + " ("
                    + Math.min(done, total) + "/" + total + ")…");
        }

        @Override
        public void onFinished(boolean ok, String error) {
            SyncEngine.removeListener(this);
            tvMsg.setText(ok ? "Dados atualizados."
                    : (error != null ? error : "A atualização falhou."));
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        applyOverscan(findViewById(R.id.settings_content));

        tvUser = findViewById(R.id.tv_acc_user);
        tvServer = findViewById(R.id.tv_acc_server);
        tvStatus = findViewById(R.id.tv_acc_status);
        tvExpiry = findViewById(R.id.tv_acc_expiry);
        tvEngine = findViewById(R.id.tv_acc_engine);
        tvMsg = findViewById(R.id.tv_set_status);
        ((TextView) findViewById(R.id.tv_acc_version)).setText(
            "Versão do aplicativo: " + AppUpdater.installedVersion(this));

        findViewById(R.id.btn_refresh).setOnClickListener(v -> refreshAccount());
        findViewById(R.id.btn_lists).setOnClickListener(v ->
                startActivity(new Intent(this, ListsActivity.class)));
        findViewById(R.id.btn_update).setOnClickListener(v -> {
            tvMsg.setText("Verificando atualização…");
            AppUpdater.checkManual(this, new AppUpdater.ManualCallback() {
                @Override public void onUpToDate() {
                    tvMsg.setText("Você está na versão mais recente.");
                }
                @Override public void onError(String message) {
                    tvMsg.setText(message);
                }
            });
        });
        findViewById(R.id.btn_logout).setOnClickListener(v -> {
            try {
                catalog().wipe(); // apaga o catálogo local da conta
            } catch (Exception ignored) {
            }
            prefs.clearCredentials();
            DataCache.get().setAccount("");
            Intent it = new Intent(this, LoginActivity.class);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(it);
            finish();
        });

        setupSidebar(5, R.id.btn_refresh);
        focusFirst(R.id.btn_refresh);
        bindAccount(DataCache.get().auth());
    }

    private void bindAccount(Models.AuthInfo auth) {
        tvUser.setText("Usuário: " + prefs.user());
        tvServer.setText("Servidor: " + prefs.url());
        tvEngine.setText("Motor de reprodução: "
            + (prefs.isExo() ? "ExoPlayer" : "Player do Sistema"));
        if (auth == null) {
            tvStatus.setText("Status: —");
            tvExpiry.setText("Vencimento: —");
            return;
        }
        tvStatus.setText("Status: " + traduzStatus(auth.status)
            + "   •   Conexões: " + auth.activeCons + " de " + auth.maxConnections);
        String exp = formatDate(auth.expDate);
        tvExpiry.setText("Vencimento: " + (exp.isEmpty() ? "sem data de vencimento" : exp));
    }

    private String traduzStatus(String s) {
        if (s == null || s.isEmpty()) return "—";
        if ("Active".equalsIgnoreCase(s)) return "Ativa";
        if ("Expired".equalsIgnoreCase(s)) return "Vencida";
        if ("Banned".equalsIgnoreCase(s)) return "Bloqueada";
        if ("Disabled".equalsIgnoreCase(s)) return "Desativada";
        return s;
    }

    private void refreshAccount() {
        tvMsg.setText("Atualizando…");
        api().authenticate(new XtreamApi.Callback<Models.AuthInfo>() {
            @Override public void onOk(Models.AuthInfo info) {
                DataCache.get().setAuth(info);
                bindAccount(info);
                tvMsg.setText("Dados atualizados.");
            }
            @Override public void onError(String message) {
                tvMsg.setText(message);
            }
        });
        // E o catálogo inteiro atualiza em segundo plano, sem travar a tela.
        if (SyncEngine.isRunning()) {
            tvMsg.setText("A atualização do catálogo já está em andamento.");
        } else {
            SyncEngine.addListener(syncListener);
            SyncEngine.start(api(), catalog());
        }
    }

    @Override
    protected void onDestroy() {
        SyncEngine.removeListener(syncListener);
        super.onDestroy();
    }
}
