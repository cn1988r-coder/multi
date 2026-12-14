package com.multitv.player.ui;

/** Entrada genérica da lista de Filmes/Séries (filme ou série). */
public final class PosterEntry {
    public final int id;
    public final String name;
    public final String image;
    /** Linha de informação sob o nome (ano, nota…); "" quando não há. */
    public final String info;

    public PosterEntry(int id, String name, String image) {
        this(id, name, image, "");
    }

    public PosterEntry(int id, String name, String image, String info) {
        this.id = id;
        this.name = name;
        this.image = image;
        this.info = info == null ? "" : info;
    }
}
