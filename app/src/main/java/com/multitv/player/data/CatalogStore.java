package com.multitv.player.data;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * Catálogo local em arquivos indexados (Java puro, sem Android —
 * testável em JVM com catálogos grandes).
 *
 * Estrutura no diretório do catálogo:
 *   live.dat / vod.dat / series.dat — registros em quadros
 *       [int tamanho][payload], agrupados por categoria.
 *   live.idx / vod.idx / series.idx — índice pré-computado da seção
 *       (id, offset, categoria, nome dobrado por registro), gravado
 *       pela sincronização na promoção da seção. Sem ele (catálogo
 *       vindo de versão antiga), o índice é montado por varredura
 *       sequencial bufferizada e o .idx é gravado pra próxima vez.
 *   featured_vod.dat — destaques da Início pré-computados na sync.
 *   cats_live.dat / cats_vod.dat / cats_series.dat — categorias.
 *   meta.properties — conta, último sync, geração de cada seção.
 *   Arquivos de staging de uma sincronização (run): partes por
 *       categoria p_<run>_<seção>_<cat>.part, promovidas de uma vez
 *       (rename) quando a seção termina — o arquivo visível é sempre
 *       íntegro: ou o antigo completo, ou o novo completo.
 *
 * CONCORRÊNCIA (correção 1.3 — a 1.2 travava a lista de itens):
 * as consultas NÃO usam o monitor global da classe. Cada seção tem um
 * snapshot de índice publicado (volatile): a consulta pega o snapshot
 * e lê os registros por FileChannel com leitura POSICIONAL (thread-
 * safe, sem seek, sem lock). A escrita da sync (staging, promoção)
 * usa uma trava própria (writeLock) que as consultas nunca pegam —
 * leitura nunca espera a sync, nem durante a concatenação da seção.
 * A promoção só invalida o snapshot no fim; quem está lendo o snapshot
 * antigo continua lendo o arquivo antigo (o rename troca o caminho,
 * não o inode aberto) até soltar a referência.
 *
 * Os métodos de consulta devem ser chamados fora da thread principal.
 */
public final class CatalogStore {

    public static final String SEC_LIVE = "live";
    public static final String SEC_VOD = "vod";
    public static final String SEC_SERIES = "series";
    public static final String[] SECTIONS = {SEC_LIVE, SEC_VOD, SEC_SERIES};

    private static final long STALE_MS = 12L * 60 * 60 * 1000;
    private static final int BATCH = 400;
    private static final int IDX_MAGIC = 0x4D494458; // "MIDX"
    private static final int MAX_PAYLOAD = 8 * 1024 * 1024;
    private static final int FEATURED_KEEP = 24;

    private final File dir;
    private final Properties meta = new Properties();
    private boolean metaLoaded;

    /** Trava dos dados de conta/meta (operações curtas, sem I/O grande). */
    private final Object metaLock = new Object();
    /** Trava SOMENTE do caminho de escrita da sync (staging/promoção). */
    private final Object writeLock = new Object();
    /** Trava do cache de categorias (arquivo pequeno). */
    private final Object catsLock = new Object();

    // ---------------- snapshots de índice por seção ----------------

    private static final class Index {
        int[] ids = new int[0];
        String[] norms = new String[0];
        long[] offsets = new long[0];
        Map<String, int[]> byCat = new LinkedHashMap<>();
        /** (id sem sinal << 32) | rec, ordenado — busca por id em O(log n). */
        long[] packed = new long[0];
        FileChannel channel;
        Object keepAlive; // FileInputStream dono do canal
        private int refs;
        private boolean retired;

        synchronized boolean retain() {
            if (retired) return false;
            refs++;
            return true;
        }

        synchronized void release() {
            if (--refs == 0 && retired) closeChannel();
        }

        synchronized void retire() {
            retired = true;
            if (refs == 0) closeChannel();
        }

        private void closeChannel() {
            if (channel != null) {
                try { channel.close(); } catch (IOException ignored) { }
                channel = null;
            }
            keepAlive = null;
        }

        int size() { return ids.length; }
    }

    private static final class SectionState {
        volatile Index index;
        volatile int indexGen = -1;
        final Object loadLock = new Object();
    }

    private final Map<String, SectionState> states = new HashMap<>();
    private final Map<String, List<Models.Category>> catsCache = new HashMap<>();
    private final Map<String, Integer> catsCacheGen = new HashMap<>();

    /** Última busca (seção+consulta+geração): count e páginas dividem UM scan. */
    private static final class SearchHit {
        final String section;
        final String query;
        final int gen;
        final int[] recs;

        SearchHit(String section, String query, int gen, int[] recs) {
            this.section = section;
            this.query = query;
            this.gen = gen;
            this.recs = recs;
        }
    }

    private volatile SearchHit lastSearch;
    private volatile Thread warmThread;

    public CatalogStore(File dir) {
        this.dir = dir;
        for (String s : SECTIONS) states.put(s, new SectionState());
    }

    private SectionState state(String section) {
        SectionState st = states.get(section);
        if (st == null) throw new IllegalArgumentException("seção: " + section);
        return st;
    }

