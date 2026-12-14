package com.multitv.player.player;

import android.content.Context;

import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter;
import androidx.media3.ui.PlayerView;

/** Motor 1: media3 / ExoPlayer. */
public final class ExoEngine implements PlayerEngine {

    private final ExoPlayer player;
    private final DefaultBandwidthMeter bandwidthMeter;
    private Listener listener;

    public ExoEngine(Context context, PlayerView view) {
        bandwidthMeter = new DefaultBandwidthMeter.Builder(context).build();
        DefaultHttpDataSource.Factory httpFactory = new DefaultHttpDataSource.Factory()
            .setUserAgent("MultiTV/1.0")
            .setConnectTimeoutMs(12000)
            .setReadTimeoutMs(20000)
            .setAllowCrossProtocolRedirects(true);
        DefaultDataSource.Factory dataSourceFactory =
            new DefaultDataSource.Factory(context, httpFactory);
        dataSourceFactory.setTransferListener(bandwidthMeter);
        DefaultMediaSourceFactory mediaSourceFactory =
            new DefaultMediaSourceFactory(context).setDataSourceFactory(dataSourceFactory);

        player = new ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSourceFactory)
            .build();
        view.setPlayer(player);
        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                if (listener == null) return;
                if (state == Player.STATE_BUFFERING) listener.onBuffering(true);
                else if (state == Player.STATE_READY) {
                    listener.onBuffering(false);
                    listener.onReady();
                } else if (state == Player.STATE_ENDED) {
                    listener.onBuffering(false);
                    listener.onEnded();
                }
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                if (listener != null) {
                    listener.onBuffering(false);
                    listener.onError("O ExoPlayer não conseguiu tocar este conteúdo.");
                }
            }
        });
    }

    @Override public void setListener(Listener l) { listener = l; }

    @Override
    public void load(String url) {
        player.setMediaItem(MediaItem.fromUri(url));
        player.prepare();
        player.setPlayWhenReady(true);
    }

    @Override public void play() { player.play(); }
    @Override public void pause() { player.pause(); }
    @Override public boolean isPlaying() { return player.isPlaying(); }

    @Override public void seekTo(long positionMs) { player.seekTo(positionMs); }
    @Override public long getPositionMs() { return Math.max(0, player.getCurrentPosition()); }
    @Override public long getDurationMs() { return Math.max(0, player.getDuration()); }

    @Override public long getBitrateBps() { return bandwidthMeter.getBitrateEstimate(); }

    @Override
    public void release() {
        player.release();
    }
}
