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
import com.multitv.player.data.QualityGrouper;

import java.util.ArrayList;
import java.util.List;

/** Lista de canais já agrupados por qualidade (multi-rate). */
public final class ChannelAdapter extends RecyclerView.Adapter<ChannelAdapter.Holder> {

    public interface Listener {
        void onChannelClicked(int position, Models.ChannelGroup group);
    }

    private final List<Models.ChannelGroup> items = new ArrayList<>();
    private final Listener listener;
    private final int layoutRes;

    public ChannelAdapter(Listener listener) {
        this(listener, R.layout.item_channel);
    }

    /**
     * Variante com outro layout de linha — o painel do OK usa
     * item_channel_panel (logo fitCenter, inteiro na célula, como no
     * player; pedido do Carlos na 1.3). Mesma geometria, mesmo bind.
     */
    public ChannelAdapter(Listener listener, int layoutRes) {
        this.listener = listener;
        this.layoutRes = layoutRes;
        setHasStableIds(true);
    }

    public void setItems(List<Models.ChannelGroup> groups) {
        items.clear();
        if (groups != null) items.addAll(groups);
        notifyDataSetChanged();
    }

    /** Acrescenta a próxima janela (paginação) sem redesenhar o que já está. */
    public void appendItems(List<Models.ChannelGroup> groups) {
        if (groups == null || groups.isEmpty()) return;
        int start = items.size();
        items.addAll(groups);
        notifyItemRangeInserted(start, groups.size());
    }

    public List<Models.ChannelGroup> items() { return items; }

    @Override
    public long getItemId(int position) {
        Models.LiveChannel def = items.get(position).defaultChannel();
        return def != null ? def.streamId : position;
    }

    
    @Override
    public Holder onCreateViewHolder(ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
            .inflate(layoutRes, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(Holder h, int position) {
        final Models.ChannelGroup g = items.get(position);
        Models.LiveChannel def = g.defaultChannel();
        h.name.setText(g.baseName);
        ImageLoader.get().loadSized(h.logo, def.icon, 72, 44);
        if (g.isMultiRate()) {
            StringBuilder sb = new StringBuilder();
            for (Models.LiveChannel v : g.variants) {
                String q = QualityGrouper.parse(v.name).quality;
                if (q != null) {
                    if (sb.length() > 0) sb.append(" · ");
                    sb.append(q);
                }
            }
            h.badge.setText(sb.toString());
            h.badge.setVisibility(View.VISIBLE);
        } else {
            h.badge.setVisibility(View.GONE);
        }
        h.itemView.setOnClickListener(v ->
            listener.onChannelClicked(h.getAdapterPosition(), g));
    }

    @Override public int getItemCount() { return items.size(); }

    static final class Holder extends RecyclerView.ViewHolder {
        final ImageView logo;
        final TextView name, badge;
        Holder(View v) {
            super(v);
            logo = v.findViewById(R.id.iv_logo);
            name = v.findViewById(R.id.tv_name);
            badge = v.findViewById(R.id.tv_badge);
        }
    }
}
