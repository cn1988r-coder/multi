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
 * Histórico de verdade: o que foi assistido (canal, filme, episódio)
 * e QUANDO — gravado pelo player a cada reprodução, no mesmo espírito
 * da loja de posições (arquivo próprio, binário, Java puro/testável).
 *
 * Regras:
 *  - um registro por item (chave única): assistir de novo move o item
 *    pro topo com a data/hora nova (sem duplicar);
 *  - lista ordenada do mais recente pro mais antigo;
 *  - no máximo MAX_ITEMS registros (os mais recentes ficam).
 *
 * Gravação atômica (temporário + rename), métodos synchronized.
 */
public final class HistoryStore {

    public static final int MAX_ITEMS = 60;

    private static final int FORMAT_VERSION = 1;

    private final File file;
    private List<Models.HistoryEntry> cache; // null = ainda não carregou

    public HistoryStore(File file) {
        this.file = file;
    }

    /** Registra uma reprodução agora (deduplica pela chave e vai pro topo). */
    public synchronized void record(Models.HistoryEntry e) {
        if (e == null || e.key == null || e.key.isEmpty()) return;
        load();
        removeInternal(e.key);
        cache.add(e);
        sortAndTrim();
        save();
    }

    /** Histórico completo, do mais recente pro mais antigo. */
    public synchronized List<Models.HistoryEntry> list() {
        load();
        return new ArrayList<>(cache);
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
                Comparator.comparingLong((Models.HistoryEntry e) -> e.watchedAtMs).reversed());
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
                Models.HistoryEntry e = new Models.HistoryEntry();
                e.key = in.readUTF();
                e.kind = in.readUTF();
                e.contentId = in.readInt();
                e.title = in.readUTF();
                e.parentName = in.readUTF();
                e.image = in.readUTF();
                e.favKind = in.readUTF();
                e.favId = in.readInt();
                e.favExtra = in.readUTF();
                e.watchedAtMs = in.readLong();
                cache.add(e);
            }
            sortAndTrim();
        } catch (IOException | RuntimeException ignored) {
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
                for (Models.HistoryEntry e : cache) {
                    out.writeUTF(e.key == null ? "" : e.key);
                    out.writeUTF(e.kind == null ? "" : e.kind);
                    out.writeInt(e.contentId);
                    out.writeUTF(e.title == null ? "" : e.title);
                    out.writeUTF(e.parentName == null ? "" : e.parentName);
                    out.writeUTF(e.image == null ? "" : e.image);
                    out.writeUTF(e.favKind == null ? "" : e.favKind);
                    out.writeInt(e.favId);
                    out.writeUTF(e.favExtra == null ? "" : e.favExtra);
                    out.writeLong(e.watchedAtMs);
                }
            }
            if (!tmp.renameTo(file)) {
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
