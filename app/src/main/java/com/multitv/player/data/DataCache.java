package com.multitv.player.data;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Cache em memória SOMENTE da sessão: autenticação e os grupos multi-rate já
 * montados da sessão atual. O catálogo em si (categorias, canais, filmes,
 * séries) mora no CatalogStore, em disco — as telas leem de lá.
 *
 * Os grupos têm TETO (correção 1.3): na 1.2 o mapa crescia sem limite
 * — cada categoria aberta na sessão ficava na memória pra sempre
 * (num catálogo gigante, montar "Todos os canais" já são dezenas de
 * MB; abrir várias categorias em seguida estourava o heap do stick
 * e o sistema matava o app). Agora são no máximo 4 listas de grupos,
 * despejando a menos recente (LRU); o resto relê do disco, que é rápido.
 */
public final class DataCache {

    private static final DataCache INSTANCE = new DataCache();
    private static final int MAX_GROUP_LISTS = 4;

    public static DataCache get() {
        return INSTANCE;
    }

    private String accountKey = "";
    private Models.AuthInfo auth;
    private final Map<String, List<Models.ChannelGroup>> liveGroupsCache =
            new LinkedHashMap<String, List<Models.ChannelGroup>>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(
                        Map.Entry<String, List<Models.ChannelGroup>> eldest) {
                    return size() > MAX_GROUP_LISTS;
                }
            };

    private DataCache() {
    }

    /** Chamado ao montar a conta ativa; se mudou, limpa tudo da sessão. */
    public synchronized void setAccount(String key) {
        if (key == null) key = "";
        if (!key.equals(accountKey)) {
            accountKey = key;
            auth = null;
            liveGroupsCache.clear();
        }
    }

    public synchronized Models.AuthInfo auth() {
        return auth;
    }

    public synchronized void setAuth(Models.AuthInfo info) {
        auth = info;
    }

    /** Grupos multi-rate já montados (chave = seção@geração:categoria). */
    public synchronized List<Models.ChannelGroup> liveGroups(String key) {
        return liveGroupsCache.get(key);
    }

    public synchronized void putLiveGroups(String key, List<Models.ChannelGroup> groups) {
        liveGroupsCache.put(key, groups);
    }

    /** Depois de uma sincronização, os grupos montados podem estar velhos. */
    public synchronized void clearCatalogCaches() {
        liveGroupsCache.clear();
    }
}
