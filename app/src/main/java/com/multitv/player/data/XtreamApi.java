package com.multitv.player.data;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Cliente da API Xtream Codes (player_api.php).
 * Toda chamada de rede e todo parsing roda em thread de fundo;
 * os callbacks voltam na thread principal.
 */
public final class XtreamApi {

    public interface Callback<T> {
        void onOk(T value);
        void onError(String message);
    }

    /** Tentativas máximas das chamadas comuns (auth/detalhe/EPG) antes de desistir de um 429. */
    private static final int MAX_ATTEMPTS = 6;
    /** A sincronização insiste muito mais: ela retoma sozinha até o servidor liberar. */
    private static final int SYNC_MAX_ATTEMPTS = 60;

    private final String base;
    private final String user;
    private final String pass;
    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private final Handler main = new Handler(Looper.getMainLooper());

    /** Avisado quando o freio 429 faz o app esperar (a UI mostra o estado). */
    private volatile RateLimiter.StatusListener rateLimitListener;

    public void setRateLimitListener(RateLimiter.StatusListener l) {
        this.rateLimitListener = l;
    }

    public XtreamApi(String base, String user, String pass) {
        this.base = normalizeBase(base);
        this.user = user == null ? "" : user.trim();
        this.pass = pass == null ? "" : pass.trim();
    }

    public static String normalizeBase(String raw) {
        if (raw == null) return "";
        String b = raw.trim();
        if (b.isEmpty()) return "";
        if (!b.startsWith("http://") && !b.startsWith("https://")) b = "http://" + b;
        // Tolerância: usuário colou a URL já com o player_api.php no fim
        // (ou com a query) — a base é só esquema+host[:porta][/caminho].
        int apiIdx = b.indexOf("/player_api.php");
        if (apiIdx > 0) b = b.substring(0, apiIdx);
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        return b;
    }

    public String base() { return base; }
    public String username() { return user; }

