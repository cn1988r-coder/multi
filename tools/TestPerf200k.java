import com.multitv.player.data.CatalogStore;
import com.multitv.player.data.Models;
import com.multitv.player.data.QualityGrouper;
import com.multitv.player.data.ResumeStore;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Desempenho com catálogo GIGANTE (1.3): 200.000 itens
 * (60 mil canais / 90 mil filmes / 50 mil séries, uma categoria de
 * canais com 20.000), rodando com heap limitado (-Xmx96m, como o
 * stick fraco). Mede: ingestão (gravação + índice), abertura lógica
 * da Início, primeira página de cada tela, busca, "todos os canais"
 * agrupado e o pico de memória observado.
 *
 * Rode com: java -Xmx96m TestPerf200k
 */
public class TestPerf200k {

    static int passed = 0, failed = 0;
    static long peakUsedMb = 0;

    static void check(String label, Object actual, Object expected) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (ok) { passed++; System.out.println("OK   " + label); }
        else {
            failed++;
            System.out.println("FAIL " + label + " -> esperado [" + expected + "] veio [" + actual + "]");
        }
    }

    static void checkTrue(String label, boolean cond) { check(label, cond, true); }

    static long ms(long t0) { return (System.nanoTime() - t0) / 1_000_000; }

    static void sampleMem(String phase) {
        Runtime rt = Runtime.getRuntime();
        long used = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
        if (used > peakUsedMb) peakUsedMb = used;
        System.out.println("MEM  " + phase + ": " + used + " MB usados (pico " + peakUsedMb + ")");
    }

    static void deleteRec(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRec(k);
        }
        f.delete();
    }

    public static void main(String[] args) throws Exception {
        File dir = new File("/tmp/testperf200k");
        deleteRec(dir);
        dir.mkdirs();

        CatalogStore store = new CatalogStore(new File(dir, "catalog"));
        store.bindAccount("http://servidor|usuario");
        String run = store.beginRun();

        // ---------- ingestão: 200.000 itens ----------
        long t0 = System.nanoTime();
        int live = writeSection(store, run, CatalogStore.SEC_LIVE,
            new int[]{20_000, 20_000, 20_000}, "L");
        int vod = writeSection(store, run, CatalogStore.SEC_VOD,
            new int[]{10_000, 10_000, 10_000, 10_000, 10_000, 10_000, 10_000, 10_000, 10_000}, "V");
        int series = writeSection(store, run, CatalogStore.SEC_SERIES,
            new int[]{10_000, 10_000, 10_000, 10_000, 10_000}, "S");
        store.finishRun(run);
        long ingestMs = ms(t0);
        check("canais gravados", live, 60_000);
        check("filmes gravados", vod, 90_000);
        check("séries gravadas", series, 50_000);
        System.out.println("INGESTÃO (gravação + índice de 200.000 itens): " + ingestMs + " ms");
        sampleMem("após ingestão");

        // ---------- loja fria (processo novo): abertura lógica da Início ----------
        CatalogStore s2 = new CatalogStore(new File(dir, "catalog"));
        s2.bindAccount("http://servidor|usuario");

        ResumeStore resume = new ResumeStore(new File(dir, "resume.dat"));
        for (int i = 0; i < 30; i++) {
            resume.put(new Models.ResumeEntry("movie:" + i, "movie", i, "Filme " + i, "",
                "http://x/" + i + ".mp4", "movie", i, "mp4", 60_000, 120_000, 1000 + i));
        }

        t0 = System.nanoTime();
        List<Models.Category> homeCats = s2.categories(CatalogStore.SEC_VOD);
        List<Models.VodItem> featured = s2.featuredVod(6);
        List<Models.ResumeEntry> cont = resume.list();
        long aberturaMs = ms(t0);
        check("categorias de filmes na Início", homeCats.size(), 9);
        check("destaques com pôster", featured.size(), 6);
        check("continuar assistindo (teto de 20 do ResumeStore)", cont.size(), 20);
        System.out.println("ABERTURA (dados da Início prontos, loja fria): " + aberturaMs + " ms");
        checkTrue("abertura lógica abaixo de 2s", aberturaMs < 2000);
        sampleMem("após abertura");

        // ---------- primeira página de cada tela ----------
        t0 = System.nanoTime();
        List<Models.LiveChannel> pageLive = s2.livePage("L1", 0, 60);
        long pageLiveMs = ms(t0);
        check("página de canais (categoria de 20 mil)", pageLive.size(), 60);
        System.out.println("PÁGINA Canais (1ª, categoria 20.000): " + pageLiveMs + " ms");

        t0 = System.nanoTime();
        List<Models.VodItem> pageVod = s2.vodPage("V5", 0, 60);
        long pageVodMs = ms(t0);
        check("página de filmes", pageVod.size(), 60);
        System.out.println("PÁGINA Filmes (1ª): " + pageVodMs + " ms");

        t0 = System.nanoTime();
        List<Models.SeriesItem> pageSeries = s2.seriesPage("S3", 0, 60);
        long pageSeriesMs = ms(t0);
        check("página de séries", pageSeries.size(), 60);
        System.out.println("PÁGINA Séries (1ª): " + pageSeriesMs + " ms");

        checkTrue("primeira página de canais abaixo de 2s", pageLiveMs < 2000);
        checkTrue("primeira página de filmes abaixo de 2s", pageVodMs < 2000);
        checkTrue("primeira página de séries abaixo de 2s", pageSeriesMs < 2000);

        t0 = System.nanoTime();
        int countBig = s2.count(CatalogStore.SEC_LIVE, "L1");
        long countMs = ms(t0);
        check("contagem da categoria de 20 mil", countBig, 20_000);
        System.out.println("CONTAGEM categoria 20.000: " + countMs + " ms");

        // ---------- busca (pior caso: termo que não existe = scan cheio) ----------
        t0 = System.nanoTime();
        int none = s2.searchCount(CatalogStore.SEC_VOD, "zzzzinexistente");
        long searchMs = ms(t0);
        check("busca sem resultado", none, 0);
        System.out.println("BUSCA filmes (scan cheio, 90 mil, sem match): " + searchMs + " ms");
        checkTrue("busca de pior caso abaixo de 5s", searchMs < 5000);

        t0 = System.nanoTime();
        List<Models.VodItem> found = s2.searchVodPage("filme v5 49999", 0, 60);
        long searchHitMs = ms(t0);
        check("busca com 1 resultado acha a página", found.size(), 1);
        System.out.println("BUSCA filmes (com match): " + searchHitMs + " ms");

        // ---------- "todos os canais" + agrupamento (painel/player) ----------
        t0 = System.nanoTime();
        List<Models.LiveChannel> all = s2.liveAll(null);
        List<Models.ChannelGroup> groups = QualityGrouper.group(all);
        long allMs = ms(t0);
        check("todos os canais", all.size(), 60_000);
        checkTrue("grupos montados", groups.size() > 0);
        System.out.println("TODOS OS CANAIS + AGRUPAR (60 mil): " + allMs + " ms");
        sampleMem("após todos+agrupar");
        all = null;
        groups = null;

        // ---------- byId no meio do catálogo ----------
        t0 = System.nanoTime();
        Models.VodItem byId = null;
        for (int i = 0; i < 100; i++) byId = s2.vodById(2_045_000);
        long byIdMs = ms(t0);
        checkTrue("byId encontra o filme", byId != null);
        System.out.println("BYID x100 (filme no meio dos 90 mil): " + byIdMs + " ms");

        System.out.println("PICO DE MEMÓRIA OBSERVADO: " + peakUsedMb + " MB (heap -Xmx96m)");
        checkTrue("pico de memória dentro do heap limitado", peakUsedMb <= 96);

        System.out.println("\nTestPerf200k: " + passed + " ok, " + failed + " falhas");
        if (failed > 0) System.exit(1);
    }

    /** Grava uma seção inteira com categorias dos tamanhos dados. */
    static int writeSection(CatalogStore store, String run, String section,
                            int[] sizes, String prefix) throws Exception {
        List<String> catIds = new ArrayList<>();
        CatalogStore.StageWriter cw = store.openCatsWriter(run, section);
        for (int c = 0; c < sizes.length; c++) {
            String id = prefix + (c + 1);
            catIds.add(id);
            cw.addCategory(new Models.Category(id, "Categoria " + id));
        }
        cw.close();
        int total = 0;
        int seq = 0;
        for (int c = 0; c < sizes.length; c++) {
            String catId = catIds.get(c);
            CatalogStore.StageWriter w = store.openCategoryWriter(run, section, catId);
            for (int i = 0; i < sizes[c]; i++) {
                seq++;
                int id = baseOf(section) + seq;
                switch (section) {
                    case CatalogStore.SEC_LIVE:
                        w.addLive(new Models.LiveChannel(id,
                            "Canal " + prefix + (c + 1) + " " + seq,
                            "http://img/" + id + ".png", catId, ""), catId);
                        break;
                    case CatalogStore.SEC_VOD:
                        w.addVod(new Models.VodItem(id,
                            "Filme " + prefix + (c + 1) + " " + seq,
                            "http://img/" + id + ".png", catId, "mp4",
                            String.valueOf(5.0 + (seq % 50) / 10.0), "2024"), catId);
                        break;
                    default:
                        w.addSeries(new Models.SeriesItem(id,
                            "Serie " + prefix + (c + 1) + " " + seq,
                            "http://img/" + id + ".png", catId, "8.0", "2024", ""), catId);
                        break;
                }
                total++;
            }
            w.close();
        }
        store.finishSection(run, section, catIds);
        return total;
    }

    static int baseOf(String section) {
        switch (section) {
            case CatalogStore.SEC_LIVE: return 1_000_000;
            case CatalogStore.SEC_VOD: return 2_000_000;
            default: return 3_000_000;
        }
    }
}
