import com.multitv.player.data.Models;
import com.multitv.player.data.ResumeStore;

import java.io.File;

/**
 * Harness JVM da loja de posições ("continuar de onde parou"):
 * salvar, retomar, regra dos 95%, ordenação por recente, teto de
 * itens e persistência em disco.
 */
public class TestResume {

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

    static Models.ResumeEntry entry(String key, long pos, long dur, long when) {
        return new Models.ResumeEntry(key, "movie", 1, "Filme " + key, "img",
            "http://x/movie.mp4", "movie", 1, "mp4", pos, dur, when);
    }

    public static void main(String[] args) throws Exception {
        File f = new File("/tmp/testresume.dat");
        f.delete();
        ResumeStore store = new ResumeStore(f);

        // salvar e ler de volta
        checkTrue("put metade fica", store.put(entry("movie:1", 1_800_000, 3_600_000, 1000)));
        Models.ResumeEntry got = store.get("movie:1");
        checkTrue("get devolve o item", got != null);
        check("posição gravada", got.positionMs, 1_800_000L);
        check("fração 0.5", got.fraction(), 0.5);

        // atualizar a mesma chave não duplica
        store.put(entry("movie:1", 2_400_000, 3_600_000, 2000));
        check("atualizar não duplica", store.list().size(), 1);
        check("posição nova", store.get("movie:1").positionMs, 2_400_000L);

        // posição zero não grava
        checkTrue("posição zero não grava", !store.put(entry("movie:2", 0, 3_600_000, 3000)));
        check("movie:2 ausente", store.get("movie:2"), null);

        // regra dos 95%: exatamente 95% fica; acima sai
        checkTrue("95% exato fica", store.put(entry("movie:3", 3_420_000, 3_600_000, 4000)));
        checkTrue("96% não grava", !store.put(entry("movie:4", 3_456_000, 3_600_000, 5000)));
        check("movie:4 ausente", store.get("movie:4"), null);
        // e gravar >95% num item existente REMOVE o item
        checkTrue("gravar 99% remove o existente",
            !store.put(entry("movie:3", 3_564_000, 3_600_000, 6000))
                && store.get("movie:3") == null);

        // isFinished direto
        checkTrue("isFinished 96%", ResumeStore.isFinished(57600, 60000));
        checkTrue("isFinished 95% é false", !ResumeStore.isFinished(57000, 60000));
        checkTrue("isFinished sem duração é false", !ResumeStore.isFinished(1000, 0));

        // ordenação: mais recente primeiro
        ResumeStore s2 = new ResumeStore(new File("/tmp/testresume2.dat"));
        new File("/tmp/testresume2.dat").delete();
        s2 = new ResumeStore(new File("/tmp/testresume2.dat"));
        s2.put(entry("movie:a", 1000, 100000, 100));
        s2.put(entry("movie:b", 1000, 100000, 300));
        s2.put(entry("movie:c", 1000, 100000, 200));
        check("ordem por recente", s2.list().get(0).key, "movie:b");
        check("segundo da ordem", s2.list().get(1).key, "movie:c");
        // assistir de novo move pro topo
        s2.put(entry("movie:a", 2000, 100000, 400));
        check("re-assistir vai pro topo", s2.list().get(0).key, "movie:a");
        check("sem duplicar ao re-assistir", s2.list().size(), 3);

        // teto de 20 itens
        ResumeStore s3 = new ResumeStore(new File("/tmp/testresume3.dat"));
        new File("/tmp/testresume3.dat").delete();
        s3 = new ResumeStore(new File("/tmp/testresume3.dat"));
        for (int i = 0; i < 25; i++) {
            s3.put(entry("movie:" + i, 1000, 100000, 1000 + i));
        }
        check("teto de 20 itens", s3.list().size(), 20);
        check("mais recente fica", s3.list().get(0).key, "movie:24");
        check("mais antigo cai fora", s3.get("movie:0"), null);

        // persistência: nova instância lê o mesmo arquivo
        ResumeStore s4 = new ResumeStore(new File("/tmp/testresume3.dat"));
        check("persistência entre instâncias", s4.list().size(), 20);
        check("persistência mantém ordem", s4.list().get(0).key, "movie:24");

        // remover explicitamente
        s4.remove("movie:24");
        check("remove funciona", s4.get("movie:24"), null);
        check("remove encolhe a lista", s4.list().size(), 19);

        System.out.println("\nTestResume: " + passed + " ok, " + failed + " falhas");
        if (failed > 0) System.exit(1);
    }
}
