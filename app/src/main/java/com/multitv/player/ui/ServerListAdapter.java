package com.multitv.player.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import com.multitv.player.R;
import com.multitv.player.data.ServerLists;

import java.util.ArrayList;
import java.util.List;

/** Linhas da tela de Listas: nome, servidor/usuário, selo ATIVA. */
public final class ServerListAdapter extends RecyclerView.Adapter<ServerListAdapter.Holder> {

    public interface Listener {
        void onActivate(ServerLists.Entry entry);
        void onEdit(ServerLists.Entry entry);
        void onRemove(ServerLists.Entry entry);
    }

    private final List<ServerLists.Entry> items = new ArrayList<>();
    private String activeId;
    private final Listener listener;

    public ServerListAdapter(Listener listener) {
        this.listener = listener;
        setHasStableIds(true);
    }

    public void setItems(List<ServerLists.Entry> entries, String activeId) {
        items.clear();
        if (entries != null) items.addAll(entries);
        this.activeId = activeId;
        notifyDataSetChanged();
    }

    @Override
    public long getItemId(int position) {
        return items.get(position).id.hashCode();
    }

    @Override
    public Holder onCreateViewHolder(ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
            .inflate(R.layout.item_server_list, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(Holder h, int position) {
        ServerLists.Entry e = items.get(position);
        h.name.setText(e.name);
        h.sub.setText(e.url + "  •  " + e.user);
        h.active.setVisibility(e.id.equals(activeId) ? View.VISIBLE : View.GONE);
        h.itemView.setOnClickListener(v -> listener.onActivate(e));
        h.edit.setOnClickListener(v -> listener.onEdit(e));
        h.remove.setOnClickListener(v -> listener.onRemove(e));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final TextView name, sub, active;
        final Button edit, remove;

        Holder(View v) {
            super(v);
            name = v.findViewById(R.id.tv_list_name);
            sub = v.findViewById(R.id.tv_list_sub);
            active = v.findViewById(R.id.tv_list_active);
            edit = v.findViewById(R.id.btn_list_edit);
            remove = v.findViewById(R.id.btn_list_remove);
        }
    }
}
