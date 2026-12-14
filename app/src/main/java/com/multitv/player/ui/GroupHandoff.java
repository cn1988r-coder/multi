package com.multitv.player.ui;

import com.multitv.player.data.Models;

import java.util.List;

/**
 * Passagem dos grupos multi-rate da tela de canais pro player, DENTRO
 * do processo (1.3). Na 1.2 os grupos iam serializados no Intent: com
 * uma categoria gigante, a transação do Binder estourava
 * (TransactionTooLargeException) ou pesava a abertura do player — um
 * dos pontos de "o app fecha sozinho". Agora o player recebe só o
 * índice e lê os grupos daqui; se a passagem estiver vazia (processo
 * recriado pelo sistema), o player reconstrói do catálogo em fundo.
 */
final class GroupHandoff {

    static List<Models.ChannelGroup> groups;
    static int index;

    private GroupHandoff() { }

    static void set(List<Models.ChannelGroup> g, int i) {
        groups = g;
        index = i;
    }

    static boolean has() {
        return groups != null && !groups.isEmpty();
    }

    static void clear() {
        groups = null;
        index = 0;
    }
}
