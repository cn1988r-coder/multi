import com.multitv.player.data.CatalogStore;
import com.multitv.player.data.Models;
import com.multitv.player.data.SyncIngest;
import com.multitv.player.data.TextCodec;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Harness JVM do "preparo pra qualquer servidor": fixtures MUTADOS de
 * um painel estranho — ids como string, campos nulos/faltando, itens
 * malformados NO MEIO da lista (número solto, texto solto, null,
 * array aninhado, objeto vazio), EPG em base64 inválido. Prova que o
 * parse e a sincronização sobrevivem e contam só os itens bons.
 */
public class TestHarden {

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

    static InputStream in(String json) {
        return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
    }

    static void deleteRec(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRec(k);
        }
        f.delete();
    }

    public static void main(String[] args) throws Exception {
        // ============ categorias mutadas ============
        String catsJson = "["
            + "{\"category_id\": \"9\", \"category_name\": \"Variedades\"},"
            + "{\"category_id\": 10, \"category_name\": \"Numérica\"},"
            + "{\"category_name\": \"Sem ID\"},"
            + "7,"
            + "\"categoria solta\","
            + "{\"category_id\": \"11\", \"category_name\": null}"
            + "]";
        List<Models.Category> cats = SyncIngest.parseCategories(in(catsJson));
        check("categorias boas sobrevivem", cats.size(), 3);
        check("id string vira texto", cats.get(0).id, "9");
        check("id número vira texto", cats.get(1).id, "10");
        check("nome nulo vira vazio", cats.get(2).name, "");

        // ============ live mutado: 4 bons no meio do lixo ============
        String liveJson = "["
            + "{\"stream_id\": \"101\", \"name\": \"Canal String\", \"stream_icon\": \"http://x/a.png\", \"epg_channel_id\": \"a.tv\"},"
            + "{\"stream_id\": 102, \"name\": null, \"stream_icon\": null},"
            + "42,"
            + "\"lixo solto\","
            + "null,"
            + "[1,2,3],"
            + "{\"name\": \"Sem ID\"},"
            + "{\"stream_id\": \"abc\", \"name\": \"ID inválido\"},"
            + "{\"stream_id\": 103, \"name\": \"Aninhado\", \"stream_icon\": {\"url\": \"x\"}, \"extra\": {\"a\": [1,2]}},"
            + "{},"
            + "{\"stream_id\": 104, \"name\": \"Último Bom\"}"
            + "]";

        File dir = new File("/tmp/testharden-catalog");
        deleteRec(dir);
        CatalogStore store = new CatalogStore(dir);
        String run = store.beginRun();

        CatalogStore.StageWriter cw = store.openCatsWriter(run, CatalogStore.SEC_LIVE);
        for (Models.Category c : cats) cw.addCategory(c);
        cw.close();

        CatalogStore.StageWriter w = store.openCategoryWriter(run, CatalogStore.SEC_LIVE, "9");
        int n = SyncIngest.ingestLive(in(liveJson), w, "9", null);
        w.close();
        check("ingest conta só os bons", n, 4);

        List<String> catIds = new ArrayList<>();
        catIds.add("9");
        store.finishSection(run, CatalogStore.SEC_LIVE, catIds);

        List<Models.LiveChannel> all = store.liveAll("9");
        check("catálogo guarda os 4 bons", all.size(), 4);
        check("primeiro é o de id string", all.get(0).streamId, 101);
        check("nome nulo virou vazio", all.get(1).name, "");
        check("ícone aninhado virou vazio", all.get(2).icon, "");
        check("último bom presente", all.get(3).streamId, 104);

        // ============ VOD mutado + destaques da Início ============
        String vodCats = "[{\"category_id\": \"5\", \"category_name\": \"Filmes\"}]";
        List<Models.Category> vcats = SyncIngest.parseCategories(in(vodCats));
        String vodJson = "["
            + "{\"stream_id\": \"201\", \"name\": \"Filme String\", \"stream_icon\": \"http://x/p.jpg\", \"container_extension\": \"mkv\", \"rating\": \"8.5\"},"
            + "{\"stream_id\": 202, \"name\": \"Sem Pôster\", \"stream_icon\": \"\", \"rating\": \"9.9\"},"
            + "{\"stream_id\": 203, \"name\": \"Nota Texto\", \"stream_icon\": \"http://x/q.jpg\", \"rating\": \"abc\"},"
            + "{\"stream_id\": 204, \"name\": \"Sem Nota\", \"stream_icon\": \"http://x/r.jpg\"}"
            + "]";
        CatalogStore.StageWriter cw2 = store.openCatsWriter(run, CatalogStore.SEC_VOD);
        for (Models.Category c : vcats) cw2.addCategory(c);
        cw2.close();
        CatalogStore.StageWriter w2 = store.openCategoryWriter(run, CatalogStore.SEC_VOD, "5");
        int nv = SyncIngest.ingestVod(in(vodJson), w2, "5", null);
        w2.close();
        check("vod conta os 4", nv, 4);
        List<String> vcatIds = new ArrayList<>();
        vcatIds.add("5");
        store.finishSection(run, CatalogStore.SEC_VOD, vcatIds);

        List<Models.VodItem> feat = store.featuredVod(6);
        check("destaques excluem quem não tem pôster", feat.size(), 3);
        check("destaque 1 é o bem avaliado", feat.get(0).streamId, 201);
        check("destaque 2 é o de nota inválida (ordem do catálogo)", feat.get(1).streamId, 203);
        check("destaque 3 é o sem nota", feat.get(2).streamId, 204);

        // ============ séries mutadas ============
        String seriesJson = "["
            + "{\"series_id\": \"301\", \"name\": \"Série String\", \"cover\": \"http://x/c.jpg\", \"releaseDate\": \"2024-05-01\", \"rating\": \"9.1\"},"
            + "{\"series_id\": 302, \"name\": \"Série Data Curta\", \"cover\": \"\", \"release_date\": \"abc\"},"
            + "{\"series_id\": null, \"name\": \"ID nulo\"}"
            + "]";
        CatalogStore.StageWriter w3 = store.openCategoryWriter(run, CatalogStore.SEC_SERIES, "7");
        int ns = SyncIngest.ingestSeries(in(seriesJson), w3, "7", null);
        w3.close();
        check("séries contam as 2 boas", ns, 2);
        List<String> scatIds = new ArrayList<>();
        scatIds.add("7");
        List<Models.Category> scats = new ArrayList<>();
        scats.add(new Models.Category("7", "Séries"));
        CatalogStore.StageWriter cw3 = store.openCatsWriter(run, CatalogStore.SEC_SERIES);
        for (Models.Category c : scats) cw3.addCategory(c);
        cw3.close();
        // (a seção de séries precisa do writer de categorias ANTES do finish;
        //  aqui o finish usa a lista passada, como no SyncEngine)
        store.finishSection(run, CatalogStore.SEC_SERIES, scatIds);
        List<Models.SeriesItem> series = store.seriesPage("7", 0, 60);
        check("série de id string entrou", series.get(0).seriesId, 301);
        check("ano extraído da data", series.get(0).year, "2024");
        check("data curta não quebra", series.get(1).year, "abc");

        // ============ EPG / base64 tolerante ============
        check("base64 válido decodifica", TextCodec.decode64OrEmpty("T2zDoQ=="), "Olá");
        check("base64 inválido vira vazio", TextCodec.decode64OrEmpty("===="), "");
        check("base64 com lixo vira vazio", TextCodec.decode64OrEmpty("@@@###"), "");
        check("base64 nulo vira vazio", TextCodec.decode64OrEmpty(null), "");
        check("base64 vazio vira vazio", TextCodec.decode64OrEmpty(""), "");
        check("hhmm de data+hora do EPG", TextCodec.hhmm("2026-12-14 15:30:00"), "15:30");
        check("hhmm só hora", TextCodec.hhmm("09:05"), "09:05");
        check("hhmm vazio vira vazio", TextCodec.hhmm(""), "");
        check("hhmm nulo vira vazio", TextCodec.hhmm(null), "");

        // ============ lista vazia e corpo vazio não quebram ============
        check("array vazio -> 0 categorias", SyncIngest.parseCategories(in("[]")).size(), 0);
        CatalogStore.StageWriter w4 = store.openCategoryWriter(run, CatalogStore.SEC_LIVE, "9");
        int n0 = SyncIngest.ingestLive(in("[]"), w4, "9", null);
        w4.abort();
        check("array vazio -> 0 itens", n0, 0);

        System.out.println("\nTestHarden: " + passed + " ok, " + failed + " falhas");
        if (failed > 0) System.exit(1);
    }
}
