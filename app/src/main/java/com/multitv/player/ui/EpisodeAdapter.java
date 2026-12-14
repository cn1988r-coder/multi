package com.multitv.player.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import com.multitv.player.R;
import com.multitv.player.data.Models;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Lista de episódios de uma temporada (com progresso salvo por episódio). */
public final class EpisodeAdapter extends RecyclerView.Adapter<EpisodeAdapter.Holder> {

    public interface Listener {
        void onEpisodeClicked(Models.Episode episode);
    }

    private final List<Models.Episode> items = new ArrayList<>();
    private final Listener listener;
    /** episodeId -> progresso 0..1000 (só episódios com posição salva). */
    private final Map<String, Integer> progressById = new HashMap<>();

    public EpisodeAdapter(Listener listener) { this.listener = listener; }

    public void setItems(List<Models.Episode> eps) {
        items.clear();
        if (eps != null) items.addAll(eps);
        notifyDataSetChanged();
    }

    /** Atualiza as barrinhas de progresso (chamado ao voltar do player). */
    public void setProgress(Map<String, Integer> progress) {
        progressById.clear();
        if (progress != null) progressById.putAll(progress);
        notifyDataSetChanged();
    }

    
    @Override
    public Holder onCreateViewHolder(ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
            .inflate(R.layout.item_episode, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(Holder h, int position) {
        final Models.Episode e = items.get(position);
        h.num.setText("E" + e.episodeNum);
        String title = e.title == null || e.title.isEmpty()
            ? "Episódio " + e.episodeNum : e.title;
        h.name.setText(title);
        h.dur.setText(e.duration == null ? "" : e.duration);
        Integer p = progressById.get(e.id);
        if (p != null && p > 0) {
            h.progress.setProgress(p);
            h.progress.setVisibility(View.VISIBLE);
        } else {
            h.progress.setVisibility(View.GONE);
        }
        h.itemView.setOnClickListener(v -> listener.onEpisodeClicked(e));
    }

    @Override public int getItemCount() { return items.size(); }

    static final class Holder extends RecyclerView.ViewHolder {
        final TextView num, name, dur;
        final ProgressBar progress;
        Holder(View v) {
            super(v);
            num = v.findViewById(R.id.tv_num);
            name = v.findViewById(R.id.tv_name);
            dur = v.findViewById(R.id.tv_dur);
            progress = v.findViewById(R.id.pb_ep_progress);
        }
    }
}
