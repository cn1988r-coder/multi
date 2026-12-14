package com.multitv.player.player;

/**
 * Motor de reprodução intercambiável. Duas implementações reais:
 * ExoEngine (media3/ExoPlayer) e SystemEngine (android.media.MediaPlayer).
 * A troca é feita pela engrenagem do player, sem sair da tela.
 */
public interface PlayerEngine {

    interface Listener {
        void onBuffering(boolean buffering);
        void onReady();
        void onEnded();
        void onError(String message);
    }

    void setListener(Listener listener);

    /** Carrega e toca a URL (stream ao vivo ou arquivo sob demanda). */
    void load(String url);

    void play();
    void pause();
    boolean isPlaying();

    /** Busca (somente VOD; ao vivo é ignorado pelo motor). */
    void seekTo(long positionMs);
    long getPositionMs();
    long getDurationMs();

    /** Taxa estimada em bits/s, ou -1 se o motor não mede. */
    long getBitrateBps();

    /** Libera tudo. Depois disto o motor não deve ser reutilizado. */
    void release();
}
