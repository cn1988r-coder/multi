package com.multitv.player.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import com.multitv.player.R;
import com.multitv.player.data.Prefs;
import com.multitv.player.data.ServerLists;
import com.multitv.player.data.XtreamApi;

/**
 * Adicionar/editar uma lista (nome, endereço, usuário, senha).
 * Salvar NÃO bate na rede: a validação acontece quando a lista é
 * ativada e sincroniza. Salvar também NÃO troca a lista ativa —
 * troca é só o toque na tela de Listas. Única exceção: a PRIMEIRA
 * lista do aparelho já nasce ativa (senão o app ficaria sem sessão).
 */
public final class ListEditActivity extends Activity {

    private EditText etName, etUrl, etUser, etPass;
    private TextView tvStatus;
    private String editId;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_list_edit);

        View scroll = findViewById(R.id.edit_scroll);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int side = Math.round(dm.widthPixels * 0.05f / dm.density);
        scroll.setPadding(side, 0, side, 0);

        etName = findViewById(R.id.et_list_name);
        etUrl = findViewById(R.id.et_list_url);
        etUser = findViewById(R.id.et_list_user);
        etPass = findViewById(R.id.et_list_pass);
        tvStatus = findViewById(R.id.tv_edit_status);

        editId = getIntent().getStringExtra("list_id");
        if (editId != null) {
            ((TextView) findViewById(R.id.tv_edit_title)).setText("Editar lista");
            ServerLists.Entry e = ListSupport.openLists(this).get(editId);
            if (e != null) {
                etName.setText(e.name);
                etUrl.setText(e.url);
                etUser.setText(e.user);
                etPass.setText(e.pass);
            }
        }
        findViewById(R.id.btn_list_save).setOnClickListener(v -> save());
        (editId != null ? etName : etUrl).requestFocus();
    }

    private void save() {
        String url = etUrl.getText().toString().trim();
        String user = etUser.getText().toString().trim();
        String pass = etPass.getText().toString().trim();
        String name = etName.getText().toString().trim();
        if (url.isEmpty()) { tvStatus.setText("Digite o endereço do servidor."); etUrl.requestFocus(); return; }
        if (user.isEmpty()) { tvStatus.setText("Digite o usuário."); etUser.requestFocus(); return; }
        if (pass.isEmpty()) { tvStatus.setText("Digite a senha."); etPass.requestFocus(); return; }
        String norm = XtreamApi.normalizeBase(url);
        if (name.isEmpty()) name = ServerLists.defaultNameFor(norm);

        Prefs prefs = new Prefs(this);
        ServerLists lists = ListSupport.openLists(this);
        boolean firstEver = lists.list().isEmpty();
        String savedId;
        if (editId != null) {
            lists.update(editId, name, norm, user, pass);
            savedId = editId;
            // Editou a ATIVA: o espelho de credenciais acompanha.
            if (editId.equals(lists.activeId())) {
                ListSupport.activate(lists, lists.get(editId), prefs);
            }
        } else {
            savedId = lists.add(name, norm, user, pass);
        }
        Toast.makeText(this, "Lista salva: " + name, Toast.LENGTH_SHORT).show();

        if (firstEver && editId == null) {
            // Primeira lista do aparelho: nasce ativa e o app entra
            // nela (pela Sincronização, pois ainda não tem catálogo).
            ListSupport.activate(lists, lists.get(savedId), prefs);
            Intent it = new Intent(this, SyncActivity.class);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(it);
        }
        finish();
    }
}
