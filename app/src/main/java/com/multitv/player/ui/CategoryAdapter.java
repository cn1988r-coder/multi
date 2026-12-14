package com.multitv.player.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import com.multitv.player.R;
import com.multitv.player.data.Models;

import java.util.ArrayList;
import java.util.List;

/** Lista vertical de categorias (TV, Filmes, Séries). */
public final class CategoryAdapter extends RecyclerView.Adapter<CategoryAdapter.Holder> {

    public interface Listener {
        void onCategoryFocused(int position, Models.Category category);
        void onCategoryClicked(int position, Models.Category category);
    }

    private final List<Models.Category> items = new ArrayList<>();
    private final Listener listener;
    private int selectedPos = -1;

    public CategoryAdapter(Listener listener) { this.listener = listener; }

    public void setItems(List<Models.Category> cats) {
        items.clear();
        if (cats != null) items.addAll(cats);
        selectedPos = -1;
        notifyDataSetChanged();
    }

    public void setSelected(int pos) {
        int old = selectedPos;
        selectedPos = pos;
        if (old >= 0) notifyItemChanged(old);
        if (pos >= 0) notifyItemChanged(pos);
    }

    public Models.Category get(int pos) { return items.get(pos); }
    public int size() { return items.size(); }

    
    @Override
    public Holder onCreateViewHolder(ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
            .inflate(R.layout.item_category, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(Holder h, int position) {
        final Models.Category c = items.get(position);
        h.text.setText(c.name);
        h.itemView.setSelected(position == selectedPos);
        h.itemView.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) listener.onCategoryFocused(h.getAdapterPosition(), c);
        });
        h.itemView.setOnClickListener(v -> listener.onCategoryClicked(h.getAdapterPosition(), c));
    }

    @Override public int getItemCount() { return items.size(); }

    static final class Holder extends RecyclerView.ViewHolder {
        final TextView text;
        Holder(View v) {
            super(v);
            text = (TextView) v;
        }
    }
}
