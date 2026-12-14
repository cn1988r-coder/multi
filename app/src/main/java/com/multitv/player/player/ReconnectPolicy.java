package com.multitv.player.player;

/**
 * Política de reconexão automática do player (Java puro, testável):
 * quando o stream cai (erro de rede, fim inesperado do buffer), o
 * player tenta reconectar sozinho até MAX_ATTEMPTS vezes, com uma
 * espera curta e crescente entre as tentativas. Ao vivo, reconectar
 * = carregar o stream de novo (volta no "ao vivo"); em filme/série,
 * = recarregar e dar seek na posição em que estava.
 */
public final class ReconnectPolicy {

    /** Máximo de tentativas automáticas antes de desistir e mostrar o erro. */
    public static final int MAX_ATTEMPTS = 3;

    private ReconnectPolicy() {
    }

    /** true se ainda cabe mais uma tentativa (attemptsUsed = tentativas já feitas). */
    public static boolean canRetry(int attemptsUsed) {
        return attemptsUsed >= 0 && attemptsUsed < MAX_ATTEMPTS;
    }

    /** Espera antes da tentativa nº attempt (1-based): 2s, 4s, 6s. */
    public static long delayMs(int attempt) {
        switch (Math.max(1, attempt)) {
            case 1:
                return 2_000;
            case 2:
                return 4_000;
            default:
                return 6_000;
        }
    }
}
