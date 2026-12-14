package com.multitv.player.data;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Ingestão das respostas do Xtream para o CatalogStore, em streaming
 * (Java puro, testável em JVM): lê o array JSON objeto a objeto via
 * JsonPull e grava no StageWriter da categoria, em lotes internos.
 * A categoria gravada em cada registro é a categoria PEDIDA (a da
 * lista de categorias), não a que vem no JSON do item.
 */
public final class SyncIngest {

    private SyncIngest() {}

    public interface Progress {
        void onItems(int totalSoFar);
    }

    public static List<Models.Category> parseCategories(InputStream in) throws IOException {
        List<Models.Category> out = new ArrayList<>();
        JsonPull p = new JsonPull(in);
        try {
            p.beginArray();
            while (p.hasNext()) {
                Map<String, String> m = p.nextObject();
                String id = s(m, "category_id");
                if (!id.isEmpty()) {
                    out.add(new Models.Category(id, s(m, "category_name")));
                }
            }
        } finally {
            p.close();
        }
        return out;
    }

    public static int ingestLive(InputStream in, CatalogStore.StageWriter w,
                                 String catId, Progress progress) throws IOException {
        JsonPull p = new JsonPull(in);
        int n = 0;
        try {
            p.beginArray();
            while (p.hasNext()) {
                Map<String, String> m = p.nextObject();
                int id = i(m, "stream_id");
                if (id == 0) continue;
                w.addLive(new Models.LiveChannel(
                    id, s(m, "name"), s(m, "stream_icon"), catId,
                    s(m, "epg_channel_id")), catId);
                n++;
                if (progress != null && n % 500 == 0) progress.onItems(n);
            }
        } finally {
            p.close();
        }
        if (progress != null) progress.onItems(n);
        return n;
    }

    public static int ingestVod(InputStream in, CatalogStore.StageWriter w,
                                String catId, Progress progress) throws IOException {
        JsonPull p = new JsonPull(in);
        int n = 0;
        try {
            p.beginArray();
            while (p.hasNext()) {
                Map<String, String> m = p.nextObject();
                int id = i(m, "stream_id");
                if (id == 0) continue;
                w.addVod(new Models.VodItem(
                    id, s(m, "name"), s(m, "stream_icon"), catId,
                    s(m, "container_extension"), s(m, "rating"), ""), catId);
                n++;
                if (progress != null && n % 500 == 0) progress.onItems(n);
            }
        } finally {
            p.close();
        }
        if (progress != null) progress.onItems(n);
        return n;
    }

    public static int ingestSeries(InputStream in, CatalogStore.StageWriter w,
                                   String catId, Progress progress) throws IOException {
        JsonPull p = new JsonPull(in);
        int n = 0;
        try {
            p.beginArray();
            while (p.hasNext()) {
                Map<String, String> m = p.nextObject();
                int id = i(m, "series_id");
                if (id == 0) continue;
                String rel = firstNonEmpty(s(m, "releaseDate"), s(m, "release_date"));
                String year = rel.length() >= 4 ? rel.substring(0, 4) : rel;
                w.addSeries(new Models.SeriesItem(
                    id, s(m, "name"), s(m, "cover"), catId,
                    s(m, "rating"), year, s(m, "plot")), catId);
                n++;
                if (progress != null && n % 500 == 0) progress.onItems(n);
            }
        } finally {
            p.close();
        }
        if (progress != null) progress.onItems(n);
        return n;
    }

    private static String s(Map<String, String> m, String key) {
        String v = m.get(key);
        return v == null ? "" : v;
    }

    private static int i(Map<String, String> m, String key) {
        try { return Integer.parseInt(s(m, key).trim()); }
        catch (Exception e) { return 0; }
    }

    private static String firstNonEmpty(String a, String b) {
        if (a != null && !a.trim().isEmpty() && !"null".equals(a)) return a;
        if (b != null && !b.trim().isEmpty() && !"null".equals(b)) return b;
        return "";
    }
}
