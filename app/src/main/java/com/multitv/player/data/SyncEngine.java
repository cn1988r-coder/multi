package com.multitv.player.data;

import android.os.Handler;
import android.os.Looper;

import java.io.InputStream;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Sincronização completa do catálogo: categorias + canais + filmes + séries,
 * UMA vez, gravada no CatalogStore. Depois as telas leem só do disco.
 *
 * - Roda numa thread única serializada (nunca duas syncs ao mesmo tempo).
 * - Busca as categorias de cada seção em paralelo (máx. 2 conexões) e
 *   TODAS as chamadas passam pelo freio do RateLimiter: se o servidor
 *   responder 429, a sync espera (backoff) e continua sozinha — o
 *   ouvinte é avisado pelo onWaiting pra tela mostrar a pausa.
 * - Se cair no meio, a próxima tentativa RETOMA do ponto (categorias já
 *   baixadas têm marcador no CatalogStore; nada duplica).
 * - Callbacks de progresso/ fim são entregues na thread principal.
 */
public final class SyncEngine {

    public interface Listener {
        /** sectionLabel legível; catsDone/catsTotal da seção atual; itemsDone acumulado. */
        void onProgress(String sectionLabel, int catsDone, int catsTotal, int itemsDone);

        void onFinished(boolean ok, String error);

        /** O servidor pediu uma pausa (HTTP 429): a sync está aguardando e continua sozinha. */
        default void onWaiting(String message) {
        }
    }

    private static final ExecutorService RUNNER = Executors.newSingleThreadExecutor();
    private static final List<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile boolean running = false;

    private SyncEngine() {
    }

    public static boolean isRunning() {
        return running;
    }

    public static void addListener(Listener l) {
        if (l != null && !LISTENERS.contains(l)) LISTENERS.add(l);
    }

    public static void removeListener(Listener l) {
        LISTENERS.remove(l);
    }

    /** Dispara a sincronização (se já houver uma rodando, não faz nada). */
    public static void start(final XtreamApi api, final CatalogStore store) {
        if (api == null || store == null || running) return;
        running = true;
        RUNNER.execute(() -> {
            boolean ok = false;
            String error = null;
            try {
                runSync(api, store);
                ok = true;
            } catch (Throwable e) {
                // Throwable (não só Exception): nem um Error de fundo
                // (ex.: OutOfMemory num catálogo gigante) pode matar
                // o processo — a sync falha, o app fica de pé.
                error = friendly(e);
            } finally {
                running = false;
            }
            final boolean fok = ok;
            final String ferr = error;
            MAIN.post(() -> {
                for (Listener l : LISTENERS) {
                    try {
                        l.onFinished(fok, ferr);
                    } catch (Exception ignored) {
                    }
                }
            });
        });
    }

    /** Refresh silencioso: só sincroniza se o cache estiver velho (>12h). */
    public static void refreshIfStale(XtreamApi api, CatalogStore store) {
        if (api == null || store == null || running) return;
        if (store.isStale()) start(api, store);
    }

    // ------------------------------------------------------------ núcleo

    private static void runSync(XtreamApi api, CatalogStore store) throws Exception {
        // A sync é a tarefa MENOS urgente do aparelho: prioridade
        // mínima e respiros entre seções — a navegação do usuário
        // (que roda nas telas) sempre passa na frente.
        Thread.currentThread().setPriority(Thread.MIN_PRIORITY + 1);
        // Durante a sync, toda espera por 429 vira estado visível na tela.
        api.setRateLimitListener(waitMs ->
                fireWaiting("O servidor pediu uma pausa, aguardando…"));
        try {
            Models.AuthInfo info = authenticate(api);
            DataCache.get().setAuth(info);

            String run = store.beginRun();
            syncSection(api, store, run, CatalogStore.SEC_LIVE,
                    "Canais de TV", "get_live_categories", "get_live_streams");
            breathe();
            syncSection(api, store, run, CatalogStore.SEC_VOD,
                    "Filmes", "get_vod_categories", "get_vod_streams");
            breathe();
            syncSection(api, store, run, CatalogStore.SEC_SERIES,
                    "Séries", "get_series_categories", "get_series");
            store.finishRun(run);
            DataCache.get().clearCatalogCaches();
            // Índices da geração nova prontos em fundo: a próxima
            // navegação não paga a montagem na hora do toque.
            store.warmUp();
        } finally {
            api.setRateLimitListener(null);
        }
    }

    /** Respiro entre seções: devolve CPU/E/S pra navegação. */
    private static void breathe() {
        try { Thread.sleep(120); } catch (InterruptedException ignored) { }
    }

