import com.multitv.player.data.CatalogStore;
import com.multitv.player.data.Models;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Concorrência leitura × sync (1.3) — o cenário da foto do Carlos:
 * categoria com 20.000 itens sendo LIDA (primeira página) enquanto
 * uma sincronização pesada ESCREVE ao fundo (promoção de uma seção
 * de 100.000 itens, que é o momento caro do finishSection).
 *
 * Na 1.2 tudo passava por UM synchronized global e a leitura esperava
 * a promoção inteira: a bolinha girava pra sempre. Aqui a leitura tem
 * que voltar rápido, com dados íntegros (geração velha OU nova, nunca
 * mistura), mesmo com a promoção em andamento.
 *
 * Rode com: java -Xmx96m TestConcurrency
 */
public class TestConcurrency {

    static int passed = 0, failed = 0;

    static void check(String label, Object actual, Object expected) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (ok) { passed++; System.out.println("OK   " + label); }
        else {
            failed++;
            System.out.println("FAIL " + label + " -> esperado [" + expected + "] veio [" + actual + "]");
        }
    }

    static void checkTrue(String label, boolean cond) { check(label, cond, true); }

    static void deleteRec(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRec(k);
        }
        f.delete();
    }

    static void writeLive(CatalogStore store, String run, String tag, int cats, int perCat)
            throws Exception {
        List<String> ids = new ArrayList<>();
        CatalogStore.StageWriter cw = store.openCatsWriter(run, CatalogStore.SEC_LIVE);
        for (int c = 1; c <= cats; c++) {
            ids.add("c" + c);
            cw.addCategory(new Models.Category("c" + c, "Categoria " + c));
        }
        cw.close();
        int seq = 0;
        for (int c = 1; c <= cats; c++) {
            CatalogStore.StageWriter w = store.openCategoryWriter(run, CatalogStore.SEC_LIVE, "c" + c);
            for (int i = 0; i < perCat; i++) {
                seq++;
                w.addLive(new Models.LiveChannel(1_000_000 + seq,
                    "Canal " + tag + " " + seq, "", "c" + c, ""), "c" + c);
            }
            w.close();
        }
        store.finishSection(run, CatalogStore.SEC_LIVE, ids);
    }

    public static void main(String[] args) throws Exception {
        File dir = new File("/tmp/testconc");
        deleteRec(dir);
        dir.mkdirs();

        // Geração 1: categoria c1 com 20.000 canais "v1".
        CatalogStore store = new CatalogStore(new File(dir, "catalog"));
        store.bindAccount("http://servidor|usuario");
        String run1 = store.beginRun();
        writeLive(store, run1, "v1", 1, 20_000);
        store.finishRun(run1);
        check("geração 1 pronta", store.count(CatalogStore.SEC_LIVE, "c1"), 20_000);

        // Escritor: promove uma geração ENORME (5 × 20.000 = 100.000)
        // — o finishSection dela é o trabalho pesado de fundo.
        final AtomicBoolean promoting = new AtomicBoolean(false);
        final AtomicReference<Throwable> writerError = new AtomicReference<>();
        Thread writer = new Thread(() -> {
            try {
                String run2 = store.beginRun();
                promoting.set(true);
                writeLive(store, run2, "v2", 5, 20_000);
                store.finishRun(run2);
                promoting.set(false);
            } catch (Throwable t) {
                writerError.set(t);
                promoting.set(false);
            }
        }, "sync-fundo");
        writer.setPriority(Thread.MIN_PRIORITY + 1);

        // Leitor: primeira página da categoria de 20 mil, sem parar,
        // durante TODA a escrita — como o usuário clicando na categoria
        // com a sync rodando atrás.
        long worstMs = 0;
        int reads = 0, readsDuringPromotion = 0;
        boolean integrityOk = true;
        writer.start();
        while (writer.isAlive()) {
            boolean during = promoting.get();
            long t0 = System.nanoTime();
            int count = store.count(CatalogStore.SEC_LIVE, "c1");
            List<Models.LiveChannel> page = store.livePage("c1", 0, 60);
            long took = (System.nanoTime() - t0) / 1_000_000;
            if (took > worstMs) worstMs = took;
            reads++;
            if (during) readsDuringPromotion++;
            // Integridade: página cheia, contagem coerente com a
            // geração (20.000 na v1; 20.000 na v2 também — a c1 tem
            // 20 mil nas duas) e nomes todos da MESMA geração.
            if (page.size() != 60 || count != 20_000) integrityOk = false;
            String tag = page.get(0).name.split(" ")[1];
            for (Models.LiveChannel ch : page) {
                if (!ch.name.startsWith("Canal " + tag + " ")) { integrityOk = false; break; }
            }
        }
        writer.join();
        check("escritor sem erro", writerError.get(), null);
        checkTrue("leituras aconteceram", reads > 0);
        checkTrue("leituras DURANTE a promoção pesada", readsDuringPromotion > 0);
        checkTrue("páginas sempre íntegras (uma geração só)", integrityOk);
        System.out.println("LEITURAS durante a sync: " + reads + " (delas "
            + readsDuringPromotion + " com a promoção em andamento)");
        System.out.println("PIOR tempo de primeira página com sync escrevendo: " + worstMs + " ms");
        checkTrue("pior primeira página abaixo de 3s mesmo com sync", worstMs < 3000);

        // Depois da promoção: geração nova visível e completa.
        check("geração 2 visível", store.livePage("c1", 0, 1).get(0).name.startsWith("Canal v2"), true);
        check("total da geração 2", store.totalCount(CatalogStore.SEC_LIVE), 100_000);

        System.out.println("\nTestConcurrency: " + passed + " ok, " + failed + " falhas");
        if (failed > 0) System.exit(1);
    }
}
