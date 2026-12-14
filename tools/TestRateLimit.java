import com.multitv.player.data.RateLimitedException;
import com.multitv.player.data.RateLimiter;
import com.multitv.player.data.TransientException;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Harness JVM do freio de pedidos (HTTP 429): relógio falso registra
 * as esperas; um respondedor falso devolve 429 duas vezes e depois
 * sucesso — prova que o freio espera os tempos certos e RETOMA.
 */
public class TestRateLimit {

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

    static final class FakeClock implements RateLimiter.Clock {
        long now = 1_000_000L;
        final List<Long> sleeps = new ArrayList<>();
        @Override public long nowMs() { return now; }
        @Override public void sleepMs(long ms) { sleeps.add(ms); now += ms; }
    }

    public static void main(String[] args) throws Exception {
        // --- sequências de backoff ---
        check("backoff 429 #1", RateLimiter.backoffMs(1), 5_000L);
        check("backoff 429 #2", RateLimiter.backoffMs(2), 15_000L);
        check("backoff 429 #3", RateLimiter.backoffMs(3), 30_000L);
        check("backoff 429 #4", RateLimiter.backoffMs(4), 60_000L);
        check("backoff 429 teto", RateLimiter.backoffMs(9), 60_000L);
        check("backoff transitório #1", RateLimiter.transientBackoffMs(1), 1_000L);
        check("backoff transitório #2", RateLimiter.transientBackoffMs(2), 3_000L);
        check("backoff transitório teto", RateLimiter.transientBackoffMs(8), 5_000L);

        // --- Retry-After ---
        check("Retry-After em segundos", RateLimiter.parseRetryAfterMs("7", 0L), 7_000L);
        check("Retry-After zero", RateLimiter.parseRetryAfterMs("0", 0L), 0L);
        check("Retry-After ausente", RateLimiter.parseRetryAfterMs(null, 0L), -1L);
        check("Retry-After lixo", RateLimiter.parseRetryAfterMs("daqui a pouco", 0L), -1L);
        SimpleDateFormat http = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
        http.setTimeZone(TimeZone.getTimeZone("GMT"));
        long now = System.currentTimeMillis();
        String date = http.format(new Date(now + 12_000));
        long parsed = RateLimiter.parseRetryAfterMs(date, now);
        checkTrue("Retry-After em data HTTP", parsed > 0 && parsed <= 12_000);

        // --- respondedor falso: 429, 429, sucesso ---
        FakeClock clock = new FakeClock();
        RateLimiter limiter = new RateLimiter(clock, 0);
        AtomicInteger attempts = new AtomicInteger();
        String result = limiter.execute(() -> {
            int n = attempts.incrementAndGet();
            if (n <= 2) throw new RateLimitedException(-1);
            return "conteudo";
        }, 10, null);
        check("retoma e entrega após 2x 429", result, "conteudo");
        check("três tentativas no total", attempts.get(), 3);
        check("esperas foram 5s e 15s", clock.sleeps, Arrays.asList(5_000L, 15_000L));

        // --- Retry-After manda na espera ---
        FakeClock clock2 = new FakeClock();
        RateLimiter limiter2 = new RateLimiter(clock2, 0);
        AtomicInteger attempts2 = new AtomicInteger();
        limiter2.execute(() -> {
            if (attempts2.incrementAndGet() == 1) throw new RateLimitedException(20_000);
            return "ok";
        }, 10, null);
        check("Retry-After de 20s respeitado", clock2.sleeps, Arrays.asList(20_000L));

        // --- erro transitório: espera curta e retoma ---
        FakeClock clock3 = new FakeClock();
        RateLimiter limiter3 = new RateLimiter(clock3, 0);
        AtomicInteger attempts3 = new AtomicInteger();
        limiter3.execute(() -> {
            if (attempts3.incrementAndGet() <= 2) throw new TransientException("rede caiu");
            return "ok";
        }, 10, null);
        check("transitório espera 1s e 3s", clock3.sleeps, Arrays.asList(1_000L, 3_000L));

        // --- esgotar as tentativas devolve o 429 pra cima ---
        FakeClock clock4 = new FakeClock();
        RateLimiter limiter4 = new RateLimiter(clock4, 0);
        AtomicInteger attempts4 = new AtomicInteger();
        boolean threw = false;
        try {
            limiter4.execute(() -> {
                attempts4.incrementAndGet();
                throw new RateLimitedException(-1);
            }, 3, null);
        } catch (RateLimitedException e) {
            threw = true;
        }
        checkTrue("esgotou -> exceção sobe", threw);
        check("parou no teto de tentativas", attempts4.get(), 3);
        check("esperas antes de desistir", clock4.sleeps, Arrays.asList(5_000L, 15_000L));

        // --- ritmo mínimo entre pedidos (pacing) ---
        FakeClock clock5 = new FakeClock();
        RateLimiter limiter5 = new RateLimiter(clock5, 350);
        limiter5.acquire();
        limiter5.acquire();
        limiter5.acquire();
        check("pacing de 350ms entre pedidos", clock5.sleeps, Arrays.asList(350L, 350L));

        // --- listener de espera é avisado (a tela mostra "aguardando…") ---
        FakeClock clock6 = new FakeClock();
        RateLimiter limiter6 = new RateLimiter(clock6, 0);
        AtomicInteger notices = new AtomicInteger();
        AtomicInteger attempts6 = new AtomicInteger();
        limiter6.execute(() -> {
            if (attempts6.incrementAndGet() == 1) throw new RateLimitedException(-1);
            return "ok";
        }, 5, waitMs -> notices.incrementAndGet());
        check("listener avisado 1 vez", notices.get(), 1);

        System.out.println("\nTestRateLimit: " + passed + " ok, " + failed + " falhas");
        if (failed > 0) System.exit(1);
    }
}
