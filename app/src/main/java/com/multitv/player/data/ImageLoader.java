package com.multitv.player.data;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Carregador de imagens (logos, pôsteres, backdrops) pensado pra NÃO piscar:
 *
 * - Cache em memória (LruCache) + cache em disco (cacheDir do app, teto de
 *   ~80 MB com despejo dos arquivos mais antigos).
 * - Enquanto a imagem não chega, a célula mostra um retângulo escuro ESTÁVEL
 *   (placeholder) — nunca fica branca, nunca muda de tamanho, nunca some.
 * - A mesma URL nunca é baixada duas vezes ao mesmo tempo: quem pede junto
 *   entra na fila de espera da mesma chave e recebe o mesmo bitmap.
 * - Decode limitado ao tamanho da célula (bounds + inSampleSize).
 * - Downloads num pool pequeno (4 threads). SEM disconnect(): keep-alive.
 * - Quando a imagem chega, ela é aplicada DIRETO na view que pediu (sem
 *   notify global de lista) — só aquela célula muda.
 */
public final class ImageLoader {

    private static final ImageLoader INSTANCE = new ImageLoader();

    public static ImageLoader get() {
        return INSTANCE;
    }

    private static final long DISK_CAP = 80L * 1024 * 1024;
    private static final long DISK_TARGET = 64L * 1024 * 1024;
    private static final long FAIL_TTL_MS = 60_000;

    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(memCacheBytes()) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };

    /**
     * Tamanho do cache de imagens em memória: FRAÇÃO do heap do
     * aparelho (1/8), entre 8 MB e 24 MB (correção 1.3). Na 1.2 eram
     * 24 MB fixos — num stick fraco de 32 bits, com heap pequeno,
     * isso disputava com o player e com o catálogo até o sistema
     * matar o app por falta de memória.
     */
    private static int memCacheBytes() {
        long max = Runtime.getRuntime().maxMemory();
        long frac = max / 8;
        if (frac < 8L * 1024 * 1024) frac = 8L * 1024 * 1024;
        if (frac > 24L * 1024 * 1024) frac = 24L * 1024 * 1024;
        return (int) frac;
    }
    /** chave -> views esperando o mesmo download (dedup). */
    private final Map<String, List<ImageView>> waiters = new HashMap<>();
    /** url -> instante da última falha (não martela o servidor). */
    private final Map<String, Long> failures = new ConcurrentHashMap<>();
    private final ColorDrawable placeholder = new ColorDrawable(0xFF16233C);
    private volatile File diskDir = null;
    private int writesSinceCheck = 0;

    private ImageLoader() {
    }

    /** Liga o cache em disco. Chamar uma vez por tela (idempotente). */
    public void init(Context ctx) {
        if (diskDir != null || ctx == null) return;
        try {
            File d = new File(ctx.getApplicationContext().getCacheDir(), "imgcache");
            if (!d.exists()) d.mkdirs();
            if (d.isDirectory()) diskDir = d;
        } catch (Exception ignored) {
        }
    }

    /** Uso geral (detalhes, histórico, logo do player): teto de 720px. */
    public void load(ImageView view, String url) {
        loadInternal(view, url, 720, 720, false);
    }

    /** Grade/lista: decode limitado ao tamanho da célula, em dp. */
    public void loadSized(ImageView view, String url, int wDp, int hDp) {
        loadInternal(view, url, wDp, hDp, false);
    }

    /** Banner: mantém a imagem atual enquanto a próxima não chega (sem flash). */
    public void loadKeepCurrent(ImageView view, String url, int wDp, int hDp) {
        loadInternal(view, url, wDp, hDp, true);
    }

    private void loadInternal(final ImageView view, String url,
                              int wDp, int hDp, final boolean keepCurrent) {
        if (view == null) return;
        if (url == null || url.trim().isEmpty()) {
            view.setTag(null);
            if (!keepCurrent) view.setImageDrawable(placeholder);
            return;
        }
        final String u = url.trim();
        float density = view.getResources().getDisplayMetrics().density;
        final int tw = Math.max(1, Math.round(wDp * density));
        final int th = Math.max(1, Math.round(hDp * density));
        final String key = u + "@" + bucket(tw) + "x" + bucket(th);
        view.setTag(key);
        Bitmap hit = cache.get(key);
        if (hit != null) {
            view.setImageBitmap(hit);
            return;
        }
        if (!keepCurrent) view.setImageDrawable(placeholder);

        synchronized (waiters) {
            List<ImageView> l = waiters.get(key);
            if (l != null) {
                if (!l.contains(view)) l.add(view);
                return; // já tem download dessa chave em voo
            }
            l = new ArrayList<>();
            l.add(view);
            waiters.put(key, l);
        }
        Long failAt = failures.get(u);
        if (failAt != null && System.currentTimeMillis() - failAt < FAIL_TTL_MS) {
            finishWaiters(key, null);
            return;
        }
        pool.execute(() -> {
            Bitmap bmp = null;
            try {
                bmp = loadBitmap(u, tw, th);
            } catch (Throwable t) {
                // Nem um Error (OOM de decode, p.ex.) numa thread de
                // fundo pode derrubar o processo: vira "sem imagem".
                bmp = null;
            }
            if (bmp != null) {
                cache.put(key, bmp);
                failures.remove(u);
            } else {
                failures.put(u, System.currentTimeMillis());
            }
            finishWaiters(key, bmp);
        });
    }

    /** Aplica o bitmap direto nas views que esperam — sem tocar na lista. */
    private void finishWaiters(final String key, final Bitmap bmp) {
        final List<ImageView> targets;
        synchronized (waiters) {
            targets = waiters.remove(key);
        }
        if (targets == null || targets.isEmpty()) return;
        main.post(() -> {
            for (ImageView v : targets) {
                if (bmp != null && key.equals(v.getTag())) {
                    v.setImageBitmap(bmp);
                }
            }
        });
    }

    /** Arredonda pra faixa — chaves próximas compartilham o mesmo bitmap. */
    private static int bucket(int px) {
        if (px <= 96) return 96;
        if (px <= 192) return 192;
        if (px <= 384) return 384;
        if (px <= 768) return 768;
        return 1536;
    }

    private Bitmap loadBitmap(String u, int tw, int th) {
        try {
            byte[] data = readFromDisk(u);
            if (data == null) {
                data = download(u);
                if (data != null) writeToDisk(u, data);
            }
            if (data == null) return null;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            int sample = 1;
            int w = bounds.outWidth, h = bounds.outHeight;
            if (w > 0 && h > 0) {
                while (w / (sample * 2) >= tw && h / (sample * 2) >= th) sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        } catch (Throwable e) {
            // Inclui OutOfMemoryError de um decode patológico: a
            // célula fica com o placeholder, o app fica de pé.
            return null;
        }
    }

    private byte[] download(String u) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(u).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("User-Agent", "MultiTV/1.1");
            conn.setInstanceFollowRedirects(true);
            if (conn.getResponseCode() / 100 != 2) return null;
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 6 * 1024 * 1024) { // teto de 6 MB por imagem
                    in.close();
                    return null;
                }
                bos.write(buf, 0, n);
            }
            in.close();
            return bos.toByteArray();
        } catch (Exception e) {
            return null;
        }
        // sem disconnect(): a conexão volta pro pool (keep-alive)
    }

    // ------------------------------------------------------------ disco

    private File diskFile(String u) {
        File d = diskDir;
        if (d == null) return null;
        return new File(d, sha1(u));
    }

    private byte[] readFromDisk(String u) {
        File f = diskFile(u);
        if (f == null || !f.isFile()) return null;
        try {
            // toca o mtime: o despejo LRU usa lastModified
            f.setLastModified(System.currentTimeMillis());
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[16 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                return bos.toByteArray();
            } finally {
                in.close();
            }
        } catch (Exception e) {
            return null;
        }
    }

    private void writeToDisk(String u, byte[] data) {
        File f = diskFile(u);
        if (f == null) return;
        try {
            File tmp = new File(f.getAbsolutePath() + ".tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(data);
            } finally {
                out.close();
            }
            if (!tmp.renameTo(f)) tmp.delete();
            if (++writesSinceCheck >= 25) {
                writesSinceCheck = 0;
                evictIfNeeded();
            }
        } catch (Exception ignored) {
        }
    }

    private void evictIfNeeded() {
        File d = diskDir;
        if (d == null) return;
        File[] files = d.listFiles();
        if (files == null) return;
        long total = 0;
        for (File f : files) total += f.length();
        if (total <= DISK_CAP) return;
        Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (File f : files) {
            if (total <= DISK_TARGET) break;
            long len = f.length();
            if (f.delete()) total -= len;
        }
    }

    private static String sha1(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] digest = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(s.hashCode());
        }
    }
}
