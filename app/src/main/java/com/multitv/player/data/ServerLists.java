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
import java.util.ArrayList;
import java.util.List;

/**
 * Listas de servidores (estilo Televizo) — Java puro, testável em JVM.
 *
 * Cada lista tem nome, endereço, usuário e senha próprios, e uma VIDA
 * própria no aparelho: diretório de catálogo, arquivo de posições,
 * arquivo de histórico e chave de favoritos SEPARADOS por lista
 * (ver os métodos estáticos de nomes). Trocar de lista troca o
 * conteúdo inteiro; voltar pra uma lista já sincronizada abre do
 * cache dela, sem ressincronizar.
 *
 * Persistência: arquivo único em quadros [int tamanho][payload]:
 *   quadro 0 (cabeçalho): [UTF activeId][int contador]
 *   demais quadros: [UTF id][UTF nome][UTF url][UTF usuário][UTF senha]
 * A gravação é por arquivo temporário + rename — nunca fica meio arquivo.
 *
 * MIGRAÇÃO (1.2 → 1.3): a PRIMEIRA lista (id fixo "l1") usa os nomes
 * de arquivos legados (diretório "catalog", "resume.dat",
 * "history.dat", chave de favoritos "favorites") — quem já tinha
 * login, catálogo e posições na 1.2 vira a Lista 1 sem perder nada,
 * porque nada se move: os dados já estão nos nomes que a l1 usa.
 */
public final class ServerLists {

    /** Id da primeira lista — dona dos arquivos legados da 1.2. */
    public static final String FIRST_ID = "l1";

    public static final class Entry {
        public final String id;
        public final String name;
        public final String url;
        public final String user;
        public final String pass;

