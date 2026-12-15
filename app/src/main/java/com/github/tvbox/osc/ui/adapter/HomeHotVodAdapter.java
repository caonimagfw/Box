package com.github.tvbox.osc.ui.adapter;

import android.view.View;
import android.view.ViewGroup;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.ui.tv.widget.SearchPosterCard;
import com.github.tvbox.osc.util.HawkConfig;
import com.orhanobut.hawk.Hawk;

import java.util.ArrayList;

public class HomeHotVodAdapter extends BaseQuickAdapter<Movie.Video, BaseViewHolder> {

    public HomeHotVodAdapter() {
        super(R.layout.item_user_hot_vod, new ArrayList<>());
    }

    @Override
    protected BaseViewHolder onCreateDefViewHolder(ViewGroup parent, int viewType) {
        BaseViewHolder holder = super.onCreateDefViewHolder(parent, viewType);
        // The same adapter backs the single-row list (fixed card width) and the grid (cell width).
        if (((RecyclerView) parent).getLayoutManager() instanceof GridLayoutManager) {
            holder.itemView.getLayoutParams().width = ViewGroup.LayoutParams.MATCH_PARENT;
        }
        return holder;
    }

    @Override
    protected void convert(BaseViewHolder helper, Movie.Video item) {
        helper.getView(R.id.delFrameLayout).setVisibility(HawkConfig.hotVodDelete ? View.VISIBLE : View.GONE);
        ((SearchPosterCard) helper.itemView).bind(item, historySourceName(item));
    }

    /**
     * Only watch history mixes sources; recommendations share one origin, so a per-card label is noise.
     */
    private String historySourceName(Movie.Video item) {
        if (Hawk.get(HawkConfig.HOME_REC, 0) != 2) {
            return null;
        }
        SourceBean source = ApiConfig.get().getSource(item.sourceKey);
        return source == null ? null : source.getName();
    }
}
