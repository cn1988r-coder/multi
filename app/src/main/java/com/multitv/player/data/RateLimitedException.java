package com.multitv.player.data;

import java.io.IOException;

/**
 * Sinal de HTTP 429 (servidor limitando os pedidos). Carrega o
 * Retry-After já convertido para milissegundos (-1 = servidor não
 * informou). Quem captura decide a espera (ver RateLimiter).
 */
public final class RateLimitedException extends IOException {

    public final long retryAfterMs;

    public RateLimitedException(long retryAfterMs) {
        super("HTTP 429");
        this.retryAfterMs = retryAfterMs;
    }
}
