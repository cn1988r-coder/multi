package com.multitv.player.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.multitv.player.R;
import com.multitv.player.data.CatalogStore;
import com.multitv.player.data.DataCache;
import com.multitv.player.data.ImageLoader;
import com.multitv.player.data.Models;
import com.multitv.player.data.Prefs;
import com.multitv.player.data.XtreamApi;

/**
 * Login Xtream: URL + usuário + senha, validados no player_api.php.
 * A tela rola (ScrollView) e o conteúdo cabe em 540dp de altura;
 * margens laterais de overscan aplicadas por código (~5%).
 */
public final class LoginActivity extends Activity {

    private EditText etUrl, etUser, etPass;
    private Button btnLogin, btnLists;
    private ProgressBar pb;
    private TextView tvStatus;
    private Prefs prefs;
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ImageLoader.get().init(this);
        prefs = new Prefs(this);

        // ABERTURA RÁPIDA (1.3): já tem sessão salva → direto pra
        // Início (ou pra Sincronização, se a lista ativa ainda não
        // tem catálogo), SEM rede e SEM montar o formulário. Na 1.2
        // a abertura esperava a autenticação (com esperas de 429)
        // antes de mostrar qualquer tela — era o "app pensa muito
        // pra abrir". A validação da sessão acontece depois, em fundo.
        if (prefs.hasCredentials()) {
            com.multitv.player.data.ServerLists.Entry active =
                    ListSupport.ensureActive(this, prefs);
            CatalogStore store = active != null
                    ? ListSupport.storeFor(this, active)
                    : new CatalogStore(new java.io.File(getFilesDir(), "catalog"));
            if (active != null) {
                DataCache.get().setAccount(
                        active.id + "|" + active.url + "|" + active.user);
            }
            Class<?> next = store.hasData() ? HomeActivity.class : SyncActivity.class;
            startActivity(new Intent(this, next));
            finish();
            return;
        }

        setContentView(R.layout.activity_login);

        // Overscan: 5% de cada lado sobre a raiz rolável
        View scroll = findViewById(R.id.login_scroll);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int side = Math.round(dm.widthPixels * 0.05f / dm.density);
        scroll.setPadding(side, 0, side, 0);

        etUrl = findViewById(R.id.et_url);
        etUser = findViewById(R.id.et_user);
        etPass = findViewById(R.id.et_pass);
        btnLogin = findViewById(R.id.btn_login);
        btnLists = findViewById(R.id.btn_lists);
        pb = findViewById(R.id.pb_login);
        tvStatus = findViewById(R.id.tv_status);

        etUrl.setText(prefs.url());
        etUser.setText(prefs.user());
        etPass.setText(prefs.pass());

        btnLogin.setOnClickListener(v -> tryLogin());
        btnLists.setOnClickListener(v ->
                startActivity(new Intent(this, ListsActivity.class)));
        etPass.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                tryLogin();
                return true;
            }
            return false;
        });

        etUrl.requestFocus();
    }

    private void tryLogin() {
        if (busy) return;
        String url = etUrl.getText().toString().trim();
        String user = etUser.getText().toString().trim();
        String pass = etPass.getText().toString().trim();
        if (url.isEmpty()) { fail("Digite o endereço do servidor."); etUrl.requestFocus(); return; }
        if (user.isEmpty()) { fail("Digite o usuário."); etUser.requestFocus(); return; }
        if (pass.isEmpty()) { fail("Digite a senha."); etPass.requestFocus(); return; }

        setBusy(true);
        tvStatus.setText("");
        final XtreamApi api = new XtreamApi(url, user, pass);
        // Se o servidor limitar (429), o app espera e tenta de novo sozinho;
        // a tela avisa em vez de travar o usuário.
        api.setRateLimitListener(waitMs -> runOnUiThread(() ->
            tvStatus.setText("O servidor pediu uma pausa — aguardando para tentar de novo…")));
        api.authenticate(new XtreamApi.Callback<Models.AuthInfo>() {
            @Override
            public void onOk(Models.AuthInfo info) {
                setBusy(false);
                if (!info.authOk) {
                    fail("Usuário ou senha não conferem neste servidor.");
                    return;
                }
                if (info.status != null && !info.status.isEmpty()
                        && !"Active".equalsIgnoreCase(info.status)) {
                    fail("Esta conta está " + traduzStatus(info.status) + ".");
                    return;
                }
                // Login válido vira LISTA (1.3): se já existe uma
                // lista com este servidor+usuário, é ela (atualiza a
                // senha se mudou); senão nasce uma nova, nomeada pelo
                // endereço. Ela vira a ativa e o espelho em Prefs.
                String norm = XtreamApi.normalizeBase(url);
                com.multitv.player.data.ServerLists lists = ListSupport.openLists(LoginActivity.this);
                com.multitv.player.data.ServerLists.Entry entry = lists.find(norm, user);
                if (entry == null) {
                    String newId = lists.add(
                        com.multitv.player.data.ServerLists.defaultNameFor(norm),
                        norm, user, pass);
                    entry = lists.get(newId);
                } else if (!entry.pass.equals(pass)) {
                    lists.update(entry.id, entry.name, entry.url, entry.user, pass);
                    entry = lists.get(entry.id);
                }
                ListSupport.activate(lists, entry, prefs);
                DataCache cache = DataCache.get();
                cache.setAccount(entry.id + "|" + entry.url + "|" + entry.user);
                cache.setAuth(info);
                // Catálogo da lista vazio -> sincroniza uma vez antes
                // de entrar; com catálogo pronto, entra direto.
                CatalogStore store = ListSupport.storeFor(LoginActivity.this, entry);
                Class<?> next = store.hasData() ? HomeActivity.class : SyncActivity.class;
                startActivity(new Intent(LoginActivity.this, next));
                finish();
            }

            @Override
            public void onError(String message) {
                setBusy(false);
                fail(message);
            }
        });
    }

    private String traduzStatus(String s) {
        if ("Expired".equalsIgnoreCase(s)) return "vencida";
        if ("Banned".equalsIgnoreCase(s)) return "bloqueada";
        if ("Disabled".equalsIgnoreCase(s)) return "desativada";
        return s;
    }

    private void setBusy(boolean b) {
        busy = b;
        pb.setVisibility(b ? View.VISIBLE : View.GONE);
        btnLogin.setEnabled(!b);
    }

    private void fail(String msg) {
        tvStatus.setText(msg);
    }
}
