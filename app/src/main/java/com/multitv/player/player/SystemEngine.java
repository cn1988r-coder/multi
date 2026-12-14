package com.multitv.player.player;

import android.media.MediaPlayer;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

/**
 * Motor 2: player nativo do Android (android.media.MediaPlayer)
 * desenhando num SurfaceView. Implementação completa: prepara de forma
 * assíncrona, trata superfície que ainda não existe (guarda a URL e
 * carrega quando a superfície é criada), busca em VOD e erros reais.
 */
public final class SystemEngine implements PlayerEngine, SurfaceHolder.Callback {

    private final SurfaceView surfaceView;
    private MediaPlayer mp;
    private Listener listener;
    private String pendingUrl;
    private boolean surfaceReady;
    private boolean released;

    public SystemEngine(SurfaceView surfaceView) {
        this.surfaceView = surfaceView;
        surfaceView.getHolder().addCallback(this);
    }

    @Override public void setListener(Listener l) { listener = l; }

    @Override
    public void load(String url) {
        if (released) return;
        if (!surfaceReady) {
            pendingUrl = url;
            if (listener != null) listener.onBuffering(true);
            return;
        }
        startLoad(url);
    }

    private void startLoad(String url) {
        releasePlayer();
        if (listener != null) listener.onBuffering(true);
        try {
            mp = new MediaPlayer();
            mp.setDisplay(surfaceView.getHolder());
            mp.setDataSource(url);
            mp.setOnPreparedListener(p -> {
                if (listener != null) {
                    listener.onBuffering(false);
                    listener.onReady();
                }
                p.start();
            });
            mp.setOnErrorListener((p, what, extra) -> {
                if (listener != null) {
                    listener.onBuffering(false);
                    listener.onError("O player do sistema não conseguiu tocar este conteúdo.");
                }
                return true;
            });
            mp.setOnCompletionListener(p -> {
                if (listener != null) listener.onEnded();
            });
            mp.setOnInfoListener((p, what, extra) -> {
                if (listener == null) return false;
                if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) listener.onBuffering(true);
                else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) listener.onBuffering(false);
                return false;
            });
            mp.prepareAsync();
        } catch (Exception e) {
            if (listener != null) {
                listener.onBuffering(false);
                listener.onError("O player do sistema não conseguiu abrir este conteúdo.");
            }
        }
    }

    private void releasePlayer() {
        if (mp != null) {
            try { mp.setOnPreparedListener(null); } catch (Exception ignored) {}
            try { mp.setOnErrorListener(null); } catch (Exception ignored) {}
            try { mp.setOnCompletionListener(null); } catch (Exception ignored) {}
            try { mp.setOnInfoListener(null); } catch (Exception ignored) {}
            try { mp.stop(); } catch (Exception ignored) {}
            try { mp.release(); } catch (Exception ignored) {}
            mp = null;
        }
    }

    @Override public void play() {
        if (mp != null) { try { mp.start(); } catch (Exception ignored) {} }
    }

    @Override public void pause() {
        if (mp != null) { try { mp.pause(); } catch (Exception ignored) {} }
    }

    @Override public boolean isPlaying() {
        if (mp == null) return false;
        try { return mp.isPlaying(); } catch (Exception e) { return false; }
    }

    @Override public void seekTo(long positionMs) {
        if (mp != null) {
            try { mp.seekTo((int) Math.min(positionMs, Integer.MAX_VALUE)); }
            catch (Exception ignored) {}
        }
    }

    @Override public long getPositionMs() {
        if (mp == null) return 0;
        try { return mp.getCurrentPosition(); } catch (Exception e) { return 0; }
    }

    @Override public long getDurationMs() {
        if (mp == null) return 0;
        try { return Math.max(0, mp.getDuration()); } catch (Exception e) { return 0; }
    }

    /** O MediaPlayer não expõe a taxa; a tela estima pelo tráfego da rede. */
    @Override public long getBitrateBps() { return -1; }

    @Override
    public void release() {
        released = true;
        pendingUrl = null;
        releasePlayer();
        surfaceView.getHolder().removeCallback(this);
    }

    // ---- SurfaceHolder.Callback ----
    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        if (pendingUrl != null && !released) {
            String u = pendingUrl;
            pendingUrl = null;
            startLoad(u);
        } else if (mp != null) {
            try { mp.setDisplay(holder); } catch (Exception ignored) {}
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        if (mp != null) {
            try { mp.setDisplay(holder); } catch (Exception ignored) {}
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        if (mp != null) {
            try { mp.setDisplay(null); } catch (Exception ignored) {}
        }
    }
}
