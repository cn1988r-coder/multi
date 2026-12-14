package com.multitv.player.ui;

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
import com.multitv.player.data.Models;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Esqueleto das telas de catálogo (Filmes e Séries): "Buscar" + categorias
 * à esquerda, LISTA de títulos à direita (mini-pôster 2:3 fixo + nome +
 * informação — desenho aprovado pelo Carlos na 1.2, substituindo a grade
 * de pôsteres). TODOS os dados vêm do cache local (CatalogStore) — nada
 * de rede ao trocar de categoria ou buscar. A lista é paginada (blocos
 * de 60 conforme rola) e a linha tem geometria fixa: a lista nasce
 * montada e estável, a imagem só preenche o espaço. O resultado da
 * busca é acionável: OK abre o detalhe.
 */
public abstract class CatalogActivity extends BaseActivity {

    protected static final String CAT_FAV = "__fav";
    private static final int PAGE = 60;

    private RecyclerView rvCats, rvGrid;
    private CategoryAdapter catAdapter;
    private CatalogListAdapter posterAdapter;
    private ProgressBar pb;
    private TextView tvTitle, tvStatus;
    private EditText etSearch;
    private View rowSearch;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable pendingLoad;
    private String currentCatId;
    private boolean searching;
    private String currentQuery = "";
    private int totalCount;
    private boolean loadingPage;
    private int loadSeq;
    private boolean pendingGridFocus;
    private int focusAttempts;

    protected abstract int sidebarIndex();

    /** Seção do CatalogStore (SEC_VOD ou SEC_SERIES). */
    protected abstract String section();

    // Os métodos fetch* rodam SEMPRE na thread de trabalho (nunca na main).
    protected abstract List<PosterEntry> fetchPage(String catId, int offset, int limit);

    protected abstract int fetchCount(String catId);

    protected abstract List<PosterEntry> fetchSearchPage(String q, int offset, int limit);

    protected abstract int fetchSearchCount(String q);

    protected abstract List<PosterEntry> favoriteEntries();

    protected abstract String searchTitle();

    protected abstract String searchHint();

    protected abstract void onEntryClicked(PosterEntry entry);

    /** Categoria que deve abrir selecionada (vinda da tela inicial). */
    protected String initialCategoryId() {
        return null;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_catalog);
        applyOverscan(findViewById(R.id.cat_content));

        rvCats = findViewById(R.id.rv_cats);
        rvGrid = findViewById(R.id.rv_grid);
        pb = findViewById(R.id.pb_grid);
        tvTitle = findViewById(R.id.tv_title);
        tvStatus = findViewById(R.id.tv_status);
        etSearch = findViewById(R.id.et_search);
        rowSearch = findViewById(R.id.row_search);
        etSearch.setHint(searchHint());

        rvCats.setLayoutManager(new LinearLayoutManager(this));
        rvGrid.setLayoutManager(new LinearLayoutManager(this));
        // Sem animador de itens: nada de fade/redesenho da lista inteira.
        rvCats.setItemAnimator(null);
        rvGrid.setItemAnimator(null);

        catAdapter = new CategoryAdapter(new CategoryAdapter.Listener() {
            @Override
            public void onCategoryFocused(int pos, Models.Category c) {
                if (pendingLoad != null) handler.removeCallbacks(pendingLoad);
                pendingLoad = () -> loadCategory(c, false);
                handler.postDelayed(pendingLoad, 280);
            }

            @Override
            public void onCategoryClicked(int pos, Models.Category c) {
                loadCategory(c, true);
            }
        });
        rvCats.setAdapter(catAdapter);

