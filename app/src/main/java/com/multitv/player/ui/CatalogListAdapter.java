package com.multitv.player.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import com.multitv.player.R;
import com.multitv.player.data.ImageLoader;

import java.util.ArrayList;
import java.util.List;

/**
 * Lista de Filmes/Séries (substitui a grade de pôsteres da 1.1):
 * linhas de altura fixa com mini-pôster 2:3 à esquerda, nome em
 * destaque e linha de informação embaixo. Linha focada = bloco teal
 * sólido (bg_list_row) com o texto escurecido, igual ao desenho
 * aprovado. A imagem que chega é aplicada direto na célula — nenhum
 * notify global por chegada de imagem.
 */
public final class CatalogListAdapter extends RecyclerView.Adapter<CatalogListAdapter.Holder> {

    public interface Listener {
        void onEntryClicked(int position, PosterEntry entry);
    }

    private final List<PosterEntry> items = new ArrayList<>();
    private final Listener listener;

    public CatalogListAdapter(Listener listener) {
        this.listener = listener;
        setHasStableIds(true);
    }

    public void setItems(List<PosterEntry> entries) {
        items.clear();
        if (entries != null) items.addAll(entries);
        notifyDataSetChanged();
    }

    /** Acrescenta a próxima janela (paginação) sem redesenhar o que já está. */
    public void appendItems(List<PosterEntry> entries) {
        if (entries == null || entries.isEmpty()) return;
        int start = items.size();
        items.addAll(entries);
        notifyItemRangeInserted(start, entries.size());
    }

    @Override
    public long getItemId(int position) {
        return items.get(position).id;
    }

    @Override
    public Holder onCreateViewHolder(ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_catalog_row, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(Holder h, int position) {
        final PosterEntry e = items.get(position);
        h.name.setText(e.name);
        h.info.setText(e.info == null ? "" : e.info);
        // Decode limitado ao tamanho da célula (48x72dp); a linha já tem
        // o tamanho final no layout — a imagem só preenche o espaço.
        ImageLoader.get().loadSized(h.poster, e.image, 48, 72);
        applyFocusColors(h, h.itemView.hasFocus());
        h.itemView.setOnFocusChangeListener((v, hasFocus) -> applyFocusColors(h, hasFocus));
        h.itemView.setOnClickListener(v ->
                listener.onEntryClicked(h.getAdapterPosition(), e));
    }

    /** No bloco teal do foco, o texto escurece (igual ao desenho aprovado). */
    private void applyFocusColors(Holder h, boolean focused) {
        h.name.setTextColor(h.itemView.getContext().getColor(
                focused ? R.color.on_teal : R.color.text_primary));
        h.info.setTextColor(h.itemView.getContext().getColor(
                focused ? R.color.on_teal_dim : R.color.text_secondary));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final ImageView poster;
        final TextView name;
        final TextView info;

        Holder(View v) {
            super(v);
            poster = v.findViewById(R.id.iv_poster);
            name = v.findViewById(R.id.tv_name);
            info = v.findViewById(R.id.tv_info);
        }
    }
}
