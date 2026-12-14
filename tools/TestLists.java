import com.multitv.player.data.CatalogStore;
import com.multitv.player.data.HistoryStore;
import com.multitv.player.data.Models;
import com.multitv.player.data.ResumeStore;
import com.multitv.player.data.ServerLists;

import java.io.File;
import java.util.List;

/**
 * Harness JVM da camada de LISTAS (1.3): CRUD, troca de ativa,
 * persistência, migração do login único da 1.2, isolamento total
 * entre duas listas (catálogo, posições, histórico, favoritos) e
 * remoção escopada dos dados de uma lista.
 */
public class TestLists {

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

    public static void main(String[] args) throws Exception {
        File base = new File("/tmp/testlists");
        deleteRec(base);
        base.mkdirs();
        File dat = new File(base, "servers.dat");

        // ---------- vazio ----------
        ServerLists sl = new ServerLists(dat);
        check("sem listas no começo", sl.list().size(), 0);
        check("sem ativa no começo", sl.active(), null);
        check("migração sem credenciais não cria nada",
            sl.migrateIfNeeded("", "", ""), false);
        check("continua vazio", sl.list().size(), 0);

        // ---------- migração do login da 1.2 ----------
        checkTrue("migração cria a primeira lista",
            sl.migrateIfNeeded("http://srv1:8080", "user1", "pass1"));
        ServerLists.Entry l1 = sl.active();
        checkTrue("a migrada existe", l1 != null);
        check("primeira lista é a l1 (donos dos nomes legados)", l1.id, ServerLists.FIRST_ID);
        check("nome da migrada", l1.name, "Lista 1");
        check("migrada nasce ativa", sl.activeId(), l1.id);
        check("migração repetida não duplica",
            sl.migrateIfNeeded("http://srv1:8080", "user1", "pass1"), false);
        check("ainda uma lista só", sl.list().size(), 1);

        // ---------- nomes por lista (isolamento físico) ----------
        check("l1 usa o diretório legado", ServerLists.catalogDirName(l1.id), "catalog");
        check("l1 usa o resume legado", ServerLists.resumeFileName(l1.id), "resume.dat");
        check("l1 usa o histórico legado", ServerLists.historyFileName(l1.id), "history.dat");
        check("l1 usa a chave de favoritos legada", ServerLists.favoritesKey(l1.id), "favorites");

        // ---------- CRUD ----------
        ServerLists.Entry l2 = sl.get(sl.add("Casa da Praia", "http://srv2:9090", "user2", "pass2"));
        checkTrue("segunda lista tem id novo", !l2.id.equals(l1.id));
        check("duas listas", sl.list().size(), 2);
        check("ativa continua a l1", sl.activeId(), l1.id);
        check("dir da l2 é separado", ServerLists.catalogDirName(l2.id), "catalog-" + l2.id);
        check("resume da l2 é separado", ServerLists.resumeFileName(l2.id), "resume-" + l2.id + ".dat");
        check("histórico da l2 é separado", ServerLists.historyFileName(l2.id), "history-" + l2.id + ".dat");
        check("favoritos da l2 são separados", ServerLists.favoritesKey(l2.id), "favorites_" + l2.id);
        check("find por servidor+usuário", sl.find("http://srv2:9090", "user2").id, l2.id);
        check("find que não existe", sl.find("http://srv2:9090", "outro"), null);

        sl.update(l2.id, "Praia", "http://srv2:9090", "user2", "nova-senha");
        check("update troca a senha", sl.get(l2.id).pass, "nova-senha");
        check("update troca o nome", sl.get(l2.id).name, "Praia");
        check("update mantém o id", sl.get(l2.id).id, l2.id);

        // ---------- troca de ativa + persistência ----------
        sl.setActive(l2.id);
        check("ativa trocada", sl.activeId(), l2.id);
        ServerLists reopened = new ServerLists(dat);
        check("ativa persiste ao reabrir", reopened.activeId(), l2.id);
        check("listas persistem ao reabrir", reopened.list().size(), 2);
        check("credenciais persistem", reopened.get(l1.id).pass, "pass1");

        // ---------- isolamento de catálogo ----------
        File filesDir = new File(base, "files");
        filesDir.mkdirs();
        CatalogStore storeA = new CatalogStore(new File(filesDir, ServerLists.catalogDirName(l1.id)));
        storeA.bindAccount(l1.url + "|" + l1.user);
        CatalogStore storeB = new CatalogStore(new File(filesDir, ServerLists.catalogDirName(l2.id)));
        storeB.bindAccount(l2.url + "|" + l2.user);
        writeLive(storeA, "A", 5);
        writeLive(storeB, "B", 7);
        check("catálogo da lista A tem os itens dela",
            storeA.count(CatalogStore.SEC_LIVE, "c1"), 5);
        check("catálogo da lista B tem os itens dela",
            storeB.count(CatalogStore.SEC_LIVE, "c1"), 7);
        check("nome do item é da lista certa",
            storeA.livePage("c1", 0, 1).get(0).name, "Canal A1");
        check("nome do item é da lista certa (B)",
            storeB.livePage("c1", 0, 1).get(0).name, "Canal B1");

        // ---------- isolamento de posições e histórico ----------
        ResumeStore resumeA = new ResumeStore(new File(filesDir, ServerLists.resumeFileName(l1.id)));
        ResumeStore resumeB = new ResumeStore(new File(filesDir, ServerLists.resumeFileName(l2.id)));
        resumeA.put(new Models.ResumeEntry("movie:1", "movie", 1, "Filme A", "",
            "http://x/a.mp4", "movie", 1, "mp4", 60_000, 120_000, 1000));
        check("posição existe na lista A", resumeA.list().size(), 1);
        check("posição NÃO vaza pra lista B", resumeB.list().size(), 0);

        HistoryStore histA = new HistoryStore(new File(filesDir, ServerLists.historyFileName(l1.id)));
        HistoryStore histB = new HistoryStore(new File(filesDir, ServerLists.historyFileName(l2.id)));
        histA.record(new Models.HistoryEntry("live:1", "live", 1, "Canal A", "", "", "live", 1, "", 2000));
        check("histórico existe na lista A", histA.list().size(), 1);
        check("histórico NÃO vaza pra lista B", histB.list().size(), 0);

        // ---------- remoção de lista: ids nunca reutilizados ----------
        sl.remove(l2.id); // l2 era a ativa
        check("remover a ativa promove a primeira restante", sl.activeId(), l1.id);
        ServerLists.Entry l3 = sl.get(sl.add("Teste", "http://srv3", "u3", "p3"));
        checkTrue("id removido nunca é reutilizado", !l3.id.equals(l2.id));

        // ---------- deleteListData apaga só o da lista ----------
        ServerLists.deleteListData(filesDir, l3.id);
        CatalogStore storeC = new CatalogStore(new File(filesDir, ServerLists.catalogDirName(l3.id)));
        storeC.bindAccount("http://srv3|u3");
        writeLive(storeC, "C", 3);
        checkTrue("catálogo da l3 existe antes de apagar", storeC.hasData());
        ServerLists.deleteListData(filesDir, l3.id);
        checkTrue("deleteListData some com o catálogo da l3",
            !new File(filesDir, ServerLists.catalogDirName(l3.id)).exists());
        checkTrue("deleteListData NÃO toca no catálogo da l1",
            new File(filesDir, ServerLists.catalogDirName(l1.id)).exists());
        checkTrue("deleteListData NÃO toca no resume da l1",
            new File(filesDir, ServerLists.resumeFileName(l1.id)).exists());

        // ---------- nome padrão a partir da URL ----------
        check("nome padrão usa o host", ServerLists.defaultNameFor("http://meuserver.com:8080"),
            "meuserver.com:8080");
        check("nome padrão de IP", ServerLists.defaultNameFor("http://192.168.0.10"), "192.168.0.10");
        check("nome padrão sem esquema usa o texto como host",
            ServerLists.defaultNameFor("lixo"), "lixo");

        System.out.println("\nTestLists: " + passed + " ok, " + failed + " falhas");
        if (failed > 0) System.exit(1);
    }

    static void writeLive(CatalogStore store, String tag, int n) throws Exception {
        String run = store.beginRun();
        CatalogStore.StageWriter cw = store.openCatsWriter(run, CatalogStore.SEC_LIVE);
        cw.addCategory(new Models.Category("c1", "Categoria " + tag));
        cw.close();
        CatalogStore.StageWriter w = store.openCategoryWriter(run, CatalogStore.SEC_LIVE, "c1");
        for (int i = 1; i <= n; i++) {
            w.addLive(new Models.LiveChannel(1000 + i, "Canal " + tag + i, "", "c1", ""), "c1");
        }
        w.close();
        store.finishSection(run, CatalogStore.SEC_LIVE, List.of("c1"));
        store.finishRun(run);
    }
}