        posterAdapter = new CatalogListAdapter((pos, entry) -> onEntryClicked(entry));
        rvGrid.setAdapter(posterAdapter);
        rvGrid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(RecyclerView rv, int dx, int dy) {
                LinearLayoutManager lm = (LinearLayoutManager) rv.getLayoutManager();
                if (lm == null) return;
                if (lm.findLastVisibleItemPosition() >= posterAdapter.getItemCount() - 15) {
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
            requestGridFocus();
            return true;
        });
        // Do campo de busca, SETA PRA BAIXO cai no primeiro resultado.
        etSearch.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                hideKeyboard();
                requestGridFocus();
                return true;
            }
            return false;
        });

        setupSidebar(sidebarIndex(), R.id.row_search);
        loadCategories();
    }

    // ---------------- categorias ----------------

    private void loadCategories() {
        pb.setVisibility(View.VISIBLE);
        worker.execute(() -> {
            final List<Models.Category> cats = catalog().categories(section());
            handler.post(() -> {
                if (isFinishing()) return;
                pb.setVisibility(View.GONE);
                List<Models.Category> all = new ArrayList<>();
                all.add(new Models.Category(CAT_FAV, "Favoritos"));
                all.addAll(cats);
                catAdapter.setItems(all);
                int initial = 1;
                String want = initialCategoryId();
                if (want != null) {
                    for (int i = 0; i < all.size(); i++) {
                        if (all.get(i).id.equals(want)) {
                            initial = i;
                            break;
                        }
                    }
                }
                if (all.size() > 1) {
                    final int init = initial;
                    catAdapter.setSelected(init);
                    rvCats.post(() -> {
                        RecyclerView.ViewHolder vh =
                                rvCats.findViewHolderForAdapterPosition(init);
                        if (vh != null) vh.itemView.requestFocus();
                    });
                    loadCategory(all.get(init), false);
                } else {
                    showStatus("Nenhuma categoria encontrada.");
                }
            });
        });
    }

    private void loadCategory(final Models.Category c, final boolean focusGrid) {
        if (searching) stopSearch(false);
        currentCatId = c.id;
        tvTitle.setText(c.name);
        for (int i = 0; i < catAdapter.size(); i++) {
            if (catAdapter.get(i).id.equals(c.id)) catAdapter.setSelected(i);
        }
        hideStatus();
        if (CAT_FAV.equals(c.id)) {
            final int seq = ++loadSeq;
            pb.setVisibility(View.VISIBLE);
            worker.execute(() -> {
                final List<PosterEntry> favs = favoriteEntries();
                handler.post(() -> {
                    if (seq != loadSeq || isFinishing()) return;
                    pb.setVisibility(View.GONE);
                    totalCount = favs.size();
                    posterAdapter.setItems(favs);
                    if (favs.isEmpty()) showStatus("Nenhum favorito aqui ainda.");
                    if (focusGrid && !favs.isEmpty()) requestGridFocus();
                });
            });
            return;
        }
        startPagedLoad(focusGrid);
    }

    /** Primeira página da visão atual (categoria ou busca), fora da main thread. */
    private void startPagedLoad(final boolean focusGrid) {
        final int seq = ++loadSeq;
        loadingPage = true;
        pb.setVisibility(View.VISIBLE);
        final boolean isSearch = searching;
        final String catId = currentCatId;
        final String q = currentQuery;
        worker.execute(() -> {
            final int total = isSearch ? fetchSearchCount(q) : fetchCount(catId);
            final List<PosterEntry> page = isSearch
                    ? fetchSearchPage(q, 0, PAGE) : fetchPage(catId, 0, PAGE);
            handler.post(() -> {
                if (seq != loadSeq || isFinishing()) return;
                loadingPage = false;
                pb.setVisibility(View.GONE);
                totalCount = total;
                posterAdapter.setItems(page);
                if (page.isEmpty()) {
                    showStatus(isSearch
                            ? "Nenhum resultado para \"" + q + "\"."
                            : "Nada nesta categoria.");
                } else {
                    hideStatus();
                }
                if (focusGrid && !page.isEmpty()) requestGridFocus();
                else if (pendingGridFocus) tryGridFocus();
            });
        });
    }

    private void appendNextPage() {
        if (loadingPage || searching && currentQuery.length() < 2) return;
        final int shown = posterAdapter.getItemCount();
        if (shown >= totalCount) return;
        final int seq = loadSeq;
        loadingPage = true;
        final boolean isSearch = searching;
        final String catId = currentCatId;
        final String q = currentQuery;
        worker.execute(() -> {
            final List<PosterEntry> page = isSearch
                    ? fetchSearchPage(q, shown, PAGE) : fetchPage(catId, shown, PAGE);
            handler.post(() -> {
                if (seq != loadSeq || isFinishing()) return;
                loadingPage = false;
                posterAdapter.appendItems(page);
            });
        });
    }

    // ---------------- foco no primeiro pôster ----------------

    private void requestGridFocus() {
        pendingGridFocus = true;
        focusAttempts = 0;
        tryGridFocus();
    }

    private void tryGridFocus() {
        if (!pendingGridFocus || isFinishing()) return;
        RecyclerView.ViewHolder vh = rvGrid.findViewHolderForAdapterPosition(0);
        if (vh != null) {
            pendingGridFocus = false;
            vh.itemView.requestFocus();
            return;
        }
        if (++focusAttempts <= 5) {
            rvGrid.postDelayed(this::tryGridFocus, 120);
            rvGrid.requestFocus();
        } else {
            pendingGridFocus = false;
        }
    }

    // ---------------- busca (só cache local) ----------------

    private void startSearch() {
        searching = true;
        ++loadSeq; // invalida cargas de categoria ainda em voo
        currentQuery = "";
        etSearch.setVisibility(View.VISIBLE);
        etSearch.setText("");
        etSearch.requestFocus();
        showKeyboard();
        tvTitle.setText(searchTitle());
        totalCount = 0;
        posterAdapter.setItems(new ArrayList<>());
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
        currentQuery = query;
        if (query.length() < 2) {
            totalCount = 0;
            posterAdapter.setItems(new ArrayList<>());
            hideStatus();
            return;
        }
        startPagedLoad(false);
    }

    private void stopSearch(boolean refocus) {
        searching = false;
        pendingGridFocus = false;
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

    // ---------------- utilidades ----------------

    private void showStatus(String msg) {
        tvStatus.setText(msg);
        tvStatus.setVisibility(View.VISIBLE);
    }

    private void hideStatus() {
        tvStatus.setVisibility(View.GONE);
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
