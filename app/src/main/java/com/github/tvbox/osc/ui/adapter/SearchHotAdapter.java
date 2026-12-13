package com.github.tvbox.osc.ui.adapter;

import android.graphics.Color;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.chad.library.adapter.base.BaseMultiItemQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.chad.library.adapter.base.entity.MultiItemEntity;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;

import java.util.ArrayList;

public class SearchHotAdapter extends BaseMultiItemQuickAdapter<SearchHotAdapter.Item, BaseViewHolder> {

    public SearchHotAdapter() {
        super(new ArrayList<>());
        addItemType(Item.HEADER, R.layout.item_search_hot_header);
        addItemType(Item.WORD, R.layout.item_search_word_hot);
    }

    @Override
    protected void convert(BaseViewHolder helper, Item item) {
        if (item.getItemType() == Item.HEADER) {
            helper.setText(R.id.tvHotHeader, item.text);
            int color = item.accent ? ((BaseActivity) mContext).getThemeColor() : Color.WHITE;
            helper.setTextColor(R.id.tvHotHeader, color);
            helper.itemView.setFocusable(false);
            helper.itemView.setFocusableInTouchMode(false);
            return;
        }
        helper.setText(R.id.tvSearchWord, item.text);
        helper.itemView.setFocusable(true);
    }

    @Override
    public void onAttachedToRecyclerView(@NonNull RecyclerView recyclerView) {
        super.onAttachedToRecyclerView(recyclerView);
        RecyclerView.LayoutManager manager = recyclerView.getLayoutManager();
        if (!(manager instanceof GridLayoutManager)) {
            return;
        }
        final GridLayoutManager gridManager = (GridLayoutManager) manager;
        gridManager.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                if (position < 0 || position >= getData().size()) {
                    return 1;
                }
                Item item = getData().get(position);
                if (item != null && item.getItemType() == Item.HEADER) {
                    return gridManager.getSpanCount();
                }
                return 1;
            }
        });
    }

    @Override
    public void onViewAttachedToWindow(@NonNull BaseViewHolder holder) {
        super.onViewAttachedToWindow(holder);
        int position = holder.getAdapterPosition();
        Item item = getItem(position);
        if (item != null && item.getItemType() == Item.HEADER) {
            holder.itemView.setFocusable(false);
            holder.itemView.setFocusableInTouchMode(false);
        }
    }

    public static Item header(String text, boolean accent) {
        return new Item(Item.HEADER, text, accent);
    }

    public static Item word(String text) {
        return new Item(Item.WORD, text, false);
    }

    public static final class Item implements MultiItemEntity {
        public static final int HEADER = 1;
        public static final int WORD = 2;

        private final int itemType;
        private final String text;
        private final boolean accent;

        private Item(int itemType, String text, boolean accent) {
            this.itemType = itemType;
            this.text = text;
            this.accent = accent;
        }

        @Override
        public int getItemType() {
            return itemType;
        }

        public String getText() {
            return text;
        }
    }
}
