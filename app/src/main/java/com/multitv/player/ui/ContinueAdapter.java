package com.multitv.player.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import com.multitv.player.R;
import com.multitv.player.data.ImageLoader;
import com.multitv.player.data.Models;

import java.util.ArrayList;
import java.util.List;

/**
 * Linhas da seção "Continuar assistindo" da Início: mini-pôster 2:3,
 * título, quanto já foi assistido e a BARRA DE PROGRESSO. Mesmo
 * desenho das linhas de Filmes/Séries (foco = bloco teal, texto
 * escurecido). A imagem entra direto na célula — sem notify global.
 */
public final class ContinueAdapter extends RecyclerView.Adapter<ContinueAdapter.Holder> {

    public interface Listener {
        void onEntryClicked(Models.ResumeEntry entry);
    }

    private final List<Models.ResumeEntry> items = new ArrayList<>();
    private final Listener listener;

    public ContinueAdapter(Listener listener) {
        this.listener = listener;
    }

    public void setItems(List<Models.ResumeEntry> entries) {
        items.clear();
        if (entries != null) items.addAll(entries);
        notifyDataSetChanged();
    }

    @Override
    public Holder onCreateViewHolder(ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_continue, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(Holder h, int position) {
        final Models.ResumeEntry e = items.get(position);
        h.name.setText(e.title);
        int pct = (int) Math.round(e.fraction() * 100);
        String kind = "episode".equals(e.kind) ? "Episódio" : "Filme";
        h.info.setText(kind + "  •  " + pct + "% assistido");
        h.progress.setProgress((int) Math.round(e.fraction() * 1000));
        ImageLoader.get().loadSized(h.poster, e.image, 48, 72);
        applyFocusColors(h, h.itemView.hasFocus());
        h.itemView.setOnFocusChangeListener((v, hasFocus) -> applyFocusColors(h, hasFocus));
        h.itemView.setOnClickListener(v -> listener.onEntryClicked(e));
    }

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
        final ProgressBar progress;

        Holder(View v) {
            super(v);
            poster = v.findViewById(R.id.iv_poster);
            name = v.findViewById(R.id.tv_name);
            info = v.findViewById(R.id.tv_info);
            progress = v.findViewById(R.id.pb_progress);
        }
    }
}
