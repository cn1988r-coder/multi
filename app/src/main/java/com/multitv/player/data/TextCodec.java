package com.multitv.player.data;

import java.nio.charset.StandardCharsets;

/**
 * Conversões de texto do EPG (Java puro, testável em JVM — usa
 * java.util.Base64, disponível no Android 8+ e na JVM).
 *
 * Regra de ouro: NUNCA lançar exceção. Título em base64 quebrado,
 * ausente ou com caracteres estranhos vira "" (a barra de informações
 * mostra vazio e a reprodução segue).
 */
public final class TextCodec {

    private TextCodec() {
    }

    /**
     * Decodifica base64 (alfabeto padrão ou URL-safe) para texto;
     * qualquer problema → "". (Sem o decodificador MIME de propósito:
     * ele ignora caracteres estranhos e transformaria um título que
     * nem é base64 em texto-lixo, em vez de vazio.)
     */
    public static String decode64OrEmpty(String s) {
        if (s == null) return "";
        String v = s.trim();
        if (v.isEmpty()) return "";
        try {
            return new String(java.util.Base64.getDecoder().decode(v),
                    StandardCharsets.UTF_8).trim();
        } catch (Exception ignored) {
        }
        try {
            return new String(java.util.Base64.getUrlDecoder().decode(v),
                    StandardCharsets.UTF_8).trim();
        } catch (Exception ignored) {
        }
        return "";
    }

    /** "2026-12-14 01:30:00" → "01:30"; qualquer formato estranho → "" ou o próprio texto curto. */
    public static String hhmm(String s) {
        if (s == null) return "";
        int sp = s.indexOf(' ');
        String t = sp >= 0 ? s.substring(sp + 1) : s;
        return t.length() >= 5 ? t.substring(0, 5) : t;
    }
}
