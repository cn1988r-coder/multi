package com.multitv.player.data;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Posições de reprodução ("continuar de onde parou") — armazenamento
 * NOVO e SEPARADO do catálogo (arquivo próprio, formato binário
 * simples, Java puro: testável em JVM).
 *
 * Regras:
 *  - um registro por item (chave única), o mais recente primeiro;
 *  - no máximo MAX itens (os mais recentes ficam);
 *  - item com mais de 95% assistido é considerado terminado e SAI
 *    da lista (a regra vale ao gravar e ao ler);
 *  - posição zero/negativa não é gravada.
 *
 * A gravação é atômica (arquivo temporário + rename), como no catálogo.
 * Todos os métodos públicos são synchronized.
 */
public final class ResumeStore {

    public static final int MAX_ITEMS = 20;
    /** Acima desta fração, o item é "terminado" e sai da lista. */
    public static final double FINISHED_FRACTION = 0.95;

    private static final int FORMAT_VERSION = 1;

    private final File file;
    private List<Models.ResumeEntry> cache; // null = ainda não carregou

    public ResumeStore(File file) {
        this.file = file;
    }

    /** true se a posição já conta como "terminou de assistir". */
    public static boolean isFinished(long positionMs, long durationMs) {
        if (durationMs <= 0 || positionMs <= 0) return false;
        return (double) positionMs / (double) durationMs > FINISHED_FRACTION;
    }

    /**
     * Grava/atualiza a posição de um item. Se a posição já passou de
     * 95% da duração, o item é REMOVIDO (terminou). Retorna true se o
     * item ficou na lista.
     */
    public synchronized boolean put(Models.ResumeEntry e) {
        if (e == null || e.key == null || e.key.isEmpty()) return false;
        load();
        if (e.positionMs <= 0 || isFinished(e.positionMs, e.durationMs)) {
            boolean removed = removeInternal(e.key);
            if (removed) save();
            return false;
        }
        removeInternal(e.key);
        cache.add(e);
        sortAndTrim();
        save();
        return true;
    }

    /** Remove um item (ex.: reprodução chegou ao fim). */
    public synchronized void remove(String key) {
        if (key == null) return;
        load();
        if (removeInternal(key)) save();
    }

    /** Posição salva de um item, ou null (também some se já terminou). */
    public synchronized Models.ResumeEntry get(String key) {
        if (key == null) return null;
        load();
        for (Models.ResumeEntry e : cache) {
            if (e.key.equals(key)) {
                return isFinished(e.positionMs, e.durationMs) ? null : e;
            }
        }
        return null;
    }

    /** Lista "Continuar assistindo": mais recentes primeiro, sem terminados. */
    public synchronized List<Models.ResumeEntry> list() {
        load();
        List<Models.ResumeEntry> out = new ArrayList<>();
        for (Models.ResumeEntry e : cache) {
            if (!isFinished(e.positionMs, e.durationMs)) out.add(e);
        }
        return out;
    }

    public synchronized void clear() {
        cache = new ArrayList<>();
        save();
    }

    // ------------------------------------------------------------ interno

    private boolean removeInternal(String key) {
        for (int i = cache.size() - 1; i >= 0; i--) {
            if (cache.get(i).key.equals(key)) {
                cache.remove(i);
                return true;
            }
        }
        return false;
    }

    private void sortAndTrim() {
        Collections.sort(cache,
                Comparator.comparingLong((Models.ResumeEntry e) -> e.updatedAtMs).reversed());
        while (cache.size() > MAX_ITEMS) cache.remove(cache.size() - 1);
    }

    private void load() {
        if (cache != null) return;
        cache = new ArrayList<>();
        if (file == null || !file.isFile()) return;
        try (DataInputStream in = new DataInputStream(
                new BufferedInputStream(new FileInputStream(file)))) {
            int version = in.readInt();
            if (version != FORMAT_VERSION) return;
            int count = in.readInt();
            for (int i = 0; i < count; i++) {
                Models.ResumeEntry e = new Models.ResumeEntry();
                e.key = in.readUTF();
                e.kind = in.readUTF();
                e.contentId = in.readInt();
                e.title = in.readUTF();
                e.image = in.readUTF();
                e.playUrl = in.readUTF();
                e.favKind = in.readUTF();
                e.favId = in.readInt();
                e.favExtra = in.readUTF();
                e.positionMs = in.readLong();
                e.durationMs = in.readLong();
                e.updatedAtMs = in.readLong();
                cache.add(e);
            }
            sortAndTrim();
        } catch (IOException | RuntimeException ignored) {
            // Arquivo corrompido/ilegível: começa vazio, sem travar o app.
            cache = new ArrayList<>();
        }
    }

    private void save() {
        if (file == null) return;
        try {
            File parent = file.getParentFile();
            if (parent != null) parent.mkdirs();
            File tmp = new File(file.getPath() + ".tmp");
            try (DataOutputStream out = new DataOutputStream(
                    new BufferedOutputStream(new FileOutputStream(tmp)))) {
                out.writeInt(FORMAT_VERSION);
                out.writeInt(cache.size());
                for (Models.ResumeEntry e : cache) {
                    out.writeUTF(e.key == null ? "" : e.key);
                    out.writeUTF(e.kind == null ? "" : e.kind);
                    out.writeInt(e.contentId);
                    out.writeUTF(e.title == null ? "" : e.title);
                    out.writeUTF(e.image == null ? "" : e.image);
                    out.writeUTF(e.playUrl == null ? "" : e.playUrl);
                    out.writeUTF(e.favKind == null ? "" : e.favKind);
                    out.writeInt(e.favId);
                    out.writeUTF(e.favExtra == null ? "" : e.favExtra);
                    out.writeLong(e.positionMs);
                    out.writeLong(e.durationMs);
                    out.writeLong(e.updatedAtMs);
                }
            }
            if (!tmp.renameTo(file)) {
                // rename falhou (fs exótico): copia por cima
                try (FileInputStream in = new FileInputStream(tmp);
                     FileOutputStream out = new FileOutputStream(file)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                tmp.delete();
            }
        } catch (IOException ignored) {
        }
    }
}
