package com.multitv.player.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.multitv.player.R;
import com.multitv.player.data.CatalogStore;
import com.multitv.player.data.DataCache;
import com.multitv.player.data.Prefs;
import com.multitv.player.data.ServerLists;

/**
 * Listas salvas (1.3): quantas listas o usuário quiser, cada uma com
 * nome, servidor, usuário e senha — e cada uma com catálogo,
 * favoritos, posições e histórico próprios. Tocar numa lista é a
 * troca EXPLÍCITA: ela vira a ativa do app inteiro e o app entra
 * nela (Início, se já tem catálogo; Sincronização, se é a primeira
 * vez). Chega-se aqui dos Ajustes e da tela de login.
 */
public final class ListsActivity extends Activity implements ServerListAdapter.Listener {

    private Prefs prefs;
    private ServerLists lists;
    private ServerListAdapter adapter;
    private RecyclerView rv;
    private TextView tvEmpty;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_lists);
        prefs = new Prefs(this);
        lists = ListSupport.openLists(this);
        // Garante a migração do login da 1.2 pra primeira lista.
        ListSupport.ensureActive(this, prefs);

        View root = findViewById(R.id.lists_root);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int side = Math.round(dm.widthPixels * 0.05f);
        root.setPadding(side, root.getPaddingTop(), side, root.getPaddingBottom());

        rv = findViewById(R.id.rv_lists);
        rv.setLayoutManager(new LinearLayoutManager(this));
        adapter = new ServerListAdapter(this);
        rv.setAdapter(adapter);
        tvEmpty = findViewById(R.id.tv_lists_empty);
        findViewById(R.id.btn_add_list).setOnClickListener(v ->
                startActivity(new Intent(this, ListEditActivity.class)));
        reload();
    }

    @Override
    protected void onResume() {
        super.onResume();
        reload();
    }

    private void reload() {
        lists = ListSupport.openLists(this);
        adapter.setItems(lists.list(), lists.activeId());
        tvEmpty.setVisibility(lists.list().isEmpty() ? View.VISIBLE : View.GONE);
    }

    // ---------------- troca explícita de lista ----------------

    @Override
    public void onActivate(ServerLists.Entry entry) {
        ListSupport.activate(lists, entry, prefs);
        DataCache cache = DataCache.get();
        cache.setAuth(null);
        cache.clearCatalogCaches();
        CatalogStore store = ListSupport.storeFor(this, entry);
        Class<?> next = store.hasData() ? HomeActivity.class : SyncActivity.class;
        Intent it = new Intent(this, next);
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(it);
        finish();
    }

    @Override
    public void onEdit(ServerLists.Entry entry) {
        Intent it = new Intent(this, ListEditActivity.class);
        it.putExtra("list_id", entry.id);
        startActivity(it);
    }

    @Override
    public void onRemove(ServerLists.Entry entry) {
        new AlertDialog.Builder(this)
            .setTitle("Remover a lista \"" + entry.name + "\"?")
            .setMessage("O catálogo, os favoritos, as posições e o histórico "
                + "desta lista serão apagados do aparelho.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Remover", (d, w) -> removeList(entry))
            .show();
    }

    private void removeList(ServerLists.Entry entry) {
        boolean wasActive = entry.id.equals(lists.activeId());
        lists.remove(entry.id);
        ServerLists.deleteListData(getFilesDir(), entry.id);
        prefs.clearFavoritesFor(entry.id);
        if (!wasActive) {
            reload();
            return;
        }
        // Saiu a ativa: a primeira que restou assume; se não restou
        // nenhuma, a sessão acaba e o app volta pro login.
        ServerLists.Entry next = lists.active();
        if (next != null) {
            ListSupport.activate(lists, next, prefs);
            DataCache cache = DataCache.get();
            cache.setAuth(null);
            cache.clearCatalogCaches();
            Toast.makeText(this, "Lista ativa agora: " + next.name, Toast.LENGTH_LONG).show();
            reload();
        } else {
            prefs.clearCredentials();
            DataCache.get().setAuth(null);
            Intent it = new Intent(this, LoginActivity.class);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(it);
            finish();
        }
    }
}
