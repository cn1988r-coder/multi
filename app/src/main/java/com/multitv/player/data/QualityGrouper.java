package com.multitv.player.data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Agrupamento multi-rate (Java puro, sem Android — testável em JVM).
 *
 * Canais do Xtream costumam vir como entradas separadas por qualidade:
 * "Globo HD", "Globo FHD", "Globo SD", "Globo 4K", "Globo UHD".
 * Este agrupador junta as variantes pelo nome-base (sem o sufixo de
 * qualidade) preservando a ordem de aparição no catálogo.
 */
public final class QualityGrouper {

    private QualityGrouper() {}

    /** Qualidades reconhecidas e seu posto (maior = melhor). */
    private static final String[][] QUALITIES = {
        {"SD", "1"},
        {"HD", "2"},
        {"FHD", "3"},
        {"4K", "4"},
        {"UHD", "4"},
    };

    /**
     * Sufixo de qualidade no FIM do nome, com separadores comuns:
     * espaço, "|", "-", ":", colchetes ou parênteses.
     * Ex.: "Globo HD", "Globo | FHD", "Globo [4K]", "Globo (SD)", "Globo - UHD"
     */
    private static final Pattern SUFFIX = Pattern.compile(
        "(?i)[\\s\\|\\-:\\u2013]*[\\[\\(]?\\b(SD|HD|FHD|4K|UHD)\\b[\\]\\)]?\\s*$");

    /** Qualidade colada sem separador no fim, ex.: "CanalHD" — só aceita se sobrar base. */
    private static final Pattern GLUED = Pattern.compile("(?i)(SD|HD|FHD|4K|UHD)$");

    /** Resultado da análise de um nome. */
    public static final class Parsed {
        public final String base;
        public final String quality; // null se não houver sufixo
        public final int rank;       // 0 = sem qualidade declarada
        Parsed(String base, String quality, int rank) {
            this.base = base; this.quality = quality; this.rank = rank;
        }
    }

    private static int rankOf(String q) {
        for (String[] pair : QUALITIES) {
            if (pair[0].equals(q)) return Integer.parseInt(pair[1]);
        }
        return 0;
    }

    /** Extrai nome-base e qualidade de um nome de canal. */
    public static Parsed parse(String rawName) {
        if (rawName == null) return new Parsed("", null, 0);
        String name = rawName.trim().replaceAll("\\s+", " ");
        Matcher m = SUFFIX.matcher(name);
        if (m.find()) {
            String q = m.group(1).toUpperCase(Locale.US);
            String base = name.substring(0, m.start()).trim();
            // Remove separador que tenha sobrado no fim da base ("Globo |" -> "Globo")
            base = base.replaceAll("[\\|\\-:\\u2013]+$", "").trim();
            if (!base.isEmpty()) return new Parsed(base, q, rankOf(q));
        }
        // Forma colada: "EsporteHD" — exige base com pelo menos 3 caracteres
        Matcher g = GLUED.matcher(name);
        if (g.find()) {
            String q = g.group(1).toUpperCase(Locale.US);
            String base = name.substring(0, g.start()).trim();
            if (base.length() >= 3) return new Parsed(base, q, rankOf(q));
        }
        return new Parsed(name, null, 0);
    }

    /** Chave de agrupamento: base normalizada (maiúsculas, espaços simples). */
    public static String keyOf(String base) {
        return base.trim().replaceAll("\\s+", " ").toUpperCase(Locale.US);
    }

    /**
     * Agrupa os canais. Mantém a ordem de primeira aparição de cada grupo.
     * A variante padrão é a de posto mais próximo de HD (2): prefere HD;
     * sem HD, a melhor disponível até FHD; senão a primeira.
     */
    public static List<Models.ChannelGroup> group(List<Models.LiveChannel> channels) {
        Map<String, Models.ChannelGroup> map = new LinkedHashMap<>();
        Map<String, List<Integer>> ranks = new LinkedHashMap<>();
        for (Models.LiveChannel ch : channels) {
            Parsed p = parse(ch.name);
            String key = keyOf(p.base);
            Models.ChannelGroup grp = map.get(key);
            if (grp == null) {
                grp = new Models.ChannelGroup();
                grp.baseName = p.base;
                map.put(key, grp);
                ranks.put(key, new ArrayList<Integer>());
            }
            grp.variants.add(ch);
            ranks.get(key).add(p.rank);
        }
        for (Map.Entry<String, Models.ChannelGroup> e : map.entrySet()) {
            List<Integer> r = ranks.get(e.getKey());
            e.getValue().defaultIndex = chooseDefault(r);
        }
        return new ArrayList<>(map.values());
    }

    static int chooseDefault(List<Integer> ranks) {
        // 1) HD exato
        for (int i = 0; i < ranks.size(); i++) if (ranks.get(i) == 2) return i;
        // 2) melhor posto <= 3 (FHD, depois SD/1, depois sem qualidade/0)
        int best = -1, bestRank = -1;
        for (int i = 0; i < ranks.size(); i++) {
            int r = ranks.get(i);
            if (r <= 3 && r > bestRank) { bestRank = r; best = i; }
        }
        if (best >= 0) return best;
        // 3) qualquer uma (ex.: só 4K)
        return 0;
    }
}