    // ---------- URLs de stream ----------
    public String liveUrl(int streamId) {
        return base + "/live/" + enc(user) + "/" + enc(pass) + "/" + streamId + ".ts";
    }
    public String movieUrl(int streamId, String ext) {
        String e = (ext == null || ext.isEmpty()) ? "mp4" : ext;
        return base + "/movie/" + enc(user) + "/" + enc(pass) + "/" + streamId + "." + e;
    }
    public String episodeUrl(String episodeId, String ext) {
        String e = (ext == null || ext.isEmpty()) ? "mp4" : ext;
        return base + "/series/" + enc(user) + "/" + enc(pass) + "/" + episodeId + "." + e;
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    // ---------- transporte ----------
    private String apiUrl(String actionAndParams) {
        StringBuilder sb = new StringBuilder();
        sb.append(base).append("/player_api.php?username=").append(enc(user))
          .append("&password=").append(enc(pass));
        if (actionAndParams != null && !actionAndParams.isEmpty()) sb.append('&').append(actionAndParams);
        return sb.toString();
    }

    // ---------- transporte tolerante ----------
    // Redirects seguidos À MÃO, salto a salto (o HttpURLConnection não
    // segue http->https nem troca de host sozinho — painéis/CDNs fazem
    // os dois). Gzip descompactado. Erros classificados pro freio:
    // 429 = RateLimitedException (backoff longo + Retry-After);
    // rede/timeout/5xx = TransientException (backoff curto);
    // os demais códigos HTTP são erro definitivo.

    private static final class Conn {
        final HttpURLConnection conn;
        final int code;

        Conn(HttpURLConnection conn, int code) {
            this.conn = conn;
            this.code = code;
        }
    }

    /** Erro HTTP definitivo (não-2xx, não-429, não-5xx): não adianta retentar. */
    private static final class HttpStatusException extends IOException {
        HttpStatusException(int code) {
            super("HTTP " + code);
        }
    }

    private Conn openFinal(String urlStr, int readTimeoutMs) throws IOException {
        URL url = new URL(urlStr);
        for (int hop = 0; hop <= 5; hop++) {
            HttpURLConnection conn;
            int code;
            try {
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(12000);
                conn.setReadTimeout(readTimeoutMs);
                conn.setRequestProperty("User-Agent", "MultiTV/1.3");
                conn.setRequestProperty("Accept-Encoding", "gzip");
                conn.setInstanceFollowRedirects(false);
                code = conn.getResponseCode();
            } catch (IOException e) {
                throw new TransientException("rede: " + e.getMessage(), e);
            }
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty() || hop == 5) {
                    throw new HttpStatusException(code);
                }
                url = new URL(url, loc);
                continue;
            }
            return new Conn(conn, code);
        }
        throw new IOException("Redirecionamentos demais");
    }

    /** Classifica o código final e devolve o corpo (com gzip desfeito). */
    private InputStream checkedStream(Conn c) throws IOException {
        if (c.code == 429) {
            long ra = RateLimiter.parseRetryAfterMs(
                c.conn.getHeaderField("Retry-After"), System.currentTimeMillis());
            c.conn.disconnect();
            throw new RateLimitedException(ra);
        }
        if (c.code == 500 || c.code == 502 || c.code == 503 || c.code == 504) {
            c.conn.disconnect();
            throw new TransientException("HTTP " + c.code);
        }
        if (c.code / 100 != 2) {
            c.conn.disconnect();
            throw new HttpStatusException(c.code);
        }
        try {
            InputStream in = c.conn.getInputStream();
            if ("gzip".equalsIgnoreCase(c.conn.getContentEncoding())) {
                in = new java.util.zip.GZIPInputStream(in);
            }
            return in;
        } catch (IOException e) {
            throw new TransientException("rede: " + e.getMessage(), e);
        }
    }

    /**
     * Abre um stream de leitura de um endpoint da API — usado pela
     * sincronização do catálogo (parsing em streaming, fora da main thread).
     * Passa pelo freio (RateLimiter): ritmo entre pedidos e retomada
     * automática em 429 e em falhas transitórias. SEM disconnect() de
     * propósito: com keep-alive a conexão volta pro pool e é
     * reaproveitada nas chamadas seguintes. Quem chama fecha o stream.
     */
    public InputStream openApiStream(String actionAndParams) throws IOException {
        try {
            return RateLimiter.shared().execute(
                () -> checkedStream(openFinal(apiUrl(actionAndParams), 60000)),
                SYNC_MAX_ATTEMPTS, rateLimitListener);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e.getMessage() != null ? e.getMessage() : "erro de rede", e);
        }
    }

    private String httpGet(String urlStr) throws Exception {
        return RateLimiter.shared().execute(() -> {
            Conn c = openFinal(urlStr, 30000);
            try {
                InputStream in = checkedStream(c);
                BufferedReader rd = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8));
                StringBuilder out = new StringBuilder();
                char[] buf = new char[8192];
                int n;
                try {
                    while ((n = rd.read(buf)) > 0) out.append(buf, 0, n);
                } catch (IOException e) {
                    throw new TransientException("rede: " + e.getMessage(), e);
                }
                rd.close();
                return out.toString();
            } finally {
                c.conn.disconnect();
            }
        }, MAX_ATTEMPTS, rateLimitListener);
    }

    private <T> void run(CallableBg<T> work, Callback<T> cb) {
        pool.execute(() -> {
            try {
                T v = work.call();
                main.post(() -> cb.onOk(v));
            } catch (Throwable e) {
                // Throwable: um Error de fundo (OOM num parse grande,
                // p.ex.) vira onError — nunca a morte do processo.
                String msg = friendlyError(e);
                main.post(() -> cb.onError(msg));
            }
        });
    }

    private interface CallableBg<T> { T call() throws Exception; }

    private static String friendlyError(Throwable e) {
        String m = e.getMessage();
        if (e instanceof RateLimitedException || (m != null && m.contains("429"))) {
            return "O servidor está limitando os pedidos agora. "
                + "Aguarde um pouco e tente de novo.";
        }
        if (m != null && m.startsWith("HTTP")) return "O servidor respondeu " + m + ".";
        return "Não foi possível falar com o servidor. Confira a URL e a conexão.";
    }

    // ---------- autenticação ----------
    public void authenticate(Callback<Models.AuthInfo> cb) {
        run(() -> {
            String body = httpGet(apiUrl(null));
            JSONObject root = new JSONObject(body);
            JSONObject ui = root.optJSONObject("user_info");
            Models.AuthInfo info = new Models.AuthInfo();
            if (ui == null) { info.authOk = false; return info; }
            info.authOk = ui.optInt("auth", 0) == 1;
            info.username = ui.optString("username", user);
            info.status = ui.optString("status", "");
            info.expDate = ui.optLong("exp_date", 0);
            info.maxConnections = ui.optInt("max_connections", 0);
            info.activeCons = ui.optInt("active_cons", 0);
            return info;
        }, cb);
    }

    // ---------- categorias ----------
    public void liveCategories(Callback<List<Models.Category>> cb) {
        categories("get_live_categories", cb);
    }
    public void vodCategories(Callback<List<Models.Category>> cb) {
        categories("get_vod_categories", cb);
    }
    public void seriesCategories(Callback<List<Models.Category>> cb) {
        categories("get_series_categories", cb);
    }

    private void categories(String action, Callback<List<Models.Category>> cb) {
        run(() -> {
            String body = httpGet(apiUrl("action=" + action));
            JSONArray arr = new JSONArray(body);
            List<Models.Category> out = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                // Item malformado é PULADO — nunca derruba a lista.
                try {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String id = o.optString("category_id");
                    if (id.isEmpty()) continue;
                    out.add(new Models.Category(id, o.optString("category_name")));
                } catch (Exception ignored) {
                }
            }
            return out;
        }, cb);
    }

    // ---------- TV ao vivo ----------
    /** categoryId null/vazio = todos os canais. */
    public void liveStreams(String categoryId, Callback<List<Models.LiveChannel>> cb) {
        String params = "action=get_live_streams";
        if (categoryId != null && !categoryId.isEmpty()) {
            params += "&category_id=" + enc(categoryId);
        }
        final String p = params;
        run(() -> parseLive(httpGet(apiUrl(p))), cb);
    }

    private List<Models.LiveChannel> parseLive(String body) throws Exception {
        JSONArray arr = new JSONArray(body);
        List<Models.LiveChannel> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            try {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                int id = o.optInt("stream_id");
                if (id == 0) continue;
                out.add(new Models.LiveChannel(
                    id,
                    o.optString("name"),
                    o.optString("stream_icon"),
                    o.optString("category_id"),
                    o.optString("epg_channel_id")));
            } catch (Exception ignored) {
                // item ruim pulado
            }
        }
        return out;
    }

    // ---------- filmes ----------
    public void vodStreams(String categoryId, Callback<List<Models.VodItem>> cb) {
        String params = "action=get_vod_streams";
        if (categoryId != null && !categoryId.isEmpty()) {
            params += "&category_id=" + enc(categoryId);
        }
        final String p = params;
        run(() -> {
            JSONArray arr = new JSONArray(httpGet(apiUrl(p)));
            List<Models.VodItem> out = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                try {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    int id = o.optInt("stream_id");
                    if (id == 0) continue;
                    out.add(new Models.VodItem(
                        id,
                        o.optString("name"),
                        o.optString("stream_icon"),
                        o.optString("category_id"),
                        o.optString("container_extension"),
                        o.optString("rating"),
                        extractYear(o.optString("added"))));
                } catch (Exception ignored) {
                    // item ruim pulado
                }
            }
            return out;
        }, cb);
    }

    public void vodInfo(int streamId, Callback<Models.VodInfo> cb) {
        run(() -> {
            String body = httpGet(apiUrl("action=get_vod_info&vod_id=" + streamId));
            JSONObject root = new JSONObject(body);
            JSONObject info = root.optJSONObject("info");
            Models.VodInfo vi = new Models.VodInfo();
            if (info != null) {
                vi.plot = firstNonEmpty(info.optString("plot"), info.optString("description"));
                vi.duration = info.optString("duration");
                String rel = firstNonEmpty(info.optString("releasedate"), info.optString("releaseDate"));
                vi.year = rel.length() >= 4 ? rel.substring(0, 4) : rel;
                vi.rating = info.optString("rating");
                vi.director = info.optString("director");
                vi.cast = info.optString("cast");
                vi.genre = info.optString("genre");
                JSONArray bd = info.optJSONArray("backdrop_path");
                if (bd != null && bd.length() > 0) vi.backdrop = bd.optString(0);
                if (vi.backdrop == null || vi.backdrop.isEmpty()) {
                    vi.backdrop = firstNonEmpty(info.optString("cover_big"), info.optString("movie_image"));
                }
            }
            return vi;
        }, cb);
    }

    // ---------- séries ----------
    public void seriesList(String categoryId, Callback<List<Models.SeriesItem>> cb) {
        String params = "action=get_series";
        if (categoryId != null && !categoryId.isEmpty()) {
            params += "&category_id=" + enc(categoryId);
        }
        final String p = params;
        run(() -> {
            JSONArray arr = new JSONArray(httpGet(apiUrl(p)));
            List<Models.SeriesItem> out = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                try {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    int id = o.optInt("series_id");
                    if (id == 0) continue;
                    String rel = firstNonEmpty(o.optString("releaseDate"), o.optString("release_date"));
                    out.add(new Models.SeriesItem(
                        id,
                        o.optString("name"),
                        o.optString("cover"),
                        o.optString("category_id"),
                        o.optString("rating"),
                        rel.length() >= 4 ? rel.substring(0, 4) : rel,
                        o.optString("plot")));
                } catch (Exception ignored) {
                    // item ruim pulado
                }
            }
            return out;
        }, cb);
    }

    public void seriesInfo(int seriesId, Callback<Models.SeriesInfo> cb) {
        run(() -> {
            String body = httpGet(apiUrl("action=get_series_info&series_id=" + seriesId));
            JSONObject root = new JSONObject(body);
            JSONObject eps = root.optJSONObject("episodes");
            Models.SeriesInfo si = new Models.SeriesInfo();
            if (eps == null) return si;
            List<Integer> seasonNums = new ArrayList<>();
            Iterator<String> keys = eps.keys();
            while (keys.hasNext()) {
                try { seasonNums.add(Integer.parseInt(keys.next())); }
                catch (NumberFormatException ignored) { }
            }
            Collections.sort(seasonNums);
            for (int sn : seasonNums) {
                JSONArray arr = eps.optJSONArray(String.valueOf(sn));
                List<Models.Episode> list = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        try {
                            JSONObject o = arr.optJSONObject(i);
                            if (o == null) continue;
                            String epId = o.optString("id");
                            if (epId.isEmpty()) continue;
                            JSONObject inf = o.optJSONObject("info");
                            String dur = "";
                            if (inf != null) {
                                dur = inf.optString("duration");
                                if (dur.isEmpty()) {
                                    int secs = inf.optInt("duration_secs", 0);
                                    if (secs > 0) dur = (secs / 60) + " min";
                                }
                            }
                            list.add(new Models.Episode(
                                epId,
                                o.optString("title"),
                                sn,
                                o.optInt("episode_num", i + 1),
                                o.optString("container_extension"),
                                dur));
                        } catch (Exception ignored) {
                            // episódio ruim pulado
                        }
                    }
                }
                Collections.sort(list, Comparator.comparingInt(e -> e.episodeNum));
                si.seasons.add(sn);
                si.episodes.add(list);
            }
            return si;
        }, cb);
    }

    // ---------- EPG curto ----------
    public void shortEpg(int streamId, Callback<List<Models.EpgItem>> cb) {
        run(() -> {
            String body = httpGet(apiUrl("action=get_short_epg&stream_id=" + streamId + "&limit=4"));
            JSONObject root = new JSONObject(body);
            JSONArray arr = root.optJSONArray("epg_listings");
            List<Models.EpgItem> out = new ArrayList<>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    try {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) continue;
                        // Título em base64 quebrado/ausente vira "" via
                        // TextCodec — nunca quebra o player nem a barra.
                        out.add(new Models.EpgItem(
                            TextCodec.decode64OrEmpty(o.optString("title")),
                            TextCodec.hhmm(o.optString("start")),
                            TextCodec.hhmm(o.optString("end"))));
                    } catch (Exception ignored) {
                        // item de EPG ruim pulado
                    }
                }
            }
            return out;
        }, cb);
    }


    private static String extractYear(String addedUnix) {
        // get_vod_streams traz "added" como unix; ano confiável vem do get_vod_info.
        return "";
    }

    private static String firstNonEmpty(String a, String b) {
        if (a != null && !a.trim().isEmpty() && !"null".equals(a)) return a;
        if (b != null && !b.trim().isEmpty() && !"null".equals(b)) return b;
        return "";
    }
}