    /**
     * Aquece os índices das três seções numa thread de fundo de baixa
     * prioridade (chamado na abertura das telas): quando o usuário
     * toca numa categoria, o snapshot já está pronto e a primeira
     * página sai na hora. Nunca segura trava de consulta.
     */
    public void warmUp() {
        Thread t = warmThread;
        if (t != null && t.isAlive()) return;
        t = new Thread(() -> {
            for (String s : SECTIONS) {
                try { index(s); } catch (IOException ignored) { }
                try { categories(s); } catch (Exception ignored) { }
            }
        }, "catalog-warmup");
        t.setDaemon(true);
        t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 2));
        warmThread = t;
        t.start();
    }

    // ================= meta / conta =================

    private void loadMeta() {
        if (metaLoaded) return;
        metaLoaded = true;
        File f = new File(dir, "meta.properties");
        if (f.isFile()) {
            try (FileInputStream in = new FileInputStream(f)) {
                meta.load(in);
            } catch (IOException ignored) { }
        }
    }

    private void saveMeta() {
        try {
            dir.mkdirs();
            File tmp = new File(dir, "meta.properties.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                meta.store(out, "multitv catalog");
            }
            rename(tmp, new File(dir, "meta.properties"));
        } catch (IOException ignored) { }
    }

    /** Vincula a conta; se for outra conta, apaga o catálogo anterior. */
    public void bindAccount(String accountKey) {
        boolean wipe;
        synchronized (metaLock) {
            loadMeta();
            wipe = !meta.getProperty("account", "").equals(accountKey);
            if (wipe) {
                meta.setProperty("account", accountKey);
                meta.setProperty("lastSync", "0");
            }
        }
        if (wipe) {
            wipeFiles();
            synchronized (metaLock) {
                for (String s : SECTIONS) meta.remove("gen." + s);
                saveMeta();
            }
        }
    }

    public String accountKey() {
        synchronized (metaLock) {
            loadMeta();
            return meta.getProperty("account", "");
        }
    }

    public long lastSyncMillis() {
        synchronized (metaLock) {
            loadMeta();
            try { return Long.parseLong(meta.getProperty("lastSync", "0")); }
            catch (NumberFormatException e) { return 0; }
        }
    }

    public boolean isStale() {
        long last = lastSyncMillis();
        return last == 0 || System.currentTimeMillis() - last > STALE_MS;
    }

    /** true se há algum arquivo de seção com registros. */
    public boolean hasData() {
        for (String s : SECTIONS) {
            File f = new File(dir, s + ".dat");
            if (f.isFile() && f.length() > 0) return true;
        }
        return false;
    }

    public int generation(String section) {
        synchronized (metaLock) {
            loadMeta();
            try { return Integer.parseInt(meta.getProperty("gen." + section, "0")); }
            catch (NumberFormatException e) { return 0; }
        }
    }

    public void wipe() {
        wipeFiles();
        synchronized (metaLock) {
            loadMeta();
            meta.setProperty("lastSync", "0");
            for (String s : SECTIONS) meta.remove("gen." + s);
            saveMeta();
        }
    }

    private void wipeFiles() {
        invalidateAllSnapshots();
        synchronized (catsLock) {
            catsCache.clear();
            catsCacheGen.clear();
        }
        lastSearch = null;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (!f.getName().equals("meta.properties")) f.delete();
            }
        }
    }

    private void invalidateAllSnapshots() {
        for (String s : SECTIONS) invalidateSnapshot(s);
    }

    /** Aposenta o snapshot atual da seção (a próxima consulta recarrega). */
    private void invalidateSnapshot(String section) {
        SectionState st = state(section);
        synchronized (st.loadLock) {
            Index old = st.index;
            st.index = null;
            st.indexGen = -1;
            if (old != null) old.retire();
        }
        SearchHit h = lastSearch;
        if (h != null && h.section.equals(section)) lastSearch = null;
    }

    // ================= sincronização (staging) =================

    private File runPropsFile() { return new File(dir, "run.properties"); }

    /**
     * Retorna o runId da sincronização em andamento (retomada) ou
     * cria um novo se não houver nenhuma pendente.
     */
    public String beginRun() {
        synchronized (writeLock) {
            dir.mkdirs();
            File f = runPropsFile();
            if (f.isFile()) {
                Properties p = new Properties();
                try (FileInputStream in = new FileInputStream(f)) {
                    p.load(in);
                    String id = p.getProperty("runId", "");
                    if (!id.isEmpty()) return id;
                } catch (IOException ignored) { }
            }
            String id = String.valueOf(System.currentTimeMillis());
            Properties p = new Properties();
            p.setProperty("runId", id);
            try (FileOutputStream out = new FileOutputStream(f)) {
                p.store(out, "sync run");
            } catch (IOException ignored) { }
            return id;
        }
    }

    private File doneFile(String runId) { return new File(dir, "done_" + runId + ".txt"); }

    /** Chamado com writeLock já adquirido ou sem concorrência de staging. */
    private void markDoneLocked(String runId, String section, String catId) {
        try (FileOutputStream out = new FileOutputStream(doneFile(runId), true)) {
            out.write((section + "|" + catId + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException ignored) { }
    }

    private void markDone(String runId, String section, String catId) {
        synchronized (writeLock) {
            markDoneLocked(runId, section, catId);
        }
    }

    private boolean isMarkedDone(String runId, String section, String catId) {
        File f = doneFile(runId);
        if (!f.isFile()) return false;
        String needle = section + "|" + catId;
        try (BufferedInputStream in = new BufferedInputStream(new FileInputStream(f))) {
            String all = new String(readAll(in), StandardCharsets.UTF_8);
            for (String line : all.split("\n")) {
                if (line.trim().equals(needle)) return true;
            }
        } catch (IOException ignored) { }
        return false;
    }

    public boolean isCategoryDone(String runId, String section, String catId) {
        synchronized (writeLock) {
            return isMarkedDone(runId, section, catId);
        }
    }

    public boolean isSectionDone(String runId, String section) {
        synchronized (writeLock) {
            return isMarkedDone(runId, section, "*");
        }
    }

    private File partFile(String runId, String section, String catId) {
        return new File(dir, "p_" + runId + "_" + section + "_" + catId + ".part");
    }

    /**
     * Gravador de uma categoria (ou das categorias de um tipo).
     * Escreve num arquivo temporário; ao fechar, promove a parte e
     * marca a categoria como concluída no run (retomada sem duplicar).
     */
    public final class StageWriter {
        private final String runId;
        private final String section;
        private final String catId;
        private final File tmp;
        private FileOutputStream fos;
        private DataOutputStream out;
        private final ByteArrayOutputStream batch = new ByteArrayOutputStream();
        private final DataOutputStream batchOut = new DataOutputStream(batch);
        private int inBatch;
        private int count;
        private boolean closed;

        private StageWriter(String runId, String section, String catId) throws IOException {
            this.runId = runId;
            this.section = section;
            this.catId = catId;
            dir.mkdirs();
            this.tmp = new File(dir, "p_" + runId + "_" + section + "_" + catId + ".tmp");
            this.fos = new FileOutputStream(tmp);
            this.out = new DataOutputStream(new BufferedOutputStream(fos));
        }

        private void frame(byte[] payload) throws IOException {
            batchOut.writeInt(payload.length);
            batchOut.write(payload);
            if (++inBatch >= BATCH) flushBatch();
        }

        private void flushBatch() throws IOException {
            if (inBatch == 0) return;
            batchOut.flush();
            out.write(batch.toByteArray());
            batch.reset();
            inBatch = 0;
            // Respiro do aparelho fraco: a sync não monopoliza a E/S.
            Thread.yield();
        }

        public void addLive(Models.LiveChannel ch, String stampCatId) throws IOException {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            DataOutputStream d = new DataOutputStream(b);
            d.writeInt(ch.streamId);
            d.writeUTF(cap(ch.name, 300));
            d.writeUTF(cap(ch.icon, 1000));
            d.writeUTF(cap(stampCatId, 40));
            d.writeUTF(cap(ch.epgChannelId, 200));
            d.flush();
            frame(b.toByteArray());
            count++;
        }

        public void addVod(Models.VodItem it, String stampCatId) throws IOException {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            DataOutputStream d = new DataOutputStream(b);
            d.writeInt(it.streamId);
            d.writeUTF(cap(it.name, 300));
            d.writeUTF(cap(it.icon, 1000));
            d.writeUTF(cap(stampCatId, 40));
            d.writeUTF(cap(it.containerExtension, 20));
            d.writeUTF(cap(it.rating, 20));
            d.writeUTF(cap(it.year, 10));
            d.flush();
            frame(b.toByteArray());
            count++;
        }

        public void addSeries(Models.SeriesItem it, String stampCatId) throws IOException {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            DataOutputStream d = new DataOutputStream(b);
            d.writeInt(it.seriesId);
            d.writeUTF(cap(it.name, 300));
            d.writeUTF(cap(it.cover, 1000));
            d.writeUTF(cap(stampCatId, 40));
            d.writeUTF(cap(it.rating, 20));
            d.writeUTF(cap(it.year, 10));
            d.writeUTF(cap(it.plot, 4000));
            d.flush();
            frame(b.toByteArray());
            count++;
        }

        public void addCategory(Models.Category c) throws IOException {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            DataOutputStream d = new DataOutputStream(b);
            d.writeUTF(cap(c.id, 40));
            d.writeUTF(cap(c.name, 200));
            d.flush();
            frame(b.toByteArray());
            count++;
        }

        public int count() { return count; }

        /** Promove a parte e marca como concluída. */
        public void close() throws IOException {
            if (closed) return;
            closed = true;
            flushBatch();
            out.flush();
            out.close();
            fos = null;
            rename(tmp, partFile(runId, section, catId));
            markDone(runId, section, catId);
        }

        /** Descarta sem promover (erro no meio da categoria). */
        public void abort() {
            if (closed) return;
            closed = true;
            try { out.close(); } catch (IOException ignored) { }
            tmp.delete();
        }
    }

    public StageWriter openCategoryWriter(String runId, String section, String catId)
            throws IOException {
        return new StageWriter(runId, section, catId);
    }

    /** Gravador das categorias de um tipo (section = "cats" + kind). */
    public StageWriter openCatsWriter(String runId, String kind) throws IOException {
        return new StageWriter(runId, "cats", kind);
    }

    /**
     * Promove uma seção inteira: concatena as partes das categorias
     * (na ordem dada) no arquivo definitivo, promovendo também as
     * categorias, o ÍNDICE (.idx) e — pros filmes — os destaques.
     *
     * Roda SÓ sob writeLock (caminho da sync): as consultas não pegam
     * essa trava, então a concatenação — por maior que seja a seção —
     * nunca segura uma tela. Quem está lendo segue no snapshot antigo
     * até a invalidação do fim; o arquivo antigo só é substituído no
     * rename final.
     */
    public void finishSection(String runId, String section,
                              List<String> orderedCatIds) throws IOException {
        synchronized (writeLock) {
            File tmp = new File(dir, section + ".dat.tmp");
            File idxTmp = new File(dir, section + ".idx.tmp");
            File featTmp = new File(dir, "featured_vod.dat.tmp");
            boolean isVod = SEC_VOD.equals(section);
            long offset = 0;
            int count = 0;
            List<byte[]> featRated = new ArrayList<>();
            List<Double> featRatedVal = new ArrayList<>();
            List<byte[]> featPlain = new ArrayList<>();
            try (FileOutputStream fos = new FileOutputStream(tmp);
                 BufferedOutputStream out = new BufferedOutputStream(fos);
                 FileOutputStream ifos = new FileOutputStream(idxTmp);
                 BufferedOutputStream ibuf = new BufferedOutputStream(ifos);
                 DataOutputStream iout = new DataOutputStream(ibuf)) {
                // Cabeçalho do .idx com espaço reservado (corrigido no fim).
                writeIdxHeader(iout, 0L, 0);
                for (String catId : orderedCatIds) {
                    File part = partFile(runId, section, catId);
                    if (!part.isFile()) continue;
                    try (DataInputStream in = new DataInputStream(
                            new BufferedInputStream(new FileInputStream(part), 65536))) {
                        while (true) {
                            int len;
                            try { len = in.readInt(); } catch (IOException eof) { break; }
                            if (len < 0 || len > MAX_PAYLOAD) break;
                            byte[] payload = new byte[len];
                            in.readFully(payload);
                            out.write(frameHeader(len));
                            out.write(payload);
                            // Entrada do índice: id, categoria e nome dobrado.
                            DataInputStream d = new DataInputStream(
                                    new ByteArrayInputStream(payload));
                            int id = d.readInt();
                            String name = d.readUTF();
                            d.readUTF(); // icon/cover
                            String recCat = d.readUTF();
                            ByteArrayOutputStream ib = new ByteArrayOutputStream();
                            DataOutputStream id2 = new DataOutputStream(ib);
                            id2.writeInt(id);
                            id2.writeLong(offset);
                            id2.writeUTF(recCat);
                            id2.writeUTF(fold(name));
                            id2.flush();
                            byte[] ip = ib.toByteArray();
                            iout.writeInt(ip.length);
                            iout.write(ip);
                            if (isVod) {
                                trackFeatured(payload, featRated, featRatedVal, featPlain);
                            }
                            offset += 4L + len;
                            count++;
                        }
                    }
                }
                out.flush();
                fos.getFD().sync();
                iout.flush();
                ifos.getFD().sync();
            }
            // Corrige o cabeçalho do .idx com o tamanho final e a contagem.
            patchIdxHeader(idxTmp, offset, count);

            rename(tmp, new File(dir, section + ".dat"));
            rename(idxTmp, new File(dir, section + ".idx"));
            if (isVod) {
                writeFeatured(featTmp, featRated, featRatedVal, featPlain);
                rename(featTmp, new File(dir, "featured_vod.dat"));
            }

            File catsPart = partFile(runId, "cats", section);
            if (catsPart.isFile()) {
                File catsTmp = new File(dir, "cats_" + section + ".dat.tmp");
                try (FileInputStream in = new FileInputStream(catsPart);
                     FileOutputStream out = new FileOutputStream(catsTmp)) {
                    copy(in, out);
                    out.flush();
                    out.getFD().sync();
                }
                rename(catsTmp, new File(dir, "cats_" + section + ".dat"));
                catsPart.delete();
                synchronized (catsLock) {
                    catsCache.remove(section);
                    catsCacheGen.remove(section);
                }
            }
            for (String catId : orderedCatIds) {
                partFile(runId, section, catId).delete();
            }
            synchronized (metaLock) {
                loadMeta();
                meta.setProperty("gen." + section,
                        String.valueOf(generationLocked(section) + 1));
                saveMeta();
            }
            invalidateSnapshot(section);
            markDoneLocked(runId, section, "*");
        }
    }

    private int generationLocked(String section) {
        try { return Integer.parseInt(meta.getProperty("gen." + section, "0")); }
        catch (NumberFormatException e) { return 0; }
    }

    private static byte[] frameHeader(int len) {
        return new byte[]{
                (byte) (len >>> 24), (byte) (len >>> 16), (byte) (len >>> 8), (byte) len};
    }

    private static void writeIdxHeader(DataOutputStream out, long dataLen, int count)
            throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(b);
        d.writeInt(IDX_MAGIC);
        d.writeLong(dataLen);
        d.writeInt(count);
        d.flush();
        byte[] p = b.toByteArray();
        out.writeInt(p.length);
        out.write(p);
    }

    private static void patchIdxHeader(File idxTmp, long dataLen, int count)
            throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(idxTmp, "rw")) {
            raf.seek(0);
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            DataOutputStream d = new DataOutputStream(b);
            d.writeInt(IDX_MAGIC);
            d.writeLong(dataLen);
            d.writeInt(count);
            d.flush();
            byte[] p = b.toByteArray();
            raf.writeInt(p.length);
            raf.write(p);
            raf.getFD().sync();
        }
    }

    /** Acompanha os candidatos a destaque durante a promoção (só VOD). */
    private static void trackFeatured(byte[] payload, List<byte[]> rated,
                                      List<Double> ratedVal, List<byte[]> plain) {
        try {
            DataInputStream d = new DataInputStream(new ByteArrayInputStream(payload));
            d.readInt(); // id
            d.readUTF(); // nome
            String icon = d.readUTF();
            if (icon == null || icon.trim().isEmpty()) return;
            d.readUTF(); // categoria
            d.readUTF(); // extensão
            String rating = d.readUTF();
            double r = 0;
            try { r = Double.parseDouble(rating); } catch (Exception ignored) { }
            if (r > 0) {
                rated.add(payload);
                ratedVal.add(r);
                if (rated.size() > FEATURED_KEEP * 4) {
                    // Mantém só os melhores até aqui (sync gigante não
                    // segura payload sem fim na memória).
                    trimFeatured(rated, ratedVal);
                }
            } else if (plain.size() < FEATURED_KEEP) {
                plain.add(payload);
            }
        } catch (IOException ignored) { }
    }

    private static void trimFeatured(List<byte[]> rated, List<Double> vals) {
        Integer[] order = new Integer[rated.size()];
        for (int i = 0; i < order.length; i++) order[i] = i;
        Arrays.sort(order, (a, b) -> Double.compare(vals.get(b), vals.get(a)));
        List<byte[]> nr = new ArrayList<>();
        List<Double> nv = new ArrayList<>();
        for (int i = 0; i < Math.min(FEATURED_KEEP, order.length); i++) {
            nr.add(rated.get(order[i]));
            nv.add(vals.get(order[i]));
        }
        rated.clear();
        rated.addAll(nr);
        vals.clear();
        vals.addAll(nv);
    }

    private static void writeFeatured(File tmp, List<byte[]> rated,
                                      List<Double> ratedVal, List<byte[]> plain)
            throws IOException {
        Integer[] order = new Integer[rated.size()];
        for (int i = 0; i < order.length; i++) order[i] = i;
        Arrays.sort(order, (a, b) -> Double.compare(ratedVal.get(b), ratedVal.get(a)));
        try (FileOutputStream fos = new FileOutputStream(tmp);
             BufferedOutputStream out = new BufferedOutputStream(fos)) {
            int written = 0;
            for (int i : order) {
                if (written++ >= FEATURED_KEEP) break;
                byte[] p = rated.get(i);
                out.write(frameHeader(p.length));
                out.write(p);
            }
            for (byte[] p : plain) {
                if (written++ >= FEATURED_KEEP * 2) break;
                out.write(frameHeader(p.length));
                out.write(p);
            }
            out.flush();
            fos.getFD().sync();
        }
    }

    /** Encerra o run: registra o horário e limpa o estado de retomada. */
    public void finishRun(String runId) {
        synchronized (metaLock) {
            loadMeta();
            meta.setProperty("lastSync", String.valueOf(System.currentTimeMillis()));
            saveMeta();
        }
        synchronized (writeLock) {
            runPropsFile().delete();
            doneFile(runId).delete();
            File[] files = dir.listFiles();
            if (files != null) {
                for (File f : files) {
                    String n = f.getName();
                    if (n.startsWith("p_" + runId + "_")) f.delete();
                }
            }
        }
    }

    // ================= índice (snapshot) =================

    /**
     * Snapshot atual da seção. Se estiver velho/ausente, carrega —
     * do .idx pré-computado quando ele confere com o arquivo de
     * dados, senão por varredura sequencial (e grava o .idx). O
     * carregamento é coordenado por uma trava SÓ da seção e nunca
     * espera a sync: no pior caso, lê o arquivo da geração anterior.
     */
    private Index index(String section) throws IOException {
        SectionState st = state(section);
        int gen = generation(section);
        Index idx = st.index;
        if (idx != null && st.indexGen == gen) return idx;
        synchronized (st.loadLock) {
            idx = st.index;
            if (idx != null && st.indexGen == gen) return idx;
            Index built = loadIndex(section);
            Index old = st.index;
            st.index = built;
            st.indexGen = gen;
            if (old != null) old.retire();
            return built;
        }
    }

    private Index loadIndex(String section) throws IOException {
        Index idx = new Index();
        File dataFile = new File(dir, section + ".dat");
        if (!dataFile.isFile() || dataFile.length() == 0) return idx;
        FileInputStream fis = new FileInputStream(dataFile);
        try {
            FileChannel ch = fis.getChannel();
            idx.channel = ch;
            idx.keepAlive = fis;
            long size = ch.size();
            boolean fromIdx = false;
            File idxFile = new File(dir, section + ".idx");
            if (idxFile.isFile()) {
                fromIdx = tryLoadIdx(idxFile, size, idx);
            }
            if (!fromIdx) {
                scanBuild(section, new BufferedInputStream(fis, 65536), idx);
                writeIdxFile(section, idx, size);
            }
            buildPacked(idx);
            return idx;
        } catch (IOException e) {
            try { fis.close(); } catch (IOException ignored) { }
            throw e;
        }
    }

    /** Tenta encher o índice a partir do .idx; false se não confere. */
    private boolean tryLoadIdx(File idxFile, long dataLen, Index idx) {
        List<Integer> ids = new ArrayList<>();
        List<String> norms = new ArrayList<>();
        List<Long> offs = new ArrayList<>();
        Map<String, List<Integer>> catLists = new LinkedHashMap<>();
        try (DataInputStream in = new DataInputStream(
                new BufferedInputStream(new FileInputStream(idxFile), 65536))) {
            int hlen = in.readInt();
            if (hlen <= 0 || hlen > 1024) return false;
            byte[] hp = new byte[hlen];
            in.readFully(hp);
            DataInputStream h = new DataInputStream(new ByteArrayInputStream(hp));
            if (h.readInt() != IDX_MAGIC) return false;
            if (h.readLong() != dataLen) return false;
            int count = h.readInt();
            if (count < 0) return false;
            for (int rec = 0; rec < count; rec++) {
                int len = in.readInt();
                if (len <= 0 || len > MAX_PAYLOAD) return false;
                byte[] p = new byte[len];
                in.readFully(p);
                DataInputStream d = new DataInputStream(new ByteArrayInputStream(p));
                int id = d.readInt();
                long off = d.readLong();
                String cat = d.readUTF();
                String norm = d.readUTF();
                ids.add(id);
                norms.add(norm);
                offs.add(off);
                List<Integer> l = catLists.get(cat);
                if (l == null) {
                    l = new ArrayList<>();
                    catLists.put(cat, l);
                }
                l.add(rec);
            }
        } catch (IOException e) {
            return false;
        }
        idx.ids = toIntArray(ids);
        idx.norms = norms.toArray(new String[0]);
        idx.offsets = toLongArray(offs);
        for (Map.Entry<String, List<Integer>> e : catLists.entrySet()) {
            idx.byCat.put(e.getKey(), toIntArray(e.getValue()));
        }
        return true;
    }

    /** Varredura sequencial bufferizada do arquivo de dados (legado sem .idx). */
    private void scanBuild(String section, BufferedInputStream in, Index idx)
            throws IOException {
        List<Integer> ids = new ArrayList<>();
        List<String> norms = new ArrayList<>();
        List<Long> offs = new ArrayList<>();
        Map<String, List<Integer>> catLists = new LinkedHashMap<>();
        long pos = 0;
        int rec = 0;
        DataInputStream din = new DataInputStream(in);
        while (true) {
            int len;
            try { len = din.readInt(); } catch (IOException eof) { break; }
            if (len < 0 || len > MAX_PAYLOAD) break; // truncado: para no íntegro
            byte[] payload = new byte[len];
            din.readFully(payload);
            DataInputStream d = new DataInputStream(new ByteArrayInputStream(payload));
            int id = d.readInt();
            String name = d.readUTF();
            d.readUTF(); // icon/cover
            String catId = d.readUTF();
            ids.add(id);
            norms.add(fold(name));
            offs.add(pos);
            List<Integer> l = catLists.get(catId);
            if (l == null) {
                l = new ArrayList<>();
                catLists.put(catId, l);
            }
            l.add(rec);
            pos += 4L + len;
            rec++;
        }
        idx.ids = toIntArray(ids);
        idx.norms = norms.toArray(new String[0]);
        idx.offsets = toLongArray(offs);
        for (Map.Entry<String, List<Integer>> e : catLists.entrySet()) {
            idx.byCat.put(e.getKey(), toIntArray(e.getValue()));
        }
    }

    /** Grava o .idx de um índice montado por varredura (melhor esforço). */
    private void writeIdxFile(String section, Index idx, long dataLen) {
        File tmp = new File(dir, section + ".idx.tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp);
             BufferedOutputStream buf = new BufferedOutputStream(fos);
             DataOutputStream out = new DataOutputStream(buf)) {
            writeIdxHeader(out, dataLen, idx.ids.length);
            Map<Integer, String> catByRec = new HashMap<>();
            for (Map.Entry<String, int[]> e : idx.byCat.entrySet()) {
                for (int rec : e.getValue()) catByRec.put(rec, e.getKey());
            }
            for (int rec = 0; rec < idx.ids.length; rec++) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                DataOutputStream d = new DataOutputStream(b);
                d.writeInt(idx.ids[rec]);
                d.writeLong(idx.offsets[rec]);
                d.writeUTF(catByRec.getOrDefault(rec, ""));
                d.writeUTF(idx.norms[rec]);
                d.flush();
                byte[] p = b.toByteArray();
                out.writeInt(p.length);
                out.write(p);
            }
            out.flush();
            fos.getFD().sync();
            rename(tmp, new File(dir, section + ".idx"));
        } catch (IOException ignored) {
            tmp.delete();
        }
    }

    private static void buildPacked(Index idx) {
        long[] packed = new long[idx.ids.length];
        for (int i = 0; i < packed.length; i++) {
            packed[i] = ((idx.ids[i] & 0xffffffffL) << 32) | (i & 0xffffffffL);
        }
        Arrays.sort(packed);
        idx.packed = packed;
    }

    private static int recOf(Index idx, int id) {
        long probe = (id & 0xffffffffL) << 32;
        int pos = Arrays.binarySearch(idx.packed, probe);
        if (pos < 0) pos = -pos - 1;
        if (pos < idx.packed.length
                && (idx.packed[pos] >>> 32) == (id & 0xffffffffL)) {
            return (int) idx.packed[pos];
        }
        return -1;
    }

    // ================= leitura de registros =================

    private static boolean readFullyAt(FileChannel ch, ByteBuffer buf, long pos) {
        try {
            long p = pos;
            while (buf.hasRemaining()) {
                int n = ch.read(buf, p);
                if (n < 0) return false;
                p += n;
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private Object readRecord(Index idx, String section, int rec) {
        FileChannel ch = idx.channel;
        if (ch == null || rec < 0 || rec >= idx.offsets.length) return null;
        long off = idx.offsets[rec];
        ByteBuffer hdr = ByteBuffer.allocate(4);
        if (!readFullyAt(ch, hdr, off)) return null;
        hdr.flip();
        int len = hdr.getInt();
        if (len < 0 || len > MAX_PAYLOAD) return null;
        ByteBuffer buf = ByteBuffer.allocate(len);
        if (!readFullyAt(ch, buf, off + 4)) return null;
        try {
            DataInputStream d = new DataInputStream(new ByteArrayInputStream(buf.array()));
            switch (section) {
                case SEC_LIVE: {
                    int id = d.readInt();
                    String name = d.readUTF();
                    String icon = d.readUTF();
                    String cat = d.readUTF();
                    String epg = d.readUTF();
                    return new Models.LiveChannel(id, name, icon, cat, epg);
                }
                case SEC_VOD: {
                    int id = d.readInt();
                    String name = d.readUTF();
                    String icon = d.readUTF();
                    String cat = d.readUTF();
                    String ext = d.readUTF();
                    String rating = d.readUTF();
                    String year = d.readUTF();
                    return new Models.VodItem(id, name, icon, cat, ext, rating, year);
                }
                case SEC_SERIES: {
                    int id = d.readInt();
                    String name = d.readUTF();
                    String cover = d.readUTF();
                    String cat = d.readUTF();
                    String rating = d.readUTF();
                    String year = d.readUTF();
                    String plot = d.readUTF();
                    return new Models.SeriesItem(id, name, cover, cat, rating, year, plot);
                }
                default:
                    return null;
            }
        } catch (IOException e) {
            return null;
        }
    }

    /** Retém o snapshot; se ele foi aposentado no caminho, recarrega uma vez. */
    private Index retainIndex(String section) {
        try {
            Index idx = index(section);
            if (idx.retain()) return idx;
            idx = index(section);
            return idx.retain() ? idx : null;
        } catch (IOException e) {
            return null;
        }
    }

    private int[] indicesFor(Index idx, String catId) {
        if (catId == null || catId.isEmpty()) {
            int[] all = new int[idx.ids.length];
            for (int i = 0; i < all.length; i++) all[i] = i;
            return all;
        }
        int[] l = idx.byCat.get(catId);
        return l == null ? new int[0] : l;
    }

    // ================= consultas =================

    public List<Models.Category> categories(String kind) {
        int gen = generation(kind);
        synchronized (catsLock) {
            List<Models.Category> cached = catsCache.get(kind);
            Integer cg = catsCacheGen.get(kind);
            if (cached != null && cg != null && cg == gen) return cached;
        }
        List<Models.Category> out = new ArrayList<>();
        File f = new File(dir, "cats_" + kind + ".dat");
        if (f.isFile()) {
            try (DataInputStream in = new DataInputStream(
                    new BufferedInputStream(new FileInputStream(f)))) {
                while (true) {
                    int len;
                    try { len = in.readInt(); } catch (IOException eof) { break; }
                    if (len < 0) break;
                    byte[] payload = new byte[len];
                    in.readFully(payload);
                    DataInputStream d = new DataInputStream(new ByteArrayInputStream(payload));
                    out.add(new Models.Category(d.readUTF(), d.readUTF()));
                }
            } catch (IOException ignored) { }
        }
        synchronized (catsLock) {
            catsCache.put(kind, out);
            catsCacheGen.put(kind, gen);
        }
        return out;
    }

    public int count(String section, String catId) {
        try {
            Index idx = index(section);
            if (catId == null || catId.isEmpty()) return idx.ids.length;
            int[] l = idx.byCat.get(catId);
            return l == null ? 0 : l.length;
        } catch (IOException e) {
            return 0;
        }
    }

    public int totalCount(String section) {
        return count(section, null);
    }

    @SuppressWarnings("unchecked")
    private <T> List<T> page(String section, String catId, int offset, int limit) {
        List<T> out = new ArrayList<>();
        Index idx = retainIndex(section);
        if (idx == null) return out;
        try {
            int[] sel = indicesFor(idx, catId);
            int from = Math.max(0, Math.min(offset, sel.length));
            int to = Math.min(sel.length, from + Math.max(0, limit));
            for (int i = from; i < to; i++) {
                Object r = readRecord(idx, section, sel[i]);
                if (r != null) out.add((T) r);
            }
        } finally {
            idx.release();
        }
        return out;
    }

    public List<Models.LiveChannel> livePage(String catId, int offset, int limit) {
        return page(SEC_LIVE, catId, offset, limit);
    }

    public List<Models.VodItem> vodPage(String catId, int offset, int limit) {
        return page(SEC_VOD, catId, offset, limit);
    }

    public List<Models.SeriesItem> seriesPage(String catId, int offset, int limit) {
        return page(SEC_SERIES, catId, offset, limit);
    }

    /**
     * Todos os registros de uma categoria (TV ao vivo: agrupar exige o
     * conjunto). Leitura SEQUENCIAL bufferizada do arquivo — varrer
     * dezenas de milhares de registros por leitura posicional seria
     * muito mais lento. O stream abre o inode do momento: se a sync
     * promover a seção no meio, a leitura segue íntegra na geração
     * que abriu.
     */
    public List<Models.LiveChannel> liveAll(String catId) {
        List<Models.LiveChannel> out = new ArrayList<>();
        File f = new File(dir, SEC_LIVE + ".dat");
        if (!f.isFile()) return out;
        try (DataInputStream in = new DataInputStream(
                new BufferedInputStream(new FileInputStream(f), 65536))) {
            while (true) {
                int len;
                try { len = in.readInt(); } catch (IOException eof) { break; }
                if (len < 0 || len > MAX_PAYLOAD) break;
                byte[] payload = new byte[len];
                in.readFully(payload);
                DataInputStream d = new DataInputStream(new ByteArrayInputStream(payload));
                int id = d.readInt();
                String name = d.readUTF();
                String icon = d.readUTF();
                String cat = d.readUTF();
                String epg = d.readUTF();
                if (catId == null || catId.isEmpty() || catId.equals(cat)) {
                    out.add(new Models.LiveChannel(id, name, icon, cat, epg));
                }
            }
        } catch (IOException ignored) { }
        return out;
    }

    // ---------- busca (um scan por consulta; count e páginas dividem) ----------

    private int[] searchRecs(String section, String query) {
        int gen = generation(section);
        SearchHit h = lastSearch;
        if (h != null && h.gen == gen && h.section.equals(section)
                && h.query.equals(query)) {
            return h.recs;
        }
        int[] recs;
        try {
            Index idx = index(section);
            String q = fold(query);
            if (q.isEmpty()) {
                recs = new int[0];
            } else {
                List<Integer> found = new ArrayList<>();
                for (int i = 0; i < idx.norms.length; i++) {
                    if (idx.norms[i].contains(q)) found.add(i);
                }
                recs = toIntArray(found);
            }
        } catch (IOException e) {
            recs = new int[0];
        }
        lastSearch = new SearchHit(section, query, gen, recs);
        return recs;
    }

    public int searchCount(String section, String query) {
        return searchRecs(section, query).length;
    }

    @SuppressWarnings("unchecked")
    private <T> List<T> searchPage(String section, String query, int offset, int limit) {
        List<T> out = new ArrayList<>();
        int[] sel = searchRecs(section, query);
        Index idx = retainIndex(section);
        if (idx == null) return out;
        try {
            int from = Math.max(0, Math.min(offset, sel.length));
            int to = Math.min(sel.length, from + Math.max(0, limit));
            for (int i = from; i < to; i++) {
                Object r = readRecord(idx, section, sel[i]);
                if (r != null) out.add((T) r);
            }
        } finally {
            idx.release();
        }
        return out;
    }

    public List<Models.VodItem> searchVodPage(String query, int offset, int limit) {
        return searchPage(SEC_VOD, query, offset, limit);
    }

    public List<Models.SeriesItem> searchSeriesPage(String query, int offset, int limit) {
        return searchPage(SEC_SERIES, query, offset, limit);
    }

    /** Todos os canais que casam com a busca (a tela agrupa o resultado). */
    public List<Models.LiveChannel> searchLiveAll(String query) {
        List<Models.LiveChannel> out = new ArrayList<>();
        int[] sel = searchRecs(SEC_LIVE, query);
        Index idx = retainIndex(SEC_LIVE);
        if (idx == null) return out;
        try {
            for (int rec : sel) {
                Object r = readRecord(idx, SEC_LIVE, rec);
                if (r != null) out.add((Models.LiveChannel) r);
            }
        } finally {
            idx.release();
        }
        return out;
    }

    // ---------- por id / destaques ----------

    @SuppressWarnings("unchecked")
    private <T> T byId(String section, int id) {
        Index idx = retainIndex(section);
        if (idx == null) return null;
        try {
            int rec = recOf(idx, id);
            return rec < 0 ? null : (T) readRecord(idx, section, rec);
        } finally {
            idx.release();
        }
    }

    public Models.LiveChannel liveById(int id) {
        return byId(SEC_LIVE, id);
    }

    public Models.VodItem vodById(int id) {
        return byId(SEC_VOD, id);
    }

    public Models.SeriesItem seriesById(int id) {
        return byId(SEC_SERIES, id);
    }

    /**
     * Destaques da tela Início. Caminho normal: o arquivo
     * featured_vod.dat PRÉ-COMPUTADO na promoção da seção de filmes
     * (só filmes com pôster; bem avaliados primeiro, resto na ordem
     * do catálogo) — leitura de um arquivo minúsculo. Sem ele
     * (catálogo de versão antiga, ainda não ressincronizado), cai
     * pra varredura limitada de sempre sobre as páginas do catálogo.
     */
    public List<Models.VodItem> featuredVod(int limit) {
        File f = new File(dir, "featured_vod.dat");
        if (f.isFile() && f.length() > 0) {
            List<Models.VodItem> out = new ArrayList<>();
            try (DataInputStream in = new DataInputStream(
                    new BufferedInputStream(new FileInputStream(f)))) {
                while (out.size() < limit) {
                    int len;
                    try { len = in.readInt(); } catch (IOException eof) { break; }
                    if (len < 0 || len > MAX_PAYLOAD) break;
                    byte[] payload = new byte[len];
                    in.readFully(payload);
                    DataInputStream d = new DataInputStream(new ByteArrayInputStream(payload));
                    int id = d.readInt();
                    String name = d.readUTF();
                    String icon = d.readUTF();
                    String cat = d.readUTF();
                    String ext = d.readUTF();
                    String rating = d.readUTF();
                    String year = d.readUTF();
                    out.add(new Models.VodItem(id, name, icon, cat, ext, rating, year));
                }
            } catch (IOException ignored) { }
            if (!out.isEmpty()) return out;
        }
        return featuredVodScan(limit);
    }

    /** Varredura limitada (fallback de catálogo sem destaques pré-computados). */
    private List<Models.VodItem> featuredVodScan(int limit) {
        final int maxExamined = 2000;
        List<Models.VodItem> rated = new ArrayList<>();
        List<Models.VodItem> plain = new ArrayList<>();
        int examined = 0;
        for (Models.Category c : categories(SEC_VOD)) {
            int offset = 0;
            while (examined < maxExamined) {
                List<Models.VodItem> page = vodPage(c.id, offset, 200);
                if (page.isEmpty()) break;
                offset += page.size();
                for (Models.VodItem it : page) {
                    examined++;
                    if (it.icon == null || it.icon.trim().isEmpty()) continue;
                    if (rating(it) > 0) rated.add(it);
                    else plain.add(it);
                }
                if (page.size() < 200) break;
            }
            if (rated.size() >= limit && examined >= 400) break;
            if (examined >= maxExamined) break;
        }
        rated.sort((a, b) -> Double.compare(rating(b), rating(a)));
        List<Models.VodItem> out = new ArrayList<>();
        for (Models.VodItem it : rated) {
            if (out.size() >= limit) break;
            out.add(it);
        }
        for (Models.VodItem it : plain) {
            if (out.size() >= limit) break;
            out.add(it);
        }
        return out;
    }

    private static double rating(Models.VodItem it) {
        try { return Double.parseDouble(it.rating); } catch (Exception e) { return 0; }
    }

    // ================= utilidades =================

    /** Minúsculas, sem acentos e com espaços simples — base da busca e do índice. */
    public static String fold(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFD);
        n = n.replaceAll("\\p{M}+", "");
        return n.toLowerCase(Locale.US).trim().replaceAll("\\s+", " ");
    }

    static String cap(String s, int maxChars) {
        if (s == null) return "";
        if (s.length() <= maxChars) return s;
        return s.substring(0, maxChars);
    }

    private static void rename(File from, File to) throws IOException {
        if (to.exists()) to.delete();
        if (!from.renameTo(to)) {
            // fallback: copia
            try (FileInputStream in = new FileInputStream(from);
                 FileOutputStream out = new FileOutputStream(to)) {
                copy(in, out);
                out.flush();
                out.getFD().sync();
            }
            from.delete();
        }
    }

    private static void copy(FileInputStream in, java.io.OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    private static byte[] readAll(BufferedInputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private static int[] toIntArray(List<Integer> l) {
        int[] a = new int[l.size()];
        for (int i = 0; i < a.length; i++) a[i] = l.get(i);
        return a;
    }

    private static long[] toLongArray(List<Long> l) {
        long[] a = new long[l.size()];
        for (int i = 0; i < a.length; i++) a[i] = l.get(i);
        return a;
    }
}
