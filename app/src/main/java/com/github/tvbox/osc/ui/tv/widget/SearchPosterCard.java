package com.github.tvbox.osc.ui.tv.widget;

import android.content.Context;
import android.graphics.Rect;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.constraintlayout.widget.ConstraintLayout;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.util.ImgUtil;

/**
 * Poster card of the search result grids (item_search.xml) and home recommendations (item_user_hot_vod.xml).
 * Owns focus-driven scaling and title marquee so adapters only call {@link #bind}.
 */
public class SearchPosterCard extends ConstraintLayout {
    private static final float FOCUS_SCALE = 1.06f;
    private static final long FOCUS_ANIM_MS = 150L;

    private TextView tvName;
    private TextView tvSite;
    private TextView tvNote;
    private ImageView ivThumb;

    public SearchPosterCard(Context context) {
        super(context);
    }

    public SearchPosterCard(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    public SearchPosterCard(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    @Override
    protected void onFinishInflate() {
        super.onFinishInflate();
        tvName = findViewById(R.id.tvName);
        tvSite = findViewById(R.id.tvSite);
        tvNote = findViewById(R.id.tvNote);
        ivThumb = findViewById(R.id.ivThumb);
    }

    public void bind(Movie.Video item, String sourceName) {
        // singleLine transformation renders line breaks in the title as spaces.
        tvName.setText(item.name == null ? "" : item.name);
        bindBadge(tvSite, sourceName);
        bindBadge(tvNote, item.note);
        ImgUtil.loadPoster(item.pic, ivThumb);
        // Rebind may reuse a card that was scaled or marqueeing for another item.
        animate().cancel();
        setScale(isFocused() ? FOCUS_SCALE : 1f);
        syncTitleMarquee();
    }

    private void bindBadge(TextView badge, String text) {
        boolean hasText = !TextUtils.isEmpty(text);
        badge.setVisibility(hasText ? View.VISIBLE : View.GONE);
        if (hasText) {
            badge.setText(text);
        }
    }

    @Override
    protected void onFocusChanged(boolean gainFocus, int direction, Rect previouslyFocusedRect) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect);
        float target = gainFocus ? FOCUS_SCALE : 1f;
        animate().scaleX(target).scaleY(target)
                .setDuration(FOCUS_ANIM_MS)
                .setInterpolator(new DecelerateInterpolator())
                .start();
        syncTitleMarquee();
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        syncTitleMarquee();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        syncTitleMarquee();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        syncTitleMarquee();
    }

    @Override
    protected void onDetachedFromWindow() {
        animate().cancel();
        setScale(isFocused() ? FOCUS_SCALE : 1f);
        super.onDetachedFromWindow();
        stopTitleMarquee();
    }

    private void setScale(float scale) {
        setScaleX(scale);
        setScaleY(scale);
    }

    private void syncTitleMarquee() {
        if (tvName == null) {
            return;
        }
        boolean shouldScroll = isFocused() && hasWindowFocus() && isShown() && isAttachedToWindow();
        if (shouldScroll) {
            tvName.setEllipsize(TextUtils.TruncateAt.MARQUEE);
            tvName.setSelected(true);
        } else {
            stopTitleMarquee();
        }
    }

    private void stopTitleMarquee() {
        if (tvName == null) {
            return;
        }
        // Deselect before changing ellipsize so TextView stops and rewinds the marquee.
        tvName.setSelected(false);
        tvName.setEllipsize(TextUtils.TruncateAt.END);
    }
}
