import com.multitv.player.data.CatalogStore;
import com.multitv.player.data.JsonPull;
import com.multitv.player.data.Models;
import com.multitv.player.data.QualityGrouper;
import com.multitv.player.data.SyncIngest;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Harness JVM do catálogo local 1.1: JsonPull + CatalogStore +
 * SyncIngest com um catálogo sintético de ~60.000 itens.
 * Mede parse+gravação, montagem do índice, consultas por categoria,
 * busca e retomada de sincronização interrompida.
 */
public class TestCatalog {

    static int passed = 0, failed = 0;

    static void check(String label, Object actual, Object expected) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (ok) { passed++; System.out.println("OK   " + label); }
        else {
            failed++;
            System.out.println("FAIL " + label + " -> esperado [" + expected + "] veio [" + actual + "]");
        }
    }

    static void checkTrue(String label, boolean cond) {
        check(label, cond, true);
    }

    static long ms(long t0) { return (System.nanoTime() - t0) / 1_000_000; }

    public static void main(String[] args) throws Exception {
        jsonPullTests();

        File dir = new File("/tmp/testcatalog");
        deleteRec(dir);
        dir.mkdirs();
        File fix = new File("/tmp/fixture");
        deleteRec(fix);
        fix.mkdirs();

        // ---------- gera o fixture: 11.880 canais + 24.000 filmes + 24.000 séries ----------
        long t0 = System.nanoTime();
        List<String> liveCats = genLive(fix);
        List<String> vodCats = genVod(fix);
        List<String> seriesCats = genSeries(fix);
        System.out.println("fixture gerado em " + ms(t0) + " ms");

        // ---------- sincronização completa (parse + gravação) ----------
        CatalogStore store = new CatalogStore(new File(dir, "catalog"));
        store.bindAccount("http://servidor|usuario");
        String run = store.beginRun();

        t0 = System.nanoTime();
        int liveN = syncSection(store, run, CatalogStore.SEC_LIVE, fix, liveCats);
        int vodN = syncSection(store, run, CatalogStore.SEC_VOD, fix, vodCats);
        int seriesN = syncSection(store, run, CatalogStore.SEC_SERIES, fix, seriesCats);
        store.finishRun(run);
        long syncMs = ms(t0);
        check("canais gravados", liveN, 11880);
        check("filmes gravados", vodN, 24000);
        check("séries gravadas", seriesN, 24000);
        System.out.println("SYNC TOTAL (parse+gravação de " + (liveN + vodN + seriesN)
            + " itens): " + syncMs + " ms");

        // ---------- instância nova: índice + consultas ----------
        CatalogStore s2 = new CatalogStore(new File(dir, "catalog"));
        s2.bindAccount("http://servidor|usuario");
        checkTrue("hasData após sync", s2.hasData());
        checkTrue("não está velho logo após sync", !s2.isStale());

        t0 = System.nanoTime();
        int totalLive = s2.totalCount(CatalogStore.SEC_LIVE);
        long idxMs = ms(t0);
        check("total canais via índice", totalLive, 11880);
        System.out.println("ÍNDICE (montagem completa, 3 seções): " + idxMs + " ms");
        check("total filmes", s2.totalCount(CatalogStore.SEC_VOD), 24000);
        check("total séries", s2.totalCount(CatalogStore.SEC_SERIES), 24000);
        check("categorias de filmes", s2.categories(CatalogStore.SEC_VOD).size(), 80);
        check("categorias de canais", s2.categories(CatalogStore.SEC_LIVE).size(), 120);

        t0 = System.nanoTime();
        List<Models.LiveChannel> pageLive = s2.livePage("L37", 0, 60);
        long pageLiveMs = ms(t0);
        check("página de canais da categoria L37", pageLive.size(), 60);
        check("count categoria L37", s2.count(CatalogStore.SEC_LIVE, "L37"), 99);
        System.out.println("CONSULTA categoria (página de 60): " + pageLiveMs + " ms");

        t0 = System.nanoTime();
        List<Models.VodItem> pageVod = s2.vodPage("V10", 120, 60);
        long pageVodMs = ms(t0);
        check("página 3 de filmes da categoria V10", pageVod.size(), 60);
        check("filme certo na página", pageVod.get(0).name, "Filme " + pad((10 - 1) * 300 + 120 + 1));
        System.out.println("CONSULTA filmes (página no meio da categoria): " + pageVodMs + " ms");

        // ---------- busca ----------
        t0 = System.nanoTime();
        int foundSeries = s2.searchCount(CatalogStore.SEC_SERIES, "serie 19999");
        long searchMs = ms(t0);
        check("busca 'serie 19999' (sem acento acha 'Série')", foundSeries, 1);
        List<Models.SeriesItem> sp = s2.searchSeriesPage("serie 19999", 0, 60);
        check("página da busca de séries", sp.size(), 1);
        check("série achada", sp.get(0).name, "Série 19999");
        System.out.println("BUSCA em 24.000 séries: " + searchMs + " ms");

        t0 = System.nanoTime();
        check("busca 'filme 01234'", s2.searchCount(CatalogStore.SEC_VOD, "filme 01234"), 1);
        check("busca de canais 'canal 7-03' acha as 3 qualidades",
            s2.searchLiveAll("canal 7-03").size(), 3);
        System.out.println("BUSCA filmes + canais: " + ms(t0) + " ms");

        // ---------- por id / destaques ----------
        Models.VodItem byId = s2.vodById(500001);
        checkTrue("vodById existente", byId != null);
        check("vodById nome", byId == null ? null : byId.name, "Filme 00001");
        check("vodById inexistente", s2.vodById(999999999), null);
        List<Models.VodItem> top = s2.featuredVod(6);
        check("destaques retornam 6", top.size(), 6);
        boolean desc = true;
        for (int i = 1; i < top.size(); i++) {
            if (Double.parseDouble(top.get(i).rating) > Double.parseDouble(top.get(i - 1).rating)) desc = false;
        }
        checkTrue("destaques em ordem de nota desc", desc);

        // ---------- agrupador multi-rate em escala ----------
        t0 = System.nanoTime();
        List<Models.LiveChannel> all = s2.liveAll(null);
        List<Models.ChannelGroup> groups = QualityGrouper.group(all);
        long groupMs = ms(t0);
        check("grupos multi-rate de 11.880 canais", groups.size(), 3960);
        check("variantes por grupo", groups.get(0).variants.size(), 3);
        check("padrão do grupo é HD",
            QualityGrouper.parse(groups.get(0).defaultChannel().name).quality, "HD");
        System.out.println("AGRUPAMENTO de " + all.size() + " canais: " + groupMs + " ms");

        // ---------- retomada de sync interrompida ----------
        CatalogStore s3 = new CatalogStore(new File(dir, "catalog"));
        s3.bindAccount("http://servidor|usuario");
        String run2 = s3.beginRun();
        writeCatsPart(s3, run2, CatalogStore.SEC_LIVE, fix, liveCats);
        for (int i = 0; i < 10; i++) {
            ingestCat(s3, run2, CatalogStore.SEC_LIVE, fix, liveCats.get(i));
        }
        // "crash": nova instância, mesmo diretório
        CatalogStore s4 = new CatalogStore(new File(dir, "catalog"));
        s4.bindAccount("http://servidor|usuario");
        String run2b = s4.beginRun();
        check("run retomado é o mesmo", run2b, run2);
        checkTrue("categoria 1 marcada pronta", s4.isCategoryDone(run2b, "live", liveCats.get(0)));
        checkTrue("categoria 50 ainda pendente", !s4.isCategoryDone(run2b, "live", liveCats.get(49)));
        for (int i = 10; i < liveCats.size(); i++) {
            ingestCat(s4, run2b, CatalogStore.SEC_LIVE, fix, liveCats.get(i));
        }
        s4.finishSection(run2b, CatalogStore.SEC_LIVE, liveCats);
        s4.finishRun(run2b);
        CatalogStore s5 = new CatalogStore(new File(dir, "catalog"));
        s5.bindAccount("http://servidor|usuario");
        check("sem duplicar após retomada", s5.totalCount(CatalogStore.SEC_LIVE), 11880);
        check("categoria após retomada", s5.count(CatalogStore.SEC_LIVE, "L37"), 99);

        // ---------- troca de conta apaga ----------
        s5.bindAccount("http://outro|conta");
        checkTrue("troca de conta apaga o catálogo", !s5.hasData());

        System.out.println();
        System.out.println("PASSOU: " + passed + "  FALHOU: " + failed);
        if (failed > 0) System.exit(1);
    }

    // ================= fixture =================

    static String pad(int n) { return String.format("%05d", n); }

    static List<String> genLive(File fix) throws IOException {
        List<String> cats = new ArrayList<>();
        int id = 100000;
        StringBuilder cb = new StringBuilder("[");
        for (int c = 1; c <= 120; c++) {
            String catId = "L" + c;
            cats.add(catId);
            if (c > 1) cb.append(',');
            cb.append("{\"category_id\":\"").append(catId)
              .append("\",\"category_name\":\"Canais ").append(c).append("\"}");
            StringBuilder sb = new StringBuilder("[");
            for (int base = 1; base <= 33; base++) {
                for (String q : new String[]{"HD", "SD", "FHD"}) {
                    if (sb.length() > 1) sb.append(',');
                    id++;
                    sb.append("{\"stream_id\":").append(id)
                      .append(",\"name\":\"Canal ").append(c).append('-')
                      .append(String.format("%02d", base))
                      .append(' ').append(q).append("\"")
                      .append(",\"stream_icon\":\"http://img/").append(id).append(".png\"")
                      .append(",\"category_id\":\"").append(catId).append("\"")
                      .append(",\"epg_channel_id\":\"epg").append(id).append("\"}");
                }
            }
            sb.append(']');
            write(new File(fix, "live_" + catId + ".json"), sb.toString());
        }
        cb.append(']');
        write(new File(fix, "live_cats.json"), cb.toString());
        return cats;
    }

    static List<String> genVod(File fix) throws IOException {
        List<String> cats = new ArrayList<>();
        int id = 500000;
        int n = 0;
        StringBuilder cb = new StringBuilder("[");
        for (int c = 1; c <= 80; c++) {
            String catId = "V" + c;
            cats.add(catId);
            if (c > 1) cb.append(',');
            cb.append("{\"category_id\":\"").append(catId)
              .append("\",\"category_name\":\"Filmes ").append(c).append("\"}");
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < 300; i++) {
                if (i > 0) sb.append(',');
                id++;
                n++;
                double rating = ((n * 37) % 100) / 10.0;
                sb.append("{\"stream_id\":").append(id)
                  .append(",\"name\":\"Filme ").append(pad(n)).append("\"")
                  .append(",\"stream_icon\":\"http://img/f").append(id).append(".jpg\"")
                  .append(",\"category_id\":\"").append(catId).append("\"")
                  .append(",\"container_extension\":\"mp4\"")
                  .append(",\"rating\":\"").append(rating).append("\"}");
            }
            sb.append(']');
            write(new File(fix, "vod_" + catId + ".json"), sb.toString());
        }
        cb.append(']');
        write(new File(fix, "vod_cats.json"), cb.toString());
        return cats;
    }

    static List<String> genSeries(File fix) throws IOException {
        List<String> cats = new ArrayList<>();
        int id = 900000;
        int n = 0;
        StringBuilder cb = new StringBuilder("[");
        for (int c = 1; c <= 60; c++) {
            String catId = "S" + c;
            cats.add(catId);
            if (c > 1) cb.append(',');
            cb.append("{\"category_id\":\"").append(catId)
              .append("\",\"category_name\":\"Séries ").append(c).append("\"}");
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < 400; i++) {
                if (i > 0) sb.append(',');
                id++;
                n++;
                sb.append("{\"series_id\":").append(id)
                  .append(",\"name\":\"Série ").append(pad(n)).append("\"")
                  .append(",\"cover\":\"http://img/s").append(id).append(".jpg\"")
                  .append(",\"category_id\":\"").append(catId).append("\"")
                  .append(",\"rating\":\"8.5\",\"releaseDate\":\"2021-05-01\"")
                  .append(",\"plot\":\"Sinopse da série ").append(n).append(".\"}");
            }
            sb.append(']');
            write(new File(fix, "series_" + catId + ".json"), sb.toString());
        }
        cb.append(']');
        write(new File(fix, "series_cats.json"), cb.toString());
        return cats;
    }

    // ================= sync helpers (mesmo caminho do SyncEngine) =================

    static int syncSection(CatalogStore store, String run, String section,
                           File fix, List<String> cats) throws IOException {
        writeCatsPart(store, run, section, fix, cats);
        int total = 0;
        for (String catId : cats) total += ingestCat(store, run, section, fix, catId);
        store.finishSection(run, section, cats);
        return total;
    }

    static void writeCatsPart(CatalogStore store, String run, String section,
                              File fix, List<String> catIds) throws IOException {
        List<Models.Category> cats;
        try (InputStream in = new FileInputStream(new File(fix, section + "_cats.json"))) {
            cats = SyncIngest.parseCategories(in);
        }
        CatalogStore.StageWriter w = store.openCatsWriter(run, section);
        for (Models.Category c : cats) w.addCategory(c);
        w.close();
    }

    static int ingestCat(CatalogStore store, String run, String section,
                         File fix, String catId) throws IOException {
        CatalogStore.StageWriter w = store.openCategoryWriter(run, section, catId);
        int n;
        try (InputStream in = new FileInputStream(new File(fix, section + "_" + catId + ".json"))) {
            switch (section) {
                case CatalogStore.SEC_LIVE:
                    n = SyncIngest.ingestLive(in, w, catId, null);
                    break;
                case CatalogStore.SEC_VOD:
                    n = SyncIngest.ingestVod(in, w, catId, null);
                    break;
                default:
                    n = SyncIngest.ingestSeries(in, w, catId, null);
                    break;
            }
        } catch (IOException e) {
            w.abort();
            throw e;
        }
        w.close();
        return n;
    }

    // ================= JsonPull =================

    static void jsonPullTests() throws IOException {
        String json = "[{\"stream_id\":12345,\"name\":\"A\\u00e7\\u00e3o \\\"X\\\" \\\\ fim\","
            + "\"rating\":8.5,\"ok\":true,\"nada\":null,"
            + "\"info\":{\"aninhado\":[1,2,{\"z\":\"}\"}]},\"lista\":[\"a\",\"b\"]},"
            + "{\"stream_id\":\"678\",\"name\":\"Segundo\"}]";
        JsonPull p = new JsonPull(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
        p.beginArray();
        checkTrue("jsonpull tem primeiro", p.hasNext());
        Map<String, String> m1 = p.nextObject();
        check("jsonpull número vira texto", m1.get("stream_id"), "12345");
        check("jsonpull escapes/unicode", m1.get("name"), "Ação \"X\" \\ fim");
        check("jsonpull decimal", m1.get("rating"), "8.5");
        check("jsonpull boolean", m1.get("ok"), "true");
        check("jsonpull null vira vazio", m1.get("nada"), "");
        check("jsonpull objeto aninhado pulado", m1.get("info"), "");
        check("jsonpull array aninhado pulado", m1.get("lista"), "");
        checkTrue("jsonpull tem segundo", p.hasNext());
        Map<String, String> m2 = p.nextObject();
        check("jsonpull id como string", m2.get("stream_id"), "678");
        checkTrue("jsonpull fim do array", !p.hasNext());
        p.close();

        JsonPull empty = new JsonPull(new ByteArrayInputStream("[]".getBytes(StandardCharsets.UTF_8)));
        empty.beginArray();
        checkTrue("jsonpull array vazio", !empty.hasNext());
        empty.close();

        boolean threw = false;
        try {
            JsonPull bad = new JsonPull(new ByteArrayInputStream("[{\"a\":1}".getBytes(StandardCharsets.UTF_8)));
            bad.beginArray();
            bad.hasNext();
            bad.nextObject();
            bad.hasNext();
        } catch (IOException e) {
            threw = true;
        }
        checkTrue("jsonpull truncado lança IOException", threw);

        // Endurecimento 1.2 ("qualquer servidor"): valores soltos que
        // NÃO são objetos são PULADOS pelo hasNext — não lançam mais
        // exceção nem derrubam a lista (o contrato antigo era lançar).
        boolean skippedCleanly = true;
        try {
            JsonPull stray = new JsonPull(new ByteArrayInputStream(
                "[1,\"x\",null,[9],{\"a\":1}]".getBytes(StandardCharsets.UTF_8)));
            stray.beginArray();
            boolean first = stray.hasNext();
            java.util.Map<String, String> only = first ? stray.nextObject() : null;
            boolean end = !stray.hasNext();
            skippedCleanly = first && only != null && "1".equals(only.get("a")) && end;
        } catch (IOException e) {
            skippedCleanly = false;
        }
        checkTrue("jsonpull pula itens não-objeto sem lançar (1.2)", skippedCleanly);
    }

    // ================= io helpers =================

    static void write(File f, String content) throws IOException {
        try (java.io.Writer w = new java.io.OutputStreamWriter(
                new java.io.FileOutputStream(f), StandardCharsets.UTF_8)) {
            w.write(content);
        }
    }

    static void deleteRec(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRec(k);
        }
        f.delete();
    }
}