    private static void syncSection(final XtreamApi api, final CatalogStore store,
                                    final String run, final String section, final String label,
                                    final String catsAction, final String streamsAction)
            throws Exception {
        if (store.isSectionDone(run, section)) {
            fireProgress(label, 1, 1, 0);
            return;
        }

        // Categorias da seção (resposta pequena; vai direto).
        final List<Models.Category> cats;
        try (InputStream in = api.openApiStream("action=" + catsAction)) {
            cats = SyncIngest.parseCategories(in);
        }
        CatalogStore.StageWriter cw = store.openCatsWriter(run, section);
        try {
            for (Models.Category c : cats) cw.addCategory(c);
        } finally {
            cw.close();
        }

        final List<String> orderedIds = new ArrayList<>();
        for (Models.Category c : cats) orderedIds.add(c.id);

        final AtomicInteger catsDone = new AtomicInteger(0);
        final AtomicInteger itemsDone = new AtomicInteger(0);
        final AtomicReference<Exception> failure = new AtomicReference<>();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (final Models.Category cat : cats) {
                if (store.isCategoryDone(run, section, cat.id)) {
                    catsDone.incrementAndGet();
                    continue;
                }
                pool.execute(() -> {
                    // Fundo de verdade: prioridade baixa + um respiro
                    // curto antes de cada categoria, pra rajada de
                    // buscas nunca atropelar a navegação.
                    Thread.currentThread().setPriority(Thread.MIN_PRIORITY + 1);
                    java.util.concurrent.locks.LockSupport.parkNanos(25_000_000L);
                    CatalogStore.StageWriter w = null;
                    try {
                        String params = "action=" + streamsAction
                                + "&category_id=" + URLEncoder.encode(cat.id, "UTF-8");
                        try (InputStream in = api.openApiStream(params)) {
                            w = store.openCategoryWriter(run, section, cat.id);
                            SyncIngest.Progress prog = n -> {
                                itemsDone.addAndGet(n);
                                fireProgress(label, catsDone.get(), cats.size(), itemsDone.get());
                            };
                            switch (section) {
                                case CatalogStore.SEC_LIVE:
                                    SyncIngest.ingestLive(in, w, cat.id, prog);
                                    break;
                                case CatalogStore.SEC_VOD:
                                    SyncIngest.ingestVod(in, w, cat.id, prog);
                                    break;
                                default:
                                    SyncIngest.ingestSeries(in, w, cat.id, prog);
                                    break;
                            }
                        }
                        w.close();
                        w = null;
                    } catch (Throwable e) {
                        if (w != null) w.abort();
                        failure.compareAndSet(null,
                                e instanceof Exception ? (Exception) e : new Exception(e));
                    } finally {
                        catsDone.incrementAndGet();
                        fireProgress(label, catsDone.get(), cats.size(), itemsDone.get());
                    }
                });
            }
        } finally {
            pool.shutdown();
            pool.awaitTermination(30, TimeUnit.MINUTES);
        }
        if (failure.get() != null) throw failure.get();

        store.finishSection(run, section, orderedIds);
        fireProgress(label, cats.size(), cats.size(), itemsDone.get());
    }

    private static Models.AuthInfo authenticate(XtreamApi api) throws Exception {
        final CountDownLatch latch = new CountDownLatch(1);
        final Models.AuthInfo[] box = new Models.AuthInfo[1];
        final String[] err = new String[1];
        api.authenticate(new XtreamApi.Callback<Models.AuthInfo>() {
            @Override
            public void onOk(Models.AuthInfo v) {
                box[0] = v;
                latch.countDown();
            }

            @Override
            public void onError(String m) {
                err[0] = m;
                latch.countDown();
            }
        });
        if (!latch.await(45, TimeUnit.SECONDS)) {
            throw new Exception("Tempo esgotado ao falar com o servidor.");
        }
        if (err[0] != null) throw new Exception(err[0]);
        if (box[0] == null || !box[0].authOk) {
            throw new Exception("Usuário ou senha não conferem neste servidor.");
        }
        return box[0];
    }

    private static void fireWaiting(final String message) {
        MAIN.post(() -> {
            for (Listener l : LISTENERS) {
                try {
                    l.onWaiting(message);
                } catch (Exception ignored) {
                }
            }
        });
    }

    private static void fireProgress(final String label, final int done,
                                     final int total, final int items) {
        MAIN.post(() -> {
            for (Listener l : LISTENERS) {
                try {
                    l.onProgress(label, done, total, items);
                } catch (Exception ignored) {
                }
            }
        });
    }

    private static String friendly(Throwable e) {
        String m = e.getMessage();
        if (e instanceof RateLimitedException || (m != null && m.contains("429"))) {
            return "O servidor está limitando os pedidos agora. "
                + "Aguarde um pouco e tente de novo — o que já baixou fica guardado.";
        }
        if (m != null && !m.trim().isEmpty()) {
            if (m.startsWith("HTTP")) return "O servidor respondeu " + m + ".";
            return m;
        }
        return "Não foi possível sincronizar. Confira a conexão e tente de novo.";
    }
}
