package com.multitv.player.data;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Lógica PURA do atualizador interno (sem Android — testada em JVM):
 * comparação de versões ("v1.3" x "1.2") e leitura do JSON da última
 * release do GitHub (tag + asset .apk). Qualquer entrada estranha
 * resulta em "sem novidade" — nunca em exceção pra cima.
 *
 * Convenção do projeto: cada versão nova é uma release no repositório
 * cn1988r-coder/multi com a tag "v<versão>" e o APK anexado.
 */
public final class UpdateInfo {

    private UpdateInfo() { }

    /** Dados da release que importam pro app. */
    public static final class Release {
        public final String tag;      // como veio: "v1.3"
        public final String version;  // sem o "v": "1.3"
        public final String apkUrl;   // browser_download_url do asset .apk
        public final String apkName;  // nome do asset
        public final long apkSize;    // bytes (-1 se a release não informou)

        Release(String tag, String version, String apkUrl, String apkName, long apkSize) {
            this.tag = tag;
            this.version = version;
            this.apkUrl = apkUrl;
            this.apkName = apkName;
            this.apkSize = apkSize;
        }
    }

    // ================= versões =================

    /**
     * "v1.3" / "1.3" / "1.3.1" -> [1,3] / [1,3] / [1,3,1].
     * Cada parte usa os dígitos iniciais ("3-beta" -> 3). Se alguma
     * parte não começa com dígito, a versão é inválida -> null.
     */
    public static int[] parseVersion(String s) {
        if (s == null) return null;
        String v = s.trim();
        if (v.startsWith("v") || v.startsWith("V")) v = v.substring(1).trim();
        if (v.isEmpty()) return null;
        String[] parts = v.split("\\.");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i].trim();
            int n = 0;
            boolean any = false;
            for (int j = 0; j < p.length(); j++) {
                char c = p.charAt(j);
                if (c < '0' || c > '9') break;
                n = n * 10 + (c - '0');
                any = true;
            }
            if (!any) return null;
            out[i] = n;
        }
        return out;
    }

    /** -1, 0 ou 1. Versão inválida de qualquer lado conta como igual. */
    public static int compareVersions(String a, String b) {
        int[] va = parseVersion(a);
        int[] vb = parseVersion(b);
        if (va == null || vb == null) return 0;
        int n = Math.max(va.length, vb.length);
        for (int i = 0; i < n; i++) {
            int x = i < va.length ? va[i] : 0;
            int y = i < vb.length ? vb[i] : 0;
            if (x != y) return x < y ? -1 : 1;
        }
        return 0;
    }

    /** A tag da release é mais nova que a versão instalada? */
    public static boolean isNewer(String remoteTag, String installedVersion) {
        if (parseVersion(remoteTag) == null) return false;
        return compareVersions(remoteTag, installedVersion) > 0;
    }

    /** "v1.3" -> "1.3" (só pra mostrar na tela). */
    public static String displayVersion(String tag) {
        if (tag == null) return "";
        String v = tag.trim();
        if (v.startsWith("v") || v.startsWith("V")) v = v.substring(1).trim();
        return v;
    }

    // ================= JSON da release =================

    /**
     * Lê o JSON de /releases/latest: pega a tag_name e o PRIMEIRO asset
     * cujo nome termina em .apk. Sem tag ou sem asset .apk -> null.
     */
    public static Release parseRelease(String json) {
        if (json == null || json.isEmpty()) return null;
        try {
            String tag = findStringValue(json, "tag_name", 0);
            if (tag == null || tag.trim().isEmpty()) return null;
            int assetsKey = json.indexOf("\"assets\"");
            if (assetsKey < 0) return null;
            int bracket = json.indexOf('[', assetsKey);
            if (bracket < 0) return null;
            for (String obj : arrayObjects(json, bracket)) {
                String name = findStringValue(obj, "name", 0);
                String url = findStringValue(obj, "browser_download_url", 0);
                if (name != null && url != null
                        && name.toLowerCase(Locale.US).endsWith(".apk")) {
                    long size = findLongValue(obj, "size", 0);
                    return new Release(tag.trim(), displayVersion(tag),
                        url, name, size);
                }
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Objetos de primeiro nível de um array JSON (respeita strings/aninhados). */
    static List<String> arrayObjects(String s, int openBracket) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        boolean inStr = false, esc = false;
        int objStart = -1;
        for (int i = openBracket; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) {
                if (esc) esc = false;
                else if (c == '\\') esc = true;
                else if (c == '"') inStr = false;
                continue;
            }
            if (c == '"') { inStr = true; continue; }
            if (c == '[' || c == '{') {
                depth++;
                if (c == '{' && depth == 2 && objStart < 0) objStart = i;
            } else if (c == ']' || c == '}') {
                if (c == '}' && depth == 2 && objStart >= 0) {
                    out.add(s.substring(objStart, i + 1));
                    objStart = -1;
                }
                depth--;
                if (depth == 0) break;
            }
        }
        return out;
    }

    /** Valor string de "chave": "valor" a partir de from; null se não achar. */
    static String findStringValue(String s, String key, int from) {
        String needle = "\"" + key + "\"";
        int i = s.indexOf(needle, from);
        if (i < 0) return null;
        int colon = s.indexOf(':', i + needle.length());
        if (colon < 0) return null;
        int j = colon + 1;
        while (j < s.length() && Character.isWhitespace(s.charAt(j))) j++;
        if (j >= s.length() || s.charAt(j) != '"') return null;
        StringBuilder sb = new StringBuilder();
        for (int k = j + 1; k < s.length(); k++) {
            char c = s.charAt(k);
            if (c == '\\' && k + 1 < s.length()) {
                char e = s.charAt(++k);
                switch (e) {
                    case 'n': sb.append('\n'); break;
                    case 't': sb.append('\t'); break;
                    case 'r': sb.append('\r'); break;
                    case 'u':
                        if (k + 4 < s.length()) {
                            try {
                                sb.append((char) Integer.parseInt(
                                    s.substring(k + 1, k + 5), 16));
                                k += 4;
                            } catch (NumberFormatException ignored) { }
                        }
                        break;
                    default: sb.append(e); break;
                }
            } else if (c == '"') {
                return sb.toString();
            } else {
                sb.append(c);
            }
        }
        return null;
    }

    /** Valor numérico inteiro de "chave": 123 a partir de from; -1 se não achar. */
    static long findLongValue(String s, String key, int from) {
        String needle = "\"" + key + "\"";
        int i = s.indexOf(needle, from);
        if (i < 0) return -1;
        int colon = s.indexOf(':', i + needle.length());
        if (colon < 0) return -1;
        int j = colon + 1;
        while (j < s.length() && Character.isWhitespace(s.charAt(j))) j++;
        long n = 0;
        boolean any = false;
        while (j < s.length()) {
            char c = s.charAt(j);
            if (c < '0' || c > '9') break;
            n = n * 10 + (c - '0');
            any = true;
            j++;
        }
        return any ? n : -1;
    }
}
