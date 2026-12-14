package com.multitv.player.data;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/** Modelos de dados do catálogo Xtream. Classes simples, sem dependências. */
public final class Models {

    private Models() {}

    public static final class Category implements Serializable {
        public String id;
        public String name;
        public Category(String id, String name) { this.id = id; this.name = name; }
    }

    public static final class LiveChannel implements Serializable {
        public int streamId;
        public String name;
        public String icon;
        public String categoryId;
        public String epgChannelId;
        public LiveChannel(int streamId, String name, String icon, String categoryId, String epgChannelId) {
            this.streamId = streamId; this.name = name; this.icon = icon;
            this.categoryId = categoryId; this.epgChannelId = epgChannelId;
        }
    }

    /** Grupo multi-rate: mesmo canal em várias qualidades. */
    public static final class ChannelGroup implements Serializable {
        public String baseName;
        public List<LiveChannel> variants = new ArrayList<>();
        /** Índice da variante padrão (a de melhor compromisso, ex.: HD). */
        public int defaultIndex = 0;
        public LiveChannel defaultChannel() { return variants.get(defaultIndex); }
        public boolean isMultiRate() { return variants.size() > 1; }
    }

    public static final class VodItem implements Serializable {
        public int streamId;
        public String name;
        public String icon;
        public String categoryId;
        public String containerExtension;
        public String rating;
        public String year;
        public VodItem(int streamId, String name, String icon, String categoryId,
                       String containerExtension, String rating, String year) {
            this.streamId = streamId; this.name = name; this.icon = icon;
            this.categoryId = categoryId; this.containerExtension = containerExtension;
            this.rating = rating; this.year = year;
        }
    }

    public static final class VodInfo {
        public String plot;
        public String duration;
        public String year;
        public String rating;
        public String backdrop;
        public String director;
        public String cast;
        public String genre;
    }

    public static final class SeriesItem implements Serializable {
        public int seriesId;
        public String name;
        public String cover;
        public String categoryId;
        public String rating;
        public String year;
        public String plot;
        public SeriesItem(int seriesId, String name, String cover, String categoryId,
                          String rating, String year, String plot) {
            this.seriesId = seriesId; this.name = name; this.cover = cover;
            this.categoryId = categoryId; this.rating = rating; this.year = year; this.plot = plot;
        }
    }

    public static final class Episode implements Serializable {
        public String id;
        public String title;
        public int season;
        public int episodeNum;
        public String containerExtension;
        public String duration;
        public Episode(String id, String title, int season, int episodeNum,
                       String containerExtension, String duration) {
            this.id = id; this.title = title; this.season = season; this.episodeNum = episodeNum;
            this.containerExtension = containerExtension; this.duration = duration;
        }
    }

    public static final class SeriesInfo {
        public List<Integer> seasons = new ArrayList<>();
        /** episodes.get(i) corresponde a seasons.get(i). */
        public List<List<Episode>> episodes = new ArrayList<>();
    }

    public static final class EpgItem {
        public String title;
        public String start;   // "HH:mm"
        public String end;     // "HH:mm"
        public EpgItem(String title, String start, String end) {
            this.title = title; this.start = start; this.end = end;
        }
    }

    public static final class AuthInfo {
        public String username;
        public String status;
        public long expDate;        // unix segundos, 0 = sem data
        public int maxConnections;
        public int activeCons;
        public boolean authOk;
    }

    /**
     * Posição de reprodução salva ("continuar de onde parou").
     * kind: "movie" (filme) ou "episode" (episódio de série).
     * key: chave única — "movie:<streamId>" ou "episode:<episodeId>".
     * playUrl/fav* guardam tudo que o player precisa para reabrir o item
     * direto da tela Início, sem passar pelo detalhe.
     */
    public static final class ResumeEntry implements Serializable {
        public String key;
        public String kind;
        public int contentId;       // streamId (filme) ou seriesId (episódio)
        public String title;
        public String image;
        public String playUrl;
        public String favKind;
        public int favId;
        public String favExtra;
        public long positionMs;
        public long durationMs;
        public long updatedAtMs;

        public ResumeEntry() { }

        public ResumeEntry(String key, String kind, int contentId, String title,
                           String image, String playUrl, String favKind, int favId,
                           String favExtra, long positionMs, long durationMs,
                           long updatedAtMs) {
            this.key = key; this.kind = kind; this.contentId = contentId;
            this.title = title; this.image = image; this.playUrl = playUrl;
            this.favKind = favKind; this.favId = favId; this.favExtra = favExtra;
            this.positionMs = positionMs; this.durationMs = durationMs;
            this.updatedAtMs = updatedAtMs;
        }

        /** Fração assistida 0..1 (0 se a duração for desconhecida). */
        public double fraction() {
            if (durationMs <= 0) return 0;
            double f = (double) positionMs / (double) durationMs;
            return f < 0 ? 0 : (f > 1 ? 1 : f);
        }
    }

    /**
     * Registro do histórico de verdade ("o que foi assistido e quando").
     * kind: "live" (canal), "movie" (filme) ou "episode" (episódio).
     * key: "live:<streamId>", "movie:<streamId>" ou "episode:<episodeId>".
     * parentName: nome da série (só episódios) — é o que reabre o detalhe.
     */
    public static final class HistoryEntry implements Serializable {
        public String key;
        public String kind;
        public int contentId;       // streamId (canal/filme) ou seriesId (episódio)
        public String title;        // nome exibido (episódio: nome completo do episódio)
        public String parentName;
        public String image;
        public String favKind;
        public int favId;
        public String favExtra;
        public long watchedAtMs;

        public HistoryEntry() { }

        public HistoryEntry(String key, String kind, int contentId, String title,
                            String parentName, String image, String favKind, int favId,
                            String favExtra, long watchedAtMs) {
            this.key = key; this.kind = kind; this.contentId = contentId;
            this.title = title; this.parentName = parentName; this.image = image;
            this.favKind = favKind; this.favId = favId; this.favExtra = favExtra;
            this.watchedAtMs = watchedAtMs;
        }
    }

    /** Item de favorito / histórico persistido. kind: "live", "movie", "series" */
    public static final class SavedItem implements Serializable {
        public String kind;
        public int id;              // streamId / seriesId
        public String name;
        public String image;
        public String extra;        // containerExtension (filme) — não usado nos demais
        public SavedItem(String kind, int id, String name, String image, String extra) {
            this.kind = kind; this.id = id; this.name = name; this.image = image; this.extra = extra;
        }
    }
}
