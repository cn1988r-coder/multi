package com.multitv.player.ui;

import android.content.Context;

import com.multitv.player.data.CatalogStore;
import com.multitv.player.data.DataCache;
import com.multitv.player.data.Prefs;
import com.multitv.player.data.ServerLists;

import java.io.File;

/**
 * Cola Android das listas de servidores: abre o ServerLists, garante
 * a migração do login único da 1.2 e resolve a lista ativa pras
 * telas. A regra de negócio mora no ServerLists (Java puro); aqui é
 * só caminho de arquivo e espelho pras preferências legadas.
 */
final class ListSupport {

    private ListSupport() { }

    static ServerLists openLists(Context ctx) {
        return new ServerLists(new File(ctx.getFilesDir(), "servers.dat"));
    }

    /**
     * Lista ativa, garantindo a migração: sem nenhuma lista e com
     * login salvo, o login vira a Lista 1. Pode devolver null (nenhuma
     * lista e nenhum login — instalação nova).
     */
    static ServerLists.Entry ensureActive(Context ctx, Prefs prefs) {
        ServerLists lists = openLists(ctx);
        if (prefs != null) {
            lists.migrateIfNeeded(prefs.url(), prefs.user(), prefs.pass());
        }
        return lists.active();
    }

    /**
     * Torna a lista a ativa do aplicativo inteiro: marca no
     * ServerLists, espelha as credenciais pras preferências (o resto
     * do app lê de lá) e troca a conta da sessão (limpa os grupos
     * montados da lista anterior).
     */
    static void activate(ServerLists lists, ServerLists.Entry e, Prefs prefs) {
        lists.setActive(e.id);
        prefs.setActiveListId(e.id);
        prefs.saveCredentials(e.url, e.user, e.pass);
        DataCache.get().setAccount(e.id + "|" + e.url + "|" + e.user);
    }

    static File catalogDir(Context ctx, String listId) {
        return new File(ctx.getFilesDir(), ServerLists.catalogDirName(listId));
    }

    /** Store do catálogo da lista, já vinculado à conta dela. */
    static CatalogStore storeFor(Context ctx, ServerLists.Entry e) {
        CatalogStore store = new CatalogStore(catalogDir(ctx, e.id));
        store.bindAccount(e.url + "|" + e.user);
        return store;
    }

    static File resumeFile(Context ctx, String listId) {
        return new File(ctx.getFilesDir(), ServerLists.resumeFileName(listId));
    }

    static File historyFile(Context ctx, String listId) {
        return new File(ctx.getFilesDir(), ServerLists.historyFileName(listId));
    }
}
