import com.multitv.player.data.UpdateInfo;

import java.util.Arrays;

/**
 * Harness JVM do atualizador interno: comparação de versões
 * ("v1.3" x "1.2") e leitura do JSON da release do GitHub
 * (fixture no formato da API), incluindo asset que não é APK,
 * objetos aninhados e releases sem APK.
 */
public class TestUpdate {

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

    static void checkVersion(String label, int[] actual, int[] expected) {
        check(label, actual == null ? null : Arrays.toString(actual),
            expected == null ? null : Arrays.toString(expected));
    }

    /** Fixture no formato real da API do GitHub (resumido). */
    static final String RELEASE_JSON = "{"
        + "\"url\": \"https://api.github.com/repos/cn1988r-coder/multi/releases/123\","
        + "\"tag_name\": \"v1.3\","
        + "\"name\": \"MultiTV 1.3\","
        + "\"draft\": false,"
        + "\"assets\": ["
        + "  {"
        + "    \"name\": \"notas-da-versao.txt\","
        + "    \"browser_download_url\": \"https://github.com/cn1988r-coder/multi/releases/download/v1.3/notas-da-versao.txt\","
        + "    \"size\": 512,"
        + "    \"uploader\": {\"login\": \"cn1988r-coder\", \"id\": 42}"
        + "  },"
        + "  {"
        + "    \"name\": \"multitv-1.3.apk\","
        + "    \"browser_download_url\": \"https://github.com/cn1988r-coder/multi/releases/download/v1.3/multitv-1.3.apk\","
        + "    \"size\": 4900000,"
        + "    \"uploader\": {\"login\": \"cn1988r-coder\", \"id\": 42}"
        + "  }"
        + "],"
        + "\"body\": \"melhorias\""
        + "}";

    public static void main(String[] args) {
        // ============ parse de versão ============
        checkVersion("v1.3 -> [1,3]", UpdateInfo.parseVersion("v1.3"), new int[]{1, 3});
        checkVersion("1.2 -> [1,2]", UpdateInfo.parseVersion("1.2"), new int[]{1, 2});
        checkVersion("v1.3.1 -> [1,3,1]", UpdateInfo.parseVersion("v1.3.1"), new int[]{1, 3, 1});
        checkVersion("v2 -> [2]", UpdateInfo.parseVersion("v2"), new int[]{2});
        checkVersion("espaços e V maiúsculo", UpdateInfo.parseVersion(" V1.4 "), new int[]{1, 4});
        checkVersion("sufixo -beta usa os dígitos", UpdateInfo.parseVersion("v1.3-beta"), new int[]{1, 3});
        checkVersion("lixo -> null", UpdateInfo.parseVersion("abc"), null);
        checkVersion("vazio -> null", UpdateInfo.parseVersion(""), null);
        checkVersion("null -> null", UpdateInfo.parseVersion(null), null);
        checkVersion("parte sem dígito -> null", UpdateInfo.parseVersion("1.x"), null);

        // ============ comparação ============
        check("v1.3 > 1.2", UpdateInfo.compareVersions("v1.3", "1.2"), 1);
        check("v1.2 == 1.2", UpdateInfo.compareVersions("v1.2", "1.2"), 0);
        check("v1.1 < 1.2", UpdateInfo.compareVersions("v1.1", "1.2"), -1);
        check("v1.10 > v1.9 (não é texto)", UpdateInfo.compareVersions("v1.10", "v1.9"), 1);
        check("v2 > v1.9.9", UpdateInfo.compareVersions("v2", "v1.9.9"), 1);
        check("1.2 == 1.2.0", UpdateInfo.compareVersions("1.2", "1.2.0"), 0);
        check("1.2.1 > 1.2", UpdateInfo.compareVersions("1.2.1", "1.2"), 1);
        check("inválida conta como igual", UpdateInfo.compareVersions("lixo", "1.2"), 0);

        // ============ isNewer ============
        checkTrue("v1.3 é mais nova que 1.2", UpdateInfo.isNewer("v1.3", "1.2"));
        checkTrue("v1.2 não é mais nova que 1.2", !UpdateInfo.isNewer("v1.2", "1.2"));
        checkTrue("v1.1 não é mais nova que 1.2", !UpdateInfo.isNewer("v1.1", "1.2"));
        checkTrue("tag lixo nunca é novidade", !UpdateInfo.isNewer("lixo", "1.2"));
        checkTrue("v1.10 é mais nova que 1.9", UpdateInfo.isNewer("v1.10", "1.9"));
        check("display tira o v", UpdateInfo.displayVersion("v1.3"), "1.3");

        // ============ parse da release ============
        UpdateInfo.Release rel = UpdateInfo.parseRelease(RELEASE_JSON);
        checkTrue("release lida", rel != null);
        check("tag da release", rel.tag, "v1.3");
        check("versão de exibição", rel.version, "1.3");
        check("asset escolhido é o APK (não o .txt)", rel.apkName, "multitv-1.3.apk");
        check("url de download do APK", rel.apkUrl,
            "https://github.com/cn1988r-coder/multi/releases/download/v1.3/multitv-1.3.apk");
        check("tamanho do APK", rel.apkSize, 4900000L);
        checkTrue("release v1.3 é novidade pra quem tem 1.2",
            UpdateInfo.isNewer(rel.tag, "1.2"));
        checkTrue("release v1.3 não é novidade pra quem tem 1.3",
            !UpdateInfo.isNewer(rel.tag, "1.3"));

        // release sem asset .apk -> null (nada pra instalar)
        String semApk = "{\"tag_name\": \"v9.9\", \"assets\": ["
            + "{\"name\": \"leia-me.txt\", \"browser_download_url\": \"https://x/leia-me.txt\", \"size\": 10}]}";
        check("release sem APK -> null", UpdateInfo.parseRelease(semApk), null);

        // release sem assets -> null
        check("release sem assets -> null",
            UpdateInfo.parseRelease("{\"tag_name\": \"v9.9\"}"), null);

        // JSON quebrado / vazio / nulo -> null, sem exceção
        check("json quebrado -> null", UpdateInfo.parseRelease("{{{lixo"), null);
        check("json vazio -> null", UpdateInfo.parseRelease(""), null);
        check("json null -> null", UpdateInfo.parseRelease(null), null);

        // asset .APK maiúsculo também vale
        String maiusc = "{\"tag_name\": \"v2.0\", \"assets\": ["
            + "{\"name\": \"APP.APK\", \"browser_download_url\": \"https://x/APP.APK\", \"size\": 7}]}";
        UpdateInfo.Release rel2 = UpdateInfo.parseRelease(maiusc);
        checkTrue(".APK maiúsculo aceito", rel2 != null && "APP.APK".equals(rel2.apkName));

        System.out.println("\nTestUpdate: " + passed + " ok, " + failed + " falhas");
        if (failed > 0) System.exit(1);
    }
}
