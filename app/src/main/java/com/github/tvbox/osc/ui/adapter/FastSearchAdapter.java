package com.github.tvbox.osc.ui.adapter;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.ui.tv.widget.SearchPosterCard;

import java.util.ArrayList;

public class FastSearchAdapter extends BaseQuickAdapter<Movie.Video, BaseViewHolder> {
    public FastSearchAdapter() {
        super(R.layout.item_search, new ArrayList<>());
    }

    @Override
    protected void convert(BaseViewHolder helper, Movie.Video item) {
        ((SearchPosterCard) helper.itemView).bind(item, sourceName(item.sourceKey));
    }

    private String sourceName(String sourceKey) {
        if (sourceKey == null) {
            return "";
        }
        SourceBean source = ApiConfig.get().getSource(sourceKey);
        if (source == null || source.getName() == null) {
            return "";
        }
        return source.getName();
    }
}
