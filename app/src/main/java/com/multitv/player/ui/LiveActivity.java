package com.multitv.player.ui;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.multitv.player.R;
import com.multitv.player.data.CatalogStore;
import com.multitv.player.data.DataCache;
import com.multitv.player.data.Models;
import com.multitv.player.data.QualityGrouper;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * TV ao vivo: "Buscar" + categorias à esquerda, canais (agrupados por
 * qualidade) à direita. TODOS os dados vêm do cache local (CatalogStore):
 * trocar de categoria e buscar NÃO tocam a rede. A lista é paginada
 * (blocos de grupos conforme rola) e o resultado da busca é acionável:
 * OK num canal abre o player direto nele.
 */
public final class LiveActivity extends BaseActivity {

    private static final String CAT_FAV = "__fav";
    private static final String CAT_ALL = "";
    private static final int PAGE = 200;

    private RecyclerView rvCats, rvChannels;
    private CategoryAdapter catAdapter;
    private ChannelAdapter channelAdapter;
    private ProgressBar pb;
    private TextView tvTitle, tvStatus;
    private EditText etSearch;
    private View rowSearch;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable pendingLoad;
    private String currentCatId = null;
    private boolean searching;
    private int loadSeq;

    /** Grupos completos da visão atual; o adapter mostra uma janela deles. */
    private List<Models.ChannelGroup> currentGroups = new ArrayList<>();
    private boolean pendingChannelFocus;
    private int focusAttempts;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_live);
        applyOverscan(findViewById(R.id.live_content));

        rvCats = findViewById(R.id.rv_cats);
        rvChannels = findViewById(R.id.rv_channels);
        pb = findViewById(R.id.pb_live);
        tvTitle = findViewById(R.id.tv_live_title);
        tvStatus = findViewById(R.id.tv_live_status);
        etSearch = findViewById(R.id.et_search);
        rowSearch = findViewById(R.id.row_search);

        rvCats.setLayoutManager(new LinearLayoutManager(this));
        rvChannels.setLayoutManager(new LinearLayoutManager(this));
        // Sem animador de itens: nada de fade/redesenho da lista inteira.
        rvCats.setItemAnimator(null);
        rvChannels.setItemAnimator(null);

        catAdapter = new CategoryAdapter(new CategoryAdapter.Listener() {
            @Override
            public void onCategoryFocused(int pos, Models.Category c) {
                scheduleLoad(c);
            }

            @Override
            public void onCategoryClicked(int pos, Models.Category c) {
                loadCategory(c, true);
            }
        });
        rvCats.setAdapter(catAdapter);

        channelAdapter = new ChannelAdapter((pos, group) -> openPlayer(group));
        rvChannels.setAdapter(channelAdapter);
        rvChannels.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(RecyclerView rv, int dx, int dy) {
                LinearLayoutManager lm = (LinearLayoutManager) rv.getLayoutManager();
                if (lm == null) return;
                if (lm.findLastVisibleItemPosition() >= channelAdapter.getItemCount() - 20) {
                    appendNextPage();
                }
            }
        });

        rowSearch.setOnClickListener(v -> startSearch());
        etSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (searching) scheduleSearch(s.toString());
            }
        });
        etSearch.setOnEditorActionListener((v, actionId, event) -> {
            hideKeyboard();
            requestChannelFocus();
            return true;
        });
        // Do campo de busca, SETA PRA BAIXO cai no primeiro resultado.
        etSearch.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                hideKeyboard();
                requestChannelFocus();
                return true;
            }
            return false;
        });

        setupSidebar(1, R.id.row_search);
        loadCategories();
    }

    // ---------------- categorias ----------------

    private void loadCategories() {
        setLoading(true);
        worker.execute(() -> {
            final List<Models.Category> cats = catalog().categories(CatalogStore.SEC_LIVE);
            handler.post(() -> {
                if (isFinishing()) return;
                setLoading(false);
                showCategories(cats);
            });
        });
    }

    private void showCategories(List<Models.Category> serverCats) {
        List<Models.Category> all = new ArrayList<>();
        all.add(new Models.Category(CAT_FAV, "Favoritos"));
        all.add(new Models.Category(CAT_ALL, "Todos os canais"));
        all.addAll(serverCats);
        catAdapter.setItems(all);
        // Foco inicial na primeira categoria do servidor (ou em "Todos")
        final int initial = serverCats.isEmpty() ? 1 : 2;
        catAdapter.setSelected(initial);
        rvCats.post(() -> {
            RecyclerView.ViewHolder h2 = rvCats.findViewHolderForAdapterPosition(initial);
            if (h2 != null) h2.itemView.requestFocus();
        });
        loadCategory(all.get(initial), false);
    }

    private void scheduleLoad(final Models.Category c) {
        if (pendingLoad != null) handler.removeCallbacks(pendingLoad);
        pendingLoad = () -> loadCategory(c, false);
        handler.postDelayed(pendingLoad, 280);
    }

    private void loadCategory(Models.Category c, boolean focusChannels) {
        if (searching) stopSearch(false);
        currentCatId = c.id;
        tvTitle.setText(c.name);
        for (int i = 0; i < catAdapter.size(); i++) {
            if (catAdapter.get(i).id.equals(c.id)) catAdapter.setSelected(i);
        }
        if (CAT_FAV.equals(c.id)) {
            loadFavorites();
            return;
        }
        // lastSyncMillis muda a cada sync completa: grupos velhos não casam.
        final String key = "live@" + catalog().lastSyncMillis() + ":" + c.id;
        List<Models.ChannelGroup> cachedGroups = DataCache.get().liveGroups(key);
        if (cachedGroups != null) {
            ++loadSeq; // invalida qualquer carga anterior ainda em voo
            setLoading(false);
            showGroups(cachedGroups, focusChannels);
            return;
        }
        final int seq = ++loadSeq;
        setLoading(true);
        hideStatus();
        final String catId = c.id;
        worker.execute(() -> {
            List<Models.LiveChannel> records = CAT_ALL.equals(catId)
                    ? catalog().liveAll(null) : catalog().liveAll(catId);
            final List<Models.ChannelGroup> groups = QualityGrouper.group(records);
            DataCache.get().putLiveGroups(key, groups);
            handler.post(() -> {
                if (seq != loadSeq || isFinishing()) return;
                setLoading(false);
                if (catId.equals(currentCatId)) showGroups(groups, focusChannels);
            });
        });
    }

    private void loadFavorites() {
        List<Models.LiveChannel> favs = new ArrayList<>();
        for (Models.SavedItem it : prefs.favorites()) {
            if ("live".equals(it.kind)) {
                favs.add(new Models.LiveChannel(it.id, it.name, it.image, "", ""));
            }
        }
        if (favs.isEmpty()) {
            currentGroups = new ArrayList<>();
            channelAdapter.setItems(new ArrayList<>());
            setLoading(false);
            showStatus("Nenhum canal favorito ainda.");
            return;
        }
        final int seq = ++loadSeq;
        worker.execute(() -> {
            final List<Models.ChannelGroup> groups = QualityGrouper.group(favs);
            handler.post(() -> {
                if (seq != loadSeq || isFinishing()) return;
                setLoading(false);
                showGroups(groups, false);
            });
        });
    }

    /** Publica os grupos: o adapter recebe a primeira janela; o resto vem ao rolar. */
    private void showGroups(List<Models.ChannelGroup> groups, boolean focusChannels) {
        currentGroups = groups;
        int n = Math.min(PAGE, groups.size());
        channelAdapter.setItems(new ArrayList<>(groups.subList(0, n)));
        if (groups.isEmpty()) {
            showStatus(searching ? "Nenhum canal encontrado." : "Nenhum canal aqui.");
        } else {
            hideStatus();
        }
        if (focusChannels) requestChannelFocus();
    }

    private void appendNextPage() {
        int shown = channelAdapter.getItemCount();
        if (shown >= currentGroups.size()) return;
        int n = Math.min(PAGE, currentGroups.size() - shown);
        channelAdapter.appendItems(
                new ArrayList<>(currentGroups.subList(shown, shown + n)));
    }

    // ---------------- foco no primeiro canal ----------------

    /** Pede foco no primeiro canal da lista, tentando de novo até ele existir. */
    private void requestChannelFocus() {
        pendingChannelFocus = true;
        focusAttempts = 0;
        tryChannelFocus();
    }

    private void tryChannelFocus() {
        if (!pendingChannelFocus || isFinishing()) return;
        RecyclerView.ViewHolder vh = rvChannels.findViewHolderForAdapterPosition(0);
        if (vh != null) {
            pendingChannelFocus = false;
            vh.itemView.requestFocus();
            return;
        }
        if (++focusAttempts <= 5) {
            rvChannels.postDelayed(this::tryChannelFocus, 120);
            rvChannels.requestFocus();
        } else {
            pendingChannelFocus = false;
        }
    }

    // ---------------- busca (só cache local) ----------------

    private void startSearch() {
        searching = true;
        ++loadSeq; // invalida cargas de categoria ainda em voo
        etSearch.setVisibility(View.VISIBLE);
        etSearch.setText("");
        etSearch.requestFocus();
        showKeyboard();
        tvTitle.setText("Buscar canal");
        currentGroups = new ArrayList<>();
        channelAdapter.setItems(new ArrayList<>());
        hideStatus();
    }

    private void scheduleSearch(final String rawQuery) {
        if (pendingLoad != null) handler.removeCallbacks(pendingLoad);
        final String q = rawQuery == null ? "" : rawQuery.trim();
        pendingLoad = () -> runSearch(q);
        handler.postDelayed(pendingLoad, 320);
    }

    private void runSearch(final String query) {
        if (!searching) return;
        if (query.length() < 2) {
            currentGroups = new ArrayList<>();
            channelAdapter.setItems(new ArrayList<>());
            hideStatus();
            return;
        }
        final int seq = ++loadSeq;
        setLoading(true);
        worker.execute(() -> {
            // Busca no cache local inteiro (todas as categorias), sem rede.
            List<Models.LiveChannel> found = catalog().searchLiveAll(query);
            final List<Models.ChannelGroup> groups = QualityGrouper.group(found);
            handler.post(() -> {
                if (seq != loadSeq || isFinishing() || !searching) return;
                setLoading(false);
                showGroups(groups, false);
                if (groups.isEmpty()) {
                    showStatus("Nenhum canal encontrado para \"" + query + "\".");
                }
                // Se o usuário já pediu pra ir ao resultado, foca o primeiro.
                if (pendingChannelFocus) tryChannelFocus();
            });
        });
    }

    private void stopSearch(boolean refocus) {
        searching = false;
        pendingChannelFocus = false;
        etSearch.setVisibility(View.GONE);
        hideKeyboard();
        if (refocus) rowSearch.requestFocus();
    }

    private void showKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(etSearch, InputMethodManager.SHOW_IMPLICIT);
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(etSearch.getWindowToken(), 0);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN
                && event.getKeyCode() == KeyEvent.KEYCODE_BACK && searching) {
            stopSearch(true);
            // Recarrega a categoria que estava selecionada
            for (int i = 0; i < catAdapter.size(); i++) {
                if (catAdapter.get(i).id.equals(currentCatId)) {
                    loadCategory(catAdapter.get(i), false);
                    break;
                }
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    // ---------------- player / utilidades ----------------

    /** OK num resultado (categoria ou busca): abre o player direto naquele canal. */
    private void openPlayer(Models.ChannelGroup group) {
        int idx = currentGroups.indexOf(group);
        if (idx < 0) return;
        // 1.3: os grupos vão por passagem em memória (GroupHandoff) —
        // serializar a lista no Intent estourava o Binder com
        // categoria gigante e era um dos pontos de morte do app.
        GroupHandoff.set(new ArrayList<>(currentGroups), idx);
        Intent it = new Intent(this, PlayerActivity.class);
        it.putExtra("mode", "live");
        it.putExtra("index", idx);
        it.putExtra("cat_id", currentCatId);
        it.putExtra("target_stream", group.defaultChannel().streamId);
        startActivity(it);
    }

    private void setLoading(boolean loading) {
        pb.setVisibility(loading ? View.VISIBLE : View.GONE);
    }

    private void showStatus(String msg) {
        tvStatus.setText(msg);
        tvStatus.setVisibility(View.VISIBLE);
    }

    private void hideStatus() {
        tvStatus.setVisibility(View.GONE);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        worker.shutdownNow();
    }
}
