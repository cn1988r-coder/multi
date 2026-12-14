import com.multitv.player.data.HistoryStore;
import com.multitv.player.data.Models;

import java.io.File;

/**
 * Harness JVM do histórico de verdade: registra canal/filme/episódio
 * com data/hora, deduplica pela chave (re-assistir move pro topo),
 * ordena por recente, respeita o teto e persiste em disco.
 */
public class TestHistory {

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

    static Models.HistoryEntry live(int id, long when) {
        return new Models.HistoryEntry("live:" + id, "live", id, "Canal " + id, "",
            "img", "live", id, "", when);
    }

    public static void main(String[] args) throws Exception {
        File f = new File("/tmp/testhistory.dat");
        f.delete();
        HistoryStore store = new HistoryStore(f);

        store.record(live(10, 1000));
        store.record(new Models.HistoryEntry("movie:5", "movie", 5, "Filme X", "",
            "img", "movie", 5, "mkv", 2000));
        check("dois itens", store.list().size(), 2);
        check("mais recente primeiro", store.list().get(0).key, "movie:5");
        check("data/hora gravada", store.list().get(0).watchedAtMs, 2000L);

        // re-assistir o mesmo canal: NÃO duplica; vai pro topo com hora nova
        store.record(live(10, 3000));
        check("re-assistir não duplica", store.list().size(), 2);
        check("re-assistir vai pro topo", store.list().get(0).key, "live:10");
        check("hora atualizada", store.list().get(0).watchedAtMs, 3000L);

        // episódio guarda a série-mãe
        store.record(new Models.HistoryEntry("episode:77", "episode", 0, "Série Y — T1 E3",
            "Série Y", "img", "series", 9, "", 4000));
        check("episódio registrado", store.list().get(0).kind, "episode");
        check("episódio guarda a série", store.list().get(0).parentName, "Série Y");
        check("episódio aponta pra série", store.list().get(0).favId, 9);

        // chave vazia/nula é ignorada
        store.record(null);
        store.record(new Models.HistoryEntry("", "live", 1, "x", "", "", "live", 1, "", 5000));
        check("lixo ignorado", store.list().size(), 3);

        // teto de 60
        HistoryStore big = new HistoryStore(new File("/tmp/testhistory2.dat"));
        new File("/tmp/testhistory2.dat").delete();
        big = new HistoryStore(new File("/tmp/testhistory2.dat"));
        for (int i = 0; i < 65; i++) big.record(live(1000 + i, 10_000 + i));
        check("teto de 60 itens", big.list().size(), 60);
        check("mais recente fica", big.list().get(0).key, "live:1064");
        boolean hasOldest = false;
        for (Models.HistoryEntry e : big.list()) if ("live:1000".equals(e.key)) hasOldest = true;
        checkTrue("mais antigo cai fora", !hasOldest);

        // persistência
        HistoryStore again = new HistoryStore(new File("/tmp/testhistory2.dat"));
        check("persistência entre instâncias", again.list().size(), 60);
        check("persistência mantém o topo", again.list().get(0).key, "live:1064");

        System.out.println("\nTestHistory: " + passed + " ok, " + failed + " falhas");
        if (failed > 0) System.exit(1);
    }
}
