package com.multitv.player.data;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Freio de ritmo para TODAS as chamadas à API do servidor Xtream.
 *
 * O painel do servidor responde HTTP 429 quando recebe pedidos demais
 * em sequência (a sincronização da 1.1 tomou 429). Esta camada:
 *
 *  - impõe um intervalo mínimo entre o início de dois pedidos
 *    (acquire, compartilhado por todo o processo);
 *  - ao receber 429, espera com backoff crescente
 *    (5s → 15s → 30s → 60s, teto de 60s), respeitando o Retry-After
 *    do servidor quando ele for maior, e TENTA DE NOVO sozinha —
 *    quem chamou só recebe o resultado final ou um erro de verdade.
 *
 * Java puro (relógio injetável) — testável em JVM com relógio falso.
 */
public final class RateLimiter {

    /** Relógio/sono injetável (nos testes, um falso que só registra). */
    public interface Clock {
        long nowMs();

        void sleepMs(long ms) throws InterruptedException;
    }

    /** Avisado quando uma espera por 429 começa (para a UI mostrar o estado). */
    public interface StatusListener {
        void onWait(long waitMs);
    }

    /** Uma tentativa de chamada; lança RateLimitedException em 429. */
    public interface Attempt<T> {
        T run() throws Exception;
    }

    private static final Clock SYSTEM_CLOCK = new Clock() {
        @Override
        public long nowMs() {
            return System.currentTimeMillis();
        }

        @Override
        public void sleepMs(long ms) throws InterruptedException {
            Thread.sleep(ms);
        }
    };

    /** Intervalo mínimo padrão entre pedidos (ms). */
    public static final long DEFAULT_MIN_INTERVAL_MS = 350;

    private static volatile RateLimiter shared;

    /** Instância compartilhada do processo (ritmo global da API). */
    public static RateLimiter shared() {
        RateLimiter r = shared;
        if (r == null) {
            synchronized (RateLimiter.class) {
                r = shared;
                if (r == null) {
                    r = new RateLimiter(SYSTEM_CLOCK, DEFAULT_MIN_INTERVAL_MS);
                    shared = r;
                }
            }
        }
        return r;
    }

    private final Clock clock;
    private final long minIntervalMs;
    private long nextAllowedMs = 0;

    public RateLimiter(Clock clock, long minIntervalMs) {
        this.clock = clock;
        this.minIntervalMs = Math.max(0, minIntervalMs);
    }

    /** Espera até poder iniciar o próximo pedido (ritmo global). */
    public synchronized void acquire() throws InterruptedException {
        long now = clock.nowMs();
        long wait = nextAllowedMs - now;
        if (wait > 0) {
            clock.sleepMs(wait);
            now = clock.nowMs();
        }
        nextAllowedMs = now + minIntervalMs;
    }

    /**
     * Executa a tentativa com ritmo + retomada:
     *  - HTTP 429 (RateLimitedException): backoff 5s→15s→30s→60s,
     *    respeitando o Retry-After do servidor;
     *  - falha transitória (TransientException: rede/5xx): backoff
     *    curto de 1s→3s→5s.
     *
     * @param maxAttempts número MÁXIMO de tentativas (1 = sem retomada);
     *                    esgotadas, o erro vira erro para quem chamou.
     */
    public <T> T execute(Attempt<T> attempt, int maxAttempts, StatusListener listener)
            throws Exception {
        int tries = 0;
        while (true) {
            acquire();
            try {
                return attempt.run();
            } catch (RateLimitedException rle) {
                tries++;
                if (tries >= Math.max(1, maxAttempts)) throw rle;
                long wait = backoffMs(tries);
                if (rle.retryAfterMs > wait) wait = rle.retryAfterMs;
                notifyWait(listener, wait);
                clock.sleepMs(wait);
            } catch (TransientException te) {
                tries++;
                if (tries >= Math.max(1, maxAttempts)) throw te;
                long wait = transientBackoffMs(tries);
                notifyWait(listener, wait);
                clock.sleepMs(wait);
            }
        }
    }

    private static void notifyWait(StatusListener listener, long waitMs) {
        if (listener == null) return;
        try {
            listener.onWait(waitMs);
        } catch (Exception ignored) {
        }
    }

    /** Backoff das falhas transitórias (rede/5xx): 1s, 3s, 5s, 5s… */
    public static long transientBackoffMs(int waitIndex) {
        switch (Math.max(1, waitIndex)) {
            case 1:
                return 1_000;
            case 2:
                return 3_000;
            default:
                return 5_000;
        }
    }

    /** Backoff da n-ésima espera (1-based): 5s, 15s, 30s, 60s, 60s… */
    public static long backoffMs(int waitIndex) {
        switch (Math.max(1, waitIndex)) {
            case 1:
                return 5_000;
            case 2:
                return 15_000;
            case 3:
                return 30_000;
            default:
                return 60_000;
        }
    }

    /**
     * Converte o cabeçalho Retry-After (segundos ou data HTTP) para
     * milissegundos de espera a partir de agora; -1 se ausente/inválido.
     */
    public static long parseRetryAfterMs(String value, long nowMs) {
        if (value == null) return -1;
        String v = value.trim();
        if (v.isEmpty()) return -1;
        try {
            long secs = Long.parseLong(v);
            return Math.max(0, secs) * 1000L;
        } catch (NumberFormatException ignored) {
        }
        try {
            SimpleDateFormat fmt =
                    new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
            fmt.setTimeZone(TimeZone.getTimeZone("GMT"));
            Date d = fmt.parse(v);
            if (d != null) return Math.max(0, d.getTime() - nowMs);
        } catch (Exception ignored) {
        }
        return -1;
    }
}
