package com.multitv.player.data;

import java.io.IOException;

/**
 * Falha transitória de transporte (rede caiu no meio, timeout, ou
 * HTTP 5xx do servidor/CDN): vale tentar de novo depois de uma
 * espera curta. Tratada pelo RateLimiter junto do 429.
 */
public final class TransientException extends IOException {

    public TransientException(String message) {
        super(message);
    }

    public TransientException(String message, Throwable cause) {
        super(message, cause);
    }
}
