import com.multitv.player.player.ReconnectPolicy;

/**
 * Harness JVM da política de reconexão do player: até 3 tentativas,
 * com esperas crescentes curtas; depois desiste.
 */
public class TestReconnect {

    static int passed = 0, failed = 0;

    static void check(String label, Object actual, Object expected) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (ok) { passed++; System.out.println("OK   " + label); }
        else {
            failed++;
            System.out.println("FAIL " + label + " -> esperado [" + expected + "] veio [" + actual + "]");
        }
    }

    public static void main(String[] args) {
        check("teto é 3 tentativas", ReconnectPolicy.MAX_ATTEMPTS, 3);
        check("0 usadas -> pode tentar", ReconnectPolicy.canRetry(0), true);
        check("1 usada -> pode tentar", ReconnectPolicy.canRetry(1), true);
        check("2 usadas -> pode tentar", ReconnectPolicy.canRetry(2), true);
        check("3 usadas -> desiste", ReconnectPolicy.canRetry(3), false);
        check("negativo -> não tenta", ReconnectPolicy.canRetry(-1), false);
        check("espera da 1ª", ReconnectPolicy.delayMs(1), 2_000L);
        check("espera da 2ª", ReconnectPolicy.delayMs(2), 4_000L);
        check("espera da 3ª", ReconnectPolicy.delayMs(3), 6_000L);
        check("espera além do teto fica no teto", ReconnectPolicy.delayMs(9), 6_000L);

        System.out.println("\nTestReconnect: " + passed + " ok, " + failed + " falhas");
        if (failed > 0) System.exit(1);
    }
}
