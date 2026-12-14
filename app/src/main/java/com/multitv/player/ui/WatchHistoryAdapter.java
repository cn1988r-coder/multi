package com.multitv.player.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import com.multitv.player.R;
import com.multitv.player.data.ImageLoader;
import com.multitv.player.data.Models;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Linhas do histórico de verdade: o que foi assistido (canal, filme,
 * episódio) e QUANDO — data e hora no formato brasileiro.
 */
public final class WatchHistoryAdapter extends RecyclerView.Adapter<WatchHistoryAdapter.Holder> {

    public interface Listener {
        void onItemClicked(Models.HistoryEntry entry);
    }

    private final List<Models.HistoryEntry> items = new ArrayList<>();
    private final Listener listener;
    private final SimpleDateFormat fmt =
        new SimpleDateFormat("dd/MM/yyyy  •  HH:mm", new Locale("pt", "BR"));

    public WatchHistoryAdapter(Listener listener) {
        this.listener = listener;
    }

    public void setItems(List<Models.HistoryEntry> list) {
        items.clear();
        if (list != null) items.addAll(list);
        notifyDataSetChanged();
    }

    public int size() {
        return items.size();
    }

    @Override
    public Holder onCreateViewHolder(ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
            .inflate(R.layout.item_history, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(Holder h, int position) {
        final Models.HistoryEntry e = items.get(position);
        h.name.setText(e.title);
        ImageLoader.get().loadSized(h.img, e.image, 52, 52);
        h.kind.setText(kindLabel(e.kind));
        if (e.watchedAtMs > 0) {
            h.date.setText(fmt.format(new Date(e.watchedAtMs)));
            h.date.setVisibility(View.VISIBLE);
        } else {
            h.date.setVisibility(View.GONE);
        }
        h.itemView.setOnClickListener(v -> listener.onItemClicked(e));
    }

    static String kindLabel(String kind) {
        if ("live".equals(kind)) return "TV";
        if ("movie".equals(kind)) return "Filme";
        if ("episode".equals(kind)) return "Episódio";
        return "";
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final ImageView img;
        final TextView name, kind, date;

        Holder(View v) {
            super(v);
            img = v.findViewById(R.id.iv_img);
            name = v.findViewById(R.id.tv_name);
            kind = v.findViewById(R.id.tv_kind);
            date = v.findViewById(R.id.tv_date);
        }
    }
}