        public Entry(String id, String name, String url, String user, String pass) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.url = url == null ? "" : url;
            this.user = user == null ? "" : user;
            this.pass = pass == null ? "" : pass;
        }
    }

    private final File file;
    private final List<Entry> entries = new ArrayList<>();
    private String activeId = "";
    private int counter = 0;
    private boolean loaded;

    public ServerLists(File file) {
        this.file = file;
    }

    // ================= nomes por lista (isolamento) =================

    /** Diretório do catálogo da lista (relativo ao filesDir do app). */
    public static String catalogDirName(String id) {
        return isFirst(id) ? "catalog" : "catalog-" + id;
    }

    /** Arquivo de posições ("continuar de onde parou") da lista. */
    public static String resumeFileName(String id) {
        return isFirst(id) ? "resume.dat" : "resume-" + id + ".dat";
    }

    /** Arquivo de histórico da lista. */
    public static String historyFileName(String id) {
        return isFirst(id) ? "history.dat" : "history-" + id + ".dat";
    }

    /** Chave de favoritos da lista nas preferências. */
    public static String favoritesKey(String id) {
        return isFirst(id) ? "favorites" : "favorites_" + id;
    }

    private static boolean isFirst(String id) {
        return id == null || id.isEmpty() || FIRST_ID.equals(id);
    }

    /**
     * Nome padrão de uma lista a partir do endereço: o host (com a
     * porta, se houver) — é o que o usuário reconhece na tela.
     */
    public static String defaultNameFor(String url) {
        if (url == null) return "Lista";
        String u = url.trim();
        int scheme = u.indexOf("://");
        if (scheme >= 0) u = u.substring(scheme + 3);
        int slash = u.indexOf('/');
        if (slash >= 0) u = u.substring(0, slash);
        return u.isEmpty() ? "Lista" : u;
    }

    /** Apaga TODOS os dados locais de uma lista (catálogo, posições, histórico). */
    public static boolean deleteListData(File filesDir, String id) {
        boolean ok = true;
        ok &= deleteRec(new File(filesDir, catalogDirName(id)));
        ok &= new File(filesDir, resumeFileName(id)).delete();
        ok &= new File(filesDir, historyFileName(id)).delete();
        return ok;
    }

    private static boolean deleteRec(File f) {
        if (!f.exists()) return true;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRec(k);
        }
        return f.delete();
    }

    // ================= CRUD =================

    public synchronized List<Entry> list() {
        load();
        return new ArrayList<>(entries);
    }

    public synchronized Entry get(String id) {
        load();
        for (Entry e : entries) if (e.id.equals(id)) return e;
        return null;
    }

    public synchronized Entry active() {
        load();
        Entry e = get(activeId);
        if (e != null) return e;
        return entries.isEmpty() ? null : entries.get(0);
    }

    public synchronized String activeId() {
        load();
        Entry e = active();
        return e == null ? "" : e.id;
    }

    /** Adiciona uma lista e devolve o id dela. A primeira vira ativa. */
    public synchronized String add(String name, String url, String user, String pass) {
        load();
        String id = "l" + (++counter);
        String n = name == null || name.trim().isEmpty()
                ? defaultNameFor(url) : name.trim();
        entries.add(new Entry(id, n, trim(url), trim(user), pass == null ? "" : pass));
        if (entries.size() == 1) activeId = id;
        save();
        return id;
    }

    public synchronized void update(String id, String name, String url,
                                    String user, String pass) {
        load();
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).id.equals(id)) {
                String n = name == null || name.trim().isEmpty()
                        ? entries.get(i).name : name.trim();
                entries.set(i, new Entry(id, n, trim(url), trim(user),
                        pass == null ? "" : pass));
                save();
                return;
            }
        }
    }

    /** Remove a lista; se era a ativa, a primeira restante vira ativa. */
    public synchronized void remove(String id) {
        load();
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).id.equals(id)) {
                entries.remove(i);
                break;
            }
        }
        if (id != null && id.equals(activeId)) {
            activeId = entries.isEmpty() ? "" : entries.get(0).id;
        }
        save();
    }

    public synchronized void setActive(String id) {
        load();
        if (get(id) != null) {
            activeId = id;
            save();
        }
    }

    /** Procura por endereço+usuário EXATOS (a cola normaliza antes). */
    public synchronized Entry find(String url, String user) {
        load();
        for (Entry e : entries) {
            if (e.url.equals(url) && e.user.equals(user)) return e;
        }
        return null;
    }

    /**
     * Migração do login único da 1.2: se ainda não há lista nenhuma e
     * existe um login salvo, ele vira a Lista 1 (ativa), apontando pros
     * arquivos legados — nada se move, nada se perde. Retorna true se
     * migrou agora. Se já há listas, não faz nada (estado deliberado
     * do usuário, inclusive "apaguei todas").
     */
    public synchronized boolean migrateIfNeeded(String url, String user, String pass) {
        load();
        if (!entries.isEmpty()) return false;
        if (url == null || url.trim().isEmpty()
                || user == null || user.trim().isEmpty()) {
            return false;
        }
        counter = Math.max(counter, 1);
        entries.add(new Entry(FIRST_ID, "Lista 1", url.trim(), user.trim(),
                pass == null ? "" : pass));
        activeId = FIRST_ID;
        save();
        return true;
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    // ================= persistência =================

    private void load() {
        // Relê SEMPRE: o arquivo é minúsculo e várias telas têm
        // instâncias ao mesmo tempo — nenhuma pode ficar com a lista
        // velha depois que outra tela adicionou/editou/removeu.
        loaded = true;
        entries.clear();
        activeId = "";
        counter = 0;
        if (!file.isFile()) return;
        try (DataInputStream in = new DataInputStream(
                new BufferedInputStream(new FileInputStream(file)))) {
            boolean header = true;
            while (true) {
                int len;
                try { len = in.readInt(); } catch (IOException eof) { break; }
                if (len <= 0 || len > 65536) break;
                byte[] p = new byte[len];
                in.readFully(p);
                DataInputStream d = new DataInputStream(new ByteArrayInputStream(p));
                if (header) {
                    header = false;
                    activeId = d.readUTF();
                    counter = d.readInt();
                } else {
                    Entry e = new Entry(d.readUTF(), d.readUTF(), d.readUTF(),
                            d.readUTF(), d.readUTF());
                    if (!e.id.isEmpty()) entries.add(e);
                }
            }
        } catch (IOException ignored) { }
        // Contador nunca reutiliza id de lista viva ou já apagada.
        for (Entry e : entries) {
            if (e.id.startsWith("l")) {
                try {
                    counter = Math.max(counter, Integer.parseInt(e.id.substring(1)));
                } catch (NumberFormatException ignored) { }
            }
        }
    }

    private void save() {
        try {
            File parent = file.getParentFile();
            if (parent != null) parent.mkdirs();
            File tmp = new File(file.getPath() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp);
                 BufferedOutputStream buf = new BufferedOutputStream(fos);
                 DataOutputStream out = new DataOutputStream(buf)) {
                ByteArrayOutputStream hb = new ByteArrayOutputStream();
                DataOutputStream h = new DataOutputStream(hb);
                h.writeUTF(activeId);
                h.writeInt(counter);
                h.flush();
                out.writeInt(hb.size());
                out.write(hb.toByteArray());
                for (Entry e : entries) {
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    DataOutputStream d = new DataOutputStream(b);
                    d.writeUTF(e.id);
                    d.writeUTF(e.name);
                    d.writeUTF(e.url);
                    d.writeUTF(e.user);
                    d.writeUTF(e.pass);
                    d.flush();
                    out.writeInt(b.size());
                    out.write(b.toByteArray());
                }
                out.flush();
                fos.getFD().sync();
            }
            File to = file;
            if (to.exists()) to.delete();
            if (!tmp.renameTo(to)) {
                try (FileInputStream in = new FileInputStream(tmp);
                     FileOutputStream out = new FileOutputStream(to)) {
                    byte[] b = new byte[8192];
                    int n;
                    while ((n = in.read(b)) > 0) out.write(b, 0, n);
                    out.flush();
                    out.getFD().sync();
                }
                tmp.delete();
            }
        } catch (IOException ignored) { }
    }
}
