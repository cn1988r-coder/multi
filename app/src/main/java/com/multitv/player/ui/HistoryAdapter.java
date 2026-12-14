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

import java.util.ArrayList;
import java.util.List;

/** Linhas de favoritos / histórico (canal, filme ou série). */
public final class HistoryAdapter extends RecyclerView.Adapter<HistoryAdapter.Holder> {

    public interface Listener {
        void onItemClicked(Models.SavedItem item);
    }

    private final List<Models.SavedItem> items = new ArrayList<>();
    private final Listener listener;

    public HistoryAdapter(Listener listener) { this.listener = listener; }

    public void setItems(List<Models.SavedItem> list) {
        items.clear();
        if (list != null) items.addAll(list);
        notifyDataSetChanged();
    }

    public int size() { return items.size(); }

    
    @Override
    public Holder onCreateViewHolder(ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
            .inflate(R.layout.item_history, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(Holder h, int position) {
        final Models.SavedItem it = items.get(position);
        h.name.setText(it.name);
        ImageLoader.get().loadSized(h.img, it.image, 52, 52);
        h.kind.setText(kindLabel(it.kind));
        h.date.setVisibility(View.GONE); // favoritos não têm data — só o histórico
        h.itemView.setOnClickListener(v -> listener.onItemClicked(it));
    }

    static String kindLabel(String kind) {
        if ("live".equals(kind)) return "TV";
        if ("movie".equals(kind)) return "Filme";
        if ("series".equals(kind)) return "Série";
        return "";
    }

    @Override public int getItemCount() { return items.size(); }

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
