package com.github.tvbox.osc.ui.activity;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.BounceInterpolator; //添加放大效果
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.DiffUtil;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.github.catvod.crawler.JsLoader;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.cache.SearchHistory;
import com.github.tvbox.osc.data.SearchPresenter;
import com.github.tvbox.osc.event.InputMsgEvent;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.event.ServerEvent;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.ui.adapter.SearchHotAdapter;
import com.github.tvbox.osc.ui.adapter.SearchAdapter;
import com.github.tvbox.osc.ui.adapter.SelectDialogAdapter;
import com.github.tvbox.osc.ui.dialog.RemoteDialog;
import com.github.tvbox.osc.ui.dialog.SearchCheckboxDialog;
import com.github.tvbox.osc.ui.dialog.SelectDialog;
import com.github.tvbox.osc.ui.tv.QRCodeGen;
import com.github.tvbox.osc.ui.tv.widget.CustomEditText;
import com.github.tvbox.osc.ui.tv.widget.SearchKeyboard;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.SearchHelper;
import com.github.tvbox.osc.util.SettingsUtil;
import com.github.tvbox.osc.viewmodel.SourceViewModel;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.Response;
import com.orhanobut.hawk.Hawk;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7GridLayoutManager;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;
import com.yang.flowlayoutlibrary.FlowLayout;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import me.jessyan.autosize.utils.AutoSizeUtils;

/**
 * @author pj567
 * @date :2020/12/23
 * @description:
 */
public class SearchActivity extends BaseActivity {
    private static final String HOT_BOARD_TAG = "hot_board";
    private static final String TENCENT_HOT_URL = "https://pbaccess.video.qq.com/trpc.tencentvideohotlistdata.hotlistdata.DoSearchHotListHttp/getSearchHotListHttp";
    private static final String TENCENT_HOT_REFERER = "https://v.qq.com/ranks/pages/index.html?t=hotsearch";
    private static final String DOUBAN_REFERER = "https://m.douban.com/movie/";
    private static final String DOUBAN_UA = "Mozilla/5.0 (iPhone; CPU iPhone OS 16_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.0 Mobile/15E148 Safari/604.1";
    private static final int HOT_WORD_LIMIT = 12;
    private static final ArrayList<SearchHotAdapter.Item> boardCache = new ArrayList<>();

    private FrameLayout llLayout;
    private LinearLayout historyRoot;
    private TvRecyclerView mGridView;
    private TvRecyclerView mGridViewWord;
    private SourceViewModel sourceViewModel;
    private CustomEditText etSearch;
    private TextView tvSearch;
    private TextView tvClear;
    private SearchKeyboard keyboard;
    private TextView tvAddress;
    private ImageView ivQRCode;
    private SearchAdapter searchAdapter;
    private SearchHotAdapter wordAdapter;
    private String searchTitle = "";
    private ImageView tvSearchCheckbox;
    private TextView filterBtn;

    private RelativeLayout searchTips;
    private FlowLayout tv_history;
    private LinearLayout llWord;

    private ImageView clearHistory;
    private SearchPresenter searchPresenter;

    private String sKey;
    public String keyword;

    private TextView tHotSearchText;
    private HashMap<String, String> mCheckSources = null;
    private SearchCheckboxDialog mSearchCheckboxDialog = null;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_search;
    }

    private static Boolean hasKeyBoard;

    @Override
    protected void init() {
        disableKeyboard(SearchActivity.this);
        initView();
        initViewModel();
        initData();
    }

    /*
     * 禁止软键盘
     * @param activity Activity
     */
    public static void disableKeyboard(Activity activity) {
        hasKeyBoard = false;
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
    }

    /*
     * 启用软键盘
     * @param activity Activity
     */
    public static void enableKeyboard(Activity activity) {
        hasKeyBoard = true;
        activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
    }

    public void openSystemKeyBoard() {
        InputMethodManager imm = (InputMethodManager) this.getSystemService(Context.INPUT_METHOD_SERVICE);
        imm.showSoftInput(this.getCurrentFocus(), InputMethodManager.SHOW_FORCED);
    }

    public void hideSystemKeyBoard() {
        InputMethodManager imm = (InputMethodManager) this.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm.isActive()) {
            imm.hideSoftInputFromWindow(etSearch.getApplicationWindowToken(), InputMethodManager.RESULT_UNCHANGED_SHOWN);
        }
    }

    private boolean isKeyboardHidden() {
        final View rootView = getWindow().getDecorView().findViewById(android.R.id.content);
        Rect r = new Rect();
        rootView.getWindowVisibleDisplayFrame(r);
        return rootView.getBottom() == r.bottom;
    }

    private List<Runnable> pauseRunnable = null;

    @Override
    protected void onResume() {
        super.onResume();
        if (pauseRunnable != null && pauseRunnable.size() > 0) {
            allRunCount.set(pauseRunnable.size());
            if (sourceViewModel != null) {
                sourceViewModel.initExecutor();
                for (Runnable runnable : pauseRunnable) {
                    sourceViewModel.execute(runnable);
                }
            }
            pauseRunnable.clear();
            pauseRunnable = null;
        }
    }

    private void initView() {
        EventBus.getDefault().register(this);
        llLayout = findViewById(R.id.llLayout);
        historyRoot = findViewById(R.id.historyRoot);
        llWord = findViewById(R.id.llWord);
        etSearch = findViewById(R.id.etSearch);
        tvSearch = findViewById(R.id.tvSearch);
        tvSearchCheckbox = findViewById(R.id.tvSearchCheckbox);
        filterBtn = findViewById(R.id.filterBtn);
        tHotSearchText = findViewById(R.id.mHotSearch_text);
        searchTips = findViewById(R.id.search_tips);
        tv_history = findViewById(R.id.tv_history);
        clearHistory = findViewById(R.id.clear_history);
        tvClear = findViewById(R.id.tvClear);
        tvAddress = findViewById(R.id.tvAddress);
        ivQRCode = findViewById(R.id.ivQRCode);
        mGridView = findViewById(R.id.mGridView);
        keyboard = findViewById(R.id.keyBoardRoot);
        mGridViewWord = findViewById(R.id.mGridViewWord);
        mGridViewWord.setLayoutManager(new V7GridLayoutManager(this.mContext, 2));
        wordAdapter = new SearchHotAdapter();
        mGridViewWord.setAdapter(wordAdapter);


        wordAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                SearchHotAdapter.Item item = wordAdapter.getItem(position);
                if (item == null || item.getItemType() != SearchHotAdapter.Item.WORD) {
                    return;
                }
                keyword = item.getText();
                String[] split = keyword.split("\uFEFF");
                keyword = split[split.length - 1];
                etSearch.setText(keyword);
                if (Hawk.get(HawkConfig.FAST_SEARCH_MODE, true)) {
                    Bundle bundle = new Bundle();
                    bundle.putString("title", keyword);
                    refreshSearchHistory(keyword);
                    jumpActivity(FastSearchActivity.class, bundle);
                } else {
                    search(keyword);
                }
            }
        });
        mGridView.setHasFixedSize(false);
        // lite
        if (Hawk.get(HawkConfig.SEARCH_VIEW, 0) == 0) {
            // 添加放大效果 (poster cards scale themselves, see SearchPosterCard)
            mGridView.setOnItemListener(new TvRecyclerView.OnItemListener() {
                @Override
                public void onItemPreSelected(TvRecyclerView parent, View itemView, int position) {
                    itemView.animate().scaleX(1.0f).scaleY(1.0f).setDuration(300).setInterpolator(new BounceInterpolator()).start();
                }

                @Override
                public void onItemSelected(TvRecyclerView parent, View itemView, int position) {
                    itemView.animate().scaleX(1.06f).scaleY(1.06f).setDuration(300).setInterpolator(new BounceInterpolator()).start();
                }

                @Override
                public void onItemClick(TvRecyclerView parent, View itemView, int position) {

                }
            });
            mGridView.setLayoutManager(new V7LinearLayoutManager(this.mContext, 1, false));
        } else {
            // with preview
            mGridView.setLayoutManager(new V7GridLayoutManager(this.mContext, 5));
        }
        searchAdapter = new SearchAdapter();
        mGridView.setAdapter(searchAdapter);
        searchAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                FastClickCheckUtil.check(view);
                Movie.Video video = searchAdapter.getData().get(position);
                if (video != null) {
                    try {
                        if (sourceViewModel != null) {
                            pauseRunnable = sourceViewModel.shutdownNow();
                            JsLoader.stopAll();
                            sourceViewModel.destroyExecutor();
                        }
                    } catch (Throwable th) {
                        th.printStackTrace();
                    }
                    Bundle bundle = new Bundle();
                    bundle.putString("id", video.id);
                    bundle.putString("sourceKey", video.sourceKey);
                    jumpActivity(DetailActivity.class, bundle);
                }
            }
        });
        tvSearch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                if (!TextUtils.isEmpty(keyword)) {
                    if (Hawk.get(HawkConfig.FAST_SEARCH_MODE, true)) {
                        Bundle bundle = new Bundle();
                        bundle.putString("title", keyword);
                        refreshSearchHistory(keyword);
                        jumpActivity(FastSearchActivity.class, bundle);
                    } else {
                        search(keyword);
                    }
                } else {
                    Toast.makeText(mContext, getString(R.string.search_input), Toast.LENGTH_SHORT).show();
                }
            }
        });
        tvClear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                etSearch.setText("");
                showSearchIdle();
                if (wordAdapter.getItemCount() > 0) {
                    mGridViewWord.smoothScrollToPosition(0);
                }
                cancel();
            }
        });

        this.etSearch.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            public void afterTextChanged(Editable s) {
                keyword = s.toString().trim();
                if (TextUtils.isEmpty(keyword)) {
                    cancel();
                    showSearchIdle();
                }
            }
        });
        etSearch.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (keyCode == KeyEvent.KEYCODE_ENTER) {
                    hideSystemKeyBoard();
                }
                return false;
            }
        });
        etSearch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
//                Toast.makeText(mContext,"点击",Toast.LENGTH_SHORT).show();
                if (!hasKeyBoard) enableKeyboard(SearchActivity.this);
                openSystemKeyBoard();//再次尝试拉起键盘
                SearchActivity.this.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
            }
        });
        etSearch.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View view, int keyCode, KeyEvent keyEvent) {
                if (isKeyboardHidden()) {
                    if (keyEvent.getAction() == KeyEvent.ACTION_DOWN) {
                        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
                            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                                    .showSoftInput(etSearch, 0);
                            return false;
                        }
                    } else if (keyEvent.getAction() == KeyEvent.ACTION_UP) {
                        int len = etSearch.getText().length();
                        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
                            // Avoid show ime keyboard bug
                            return true;
                        } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                            etSearch.focusSearch(View.FOCUS_DOWN).requestFocus();
                            return true;
                        } else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && (len == 0 || etSearch.getSelectionStart() == len)) {
                            etSearch.focusSearch(View.FOCUS_RIGHT).requestFocus();
                            return true;
                        }
                    }
                }
                return false;
            }
        });
        clearHistory.setOnClickListener(v -> {
            searchPresenter.clearSearchHistory();
            initSearchHistory();
        });

        keyboard.setOnSearchKeyListener(new SearchKeyboard.OnSearchKeyListener() {
            @Override
            public void onSearchKey(int pos, String key) {
                if (pos > 1) {
                    String text = etSearch.getText().toString().trim();
                    text += key;
                    etSearch.setText(text);
                    if (text.length() > 0) {
                        loadRec(text);
                    }
                } else if (pos == 1) {
                    String text = etSearch.getText().toString().trim();
                    if (text.length() > 0) {
                        text = text.substring(0, text.length() - 1);
                        etSearch.setText(text);
                    }
                    if (text.length() > 0) {
                        loadRec(text);
                    }
                    if (text.length() == 0) {
                        showSearchIdle();
                        if (wordAdapter.getItemCount() > 0) {
                            mGridViewWord.smoothScrollToPosition(0);
                        }
                    }
                } else if (pos == 0) {
                    RemoteDialog remoteDialog = new RemoteDialog(mContext);
                    remoteDialog.show();
                }
            }
        });
        setLoadSir(llLayout);
        this.sKey = (String) SettingsUtil.hkGet(HawkConfig.SEARCH_FILTER_KEY, "");
        String string;
        if (TextUtils.isEmpty(this.sKey)) {
            string = "全局搜索";
        } else if (this.sKey.equals("filter__home")) {
            string = "默认源: " + ApiConfig.get().getHomeSourceBean().getName();
        } else {
            SourceBean sourceBean = ApiConfig.get().getSource(this.sKey);
            string = sourceBean != null ? sourceBean.getName() : "全局搜索";
        }
        filterBtn.setSelected(true);//能动起来的关键代码
        filterBtn.setText(string);
        filterBtn.setOnClickListener(new View.OnClickListener() {

            @Override
            public void onClick(View view) {
                int i;
                List<SourceBean> requestList = new ArrayList<>(ApiConfig.get().getSourceBeanList());
                if (requestList.size() > 0) {
                    ArrayList<SourceBean> siteKey = new ArrayList<>();
                    for (SourceBean bean : requestList) {
                        if (!bean.isSearchable()) {
                            continue;
                        }
                        if (mCheckSources != null && !mCheckSources.containsKey(bean.getKey())) {
                            continue;
                        }
                        siteKey.add(bean);
                    }
                    SourceBean homeSource = ApiConfig.get().getHomeSourceBean();
                    SourceBean gs0 = new SourceBean();
                    gs0.setKey("filter__home");
                    gs0.setName("默认源: " + homeSource.getName());
                    siteKey.remove(homeSource);
                    siteKey.add(0, gs0);
                    SourceBean gs1 = new SourceBean();
                    gs1.setKey("");
                    gs1.setName("全局搜索");
                    siteKey.add(0, gs1);

                    if (TextUtils.isEmpty(sKey)) {
                        i = 0;
                    } else if (sKey.equals("filter__home")) {
                        i = 1;
                    } else {
                        SourceBean sourceBean = ApiConfig.get().getSource(sKey);
                        if (sourceBean != null) {
                            i = siteKey.indexOf(sourceBean);
                        } else {
                            i = -1;
                        }
                    }

                    SelectDialog<SourceBean> dialog = new SelectDialog<>(SearchActivity.this);
                    TvRecyclerView tvRecyclerView = dialog.findViewById(R.id.list);
                    int spanCount;
                    spanCount = (int) Math.floor(siteKey.size() / 10.0);
                    spanCount = Math.min(spanCount, 3);
                    tvRecyclerView.setLayoutManager(new V7GridLayoutManager(dialog.getContext(), spanCount + 1));
                    ConstraintLayout cl_root = dialog.findViewById(R.id.cl_root);
                    ViewGroup.LayoutParams clp = cl_root.getLayoutParams();
                    clp.width = AutoSizeUtils.mm2px(dialog.getContext(), 340 + 250 * spanCount);
                    dialog.setTip("搜索数据源");
                    dialog.setAdapter(tvRecyclerView, new SelectDialogAdapter.SelectDialogInterface<SourceBean>() {
                        @Override
                        public void click(SourceBean value, int pos) {
                            filterBtn.setText(value.getName());
                            sKey = value.getKey();
                            SettingsUtil.hkPut(HawkConfig.SEARCH_FILTER_KEY, sKey);
                            dialog.dismiss();
                            //search(wd)
                        }

                        @Override
                        public String getDisplay(SourceBean val) {
                            return val.getName();
                        }
                    }, new DiffUtil.ItemCallback<SourceBean>() {
                        @Override
                        public boolean areItemsTheSame(@NonNull @NotNull SourceBean oldItem, @NonNull @NotNull SourceBean newItem) {
                            return oldItem == newItem;
                        }

                        @Override
                        public boolean areContentsTheSame(@NonNull @NotNull SourceBean oldItem, @NonNull @NotNull SourceBean newItem) {
                            return oldItem.getKey().equals(newItem.getKey());
                        }
                    }, siteKey, i);
                    dialog.show();
                } else {
                    Toast.makeText(mContext, "无搜索源", Toast.LENGTH_SHORT).show();
                }
            }
        });

        tvSearchCheckbox.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (mSearchCheckboxDialog == null) {
                    List<SourceBean> allSourceBean = ApiConfig.get().getSourceBeanList();
                    List<SourceBean> searchAbleSource = new ArrayList<>();
                    for (SourceBean sourceBean : allSourceBean) {
                        if (sourceBean.isSearchable()) {
                            searchAbleSource.add(sourceBean);
                        }
                    }
                    mSearchCheckboxDialog = new SearchCheckboxDialog(SearchActivity.this, searchAbleSource, mCheckSources);
                }
                mSearchCheckboxDialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override
                    public void onDismiss(DialogInterface dialog) {
                        dialog.dismiss();
                    }
                });
                mSearchCheckboxDialog.show();
            }
        });
    }

    private void refreshSearchHistory(String keyword2) {
        if (!this.searchPresenter.keywordsExist(keyword2)) {
            this.searchPresenter.addKeyWordsTodb(keyword2);
            initSearchHistory();
        }
    }

    private void initSearchHistory() {
        ArrayList<SearchHistory> searchHistory = this.searchPresenter.getSearchHistory();
        List<String> historyList = new ArrayList<>();
        for (SearchHistory history : searchHistory) {
            historyList.add(history.searchKeyWords);
        }
        Collections.reverse(historyList);
        tv_history.setViews(historyList, new FlowLayout.OnItemClickListener() {
            public void onItemClick(String content) {
                etSearch.setText(content);
                if (Hawk.get(HawkConfig.FAST_SEARCH_MODE, true)) {
                    Bundle bundle = new Bundle();
                    bundle.putString("title", content);
                    refreshSearchHistory(content);
                    jumpActivity(FastSearchActivity.class, bundle);
                } else {
                    search(content);
                    //etSearch.setSelection(etSearch.getText().length());
                }
            }
        });
    }

    private void initViewModel() {
        sourceViewModel = new ViewModelProvider(this).get(SourceViewModel.class);
        searchPresenter = new SearchPresenter();
    }

    /**
     * 拼音联想
     */
    private void loadRec(String key) {
        final String requestKey = key;
        OkGo.get("https://tv.aiseet.atianqi.com/i-tvbin/qtv_video/search/get_search_smart_box")
                .params("format", "json")
                .params("page_num", 0)
                .params("page_size", 50) //随便改
                .params("key", key)
                .execute(new AbsCallback() {
                    @Override
                    public void onSuccess(Response response) {
                        if (!isAlive() || !requestKey.equals(keyword)) {
                            return;
                        }
                        try {
                            ArrayList<String> suggestions = new ArrayList<>();
                            String result = (String) response.body();
                            Gson gson = new Gson();
                            JsonElement json = gson.fromJson(result, JsonElement.class);
                            JsonArray groupDataArr = json.getAsJsonObject()
                                    .get("data").getAsJsonObject()
                                    .get("search_data").getAsJsonObject()
                                    .get("vecGroupData").getAsJsonArray()
                                    .get(0).getAsJsonObject()
                                    .get("group_data").getAsJsonArray();
                            for (JsonElement groupDataElement : groupDataArr) {
                                JsonObject groupData = groupDataElement.getAsJsonObject();
                                String keywordTxt = groupData.getAsJsonObject("dtReportInfo")
                                        .getAsJsonObject("reportData")
                                        .get("keyword_txt").getAsString();
                                suggestions.add(keywordTxt.trim());
                            }
                            showSuggestions(suggestions);
                        } catch (Throwable th) {
                            th.printStackTrace();
                        }
                    }

                    @Override
                    public String convertResponse(okhttp3.Response response) throws Throwable {
                        return response.body().string();
                    }
                });
    }

    private void initData() {
        showSuccess();
        mGridView.setVisibility(View.GONE);
        refreshQRCode();
        initCheckedSourcesForSearch();
        initSearchHistory();
        Intent intent = getIntent();
        String title = intent == null ? null : intent.getStringExtra("title");
        if (title != null && !title.trim().isEmpty()) {
            title = title.trim();
            etSearch.setText(title);
            etSearch.setSelection(etSearch.length());
            if (Hawk.get(HawkConfig.FAST_SEARCH_MODE, true)) {
                Bundle bundle = new Bundle();
                bundle.putString("title", title);
                refreshSearchHistory(title);
                jumpActivity(FastSearchActivity.class, bundle);
            } else {
                search(title);
            }
        }
        if (!boardCache.isEmpty()) {
            showBoards();
            return;
        }
        loadHotBoards();
    }

    private void showSearchIdle() {
        showSuccess();
        historyRoot.setVisibility(View.VISIBLE);
        tv_history.setVisibility(View.VISIBLE);
        searchTips.setVisibility(View.VISIBLE);
        llWord.setVisibility(View.VISIBLE);
        mGridView.setVisibility(View.GONE);
        showBoards();
    }

    private void showBoards() {
        tHotSearchText.setVisibility(View.GONE);
        wordAdapter.setNewData(new ArrayList<>(boardCache));
    }

    private void showSuggestions(List<String> words) {
        tHotSearchText.setVisibility(View.VISIBLE);
        tHotSearchText.setText(R.string.act_search_guess);
        List<SearchHotAdapter.Item> items = new ArrayList<>();
        for (String word : words) {
            if (TextUtils.isEmpty(word)) {
                continue;
            }
            items.add(SearchHotAdapter.word(word.trim()));
        }
        wordAdapter.setNewData(items);
        if (!items.isEmpty()) {
            mGridViewWord.smoothScrollToPosition(0);
        }
    }

    private boolean isAlive() {
        return !isFinishing() && !isDestroyed();
    }

    private void loadHotBoards() {
        OkGo.<String>get(TENCENT_HOT_URL)
                .tag(HOT_BOARD_TAG)
                .headers("Referer", TENCENT_HOT_REFERER)
                .params("ChannelID", "")
                .params("PageNum", "0")
                .params("PageSize", String.valueOf(HOT_WORD_LIMIT))
                .params("SceneID", "2")
                .execute(new AbsCallback<String>() {
                    @Override
                    public void onSuccess(Response<String> response) {
                        if (!isAlive()) {
                            return;
                        }
                        List<SearchHotAdapter.Item> items = boardsFromChannels(parseTencentBoards(response.body()));
                        if (hasWord(items)) {
                            publishBoards(items);
                        } else {
                            loadDoubanBoards();
                        }
                    }

                    @Override
                    public void onError(Response<String> response) {
                        if (isAlive()) {
                            loadDoubanBoards();
                        }
                    }

                    @Override
                    public String convertResponse(okhttp3.Response response) throws Throwable {
                        if (response.body() == null) {
                            throw new IllegalStateException("empty hot board");
                        }
                        return response.body().string();
                    }
                });
    }

    private Map<String, List<String>> parseTencentBoards(String body) {
        Map<String, List<String>> byChannel = new HashMap<>();
        try {
            JsonObject data = JsonParser.parseString(body).getAsJsonObject().getAsJsonObject("data");
            if (data == null || !data.has("ErrCode") || data.get("ErrCode").getAsInt() != 0) {
                return byChannel;
            }
            JsonArray results = data.getAsJsonArray("Results");
            if (results == null) {
                return byChannel;
            }
            for (JsonElement element : results) {
                JsonObject channel = element.getAsJsonObject();
                if (!channel.has("ChannelID") || !channel.has("Result") || channel.get("Result").isJsonNull()) {
                    continue;
                }
                JsonObject result = channel.getAsJsonObject("Result");
                if (!result.has("ListInfo") || result.get("ListInfo").isJsonNull()) {
                    continue;
                }
                List<String> words = new ArrayList<>();
                for (JsonElement wordElement : result.getAsJsonArray("ListInfo")) {
                    JsonObject word = wordElement.getAsJsonObject();
                    if (!word.has("Query") || word.get("Query").isJsonNull()) {
                        continue;
                    }
                    String query = word.get("Query").getAsString().trim();
                    if (!query.isEmpty() && words.size() < HOT_WORD_LIMIT) {
                        words.add(query);
                    }
                }
                if (!words.isEmpty()) {
                    byChannel.put(channel.get("ChannelID").getAsString(), words);
                }
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
        return byChannel;
    }

    private List<SearchHotAdapter.Item> boardsFromChannels(Map<String, List<String>> byChannel) {
        List<SearchHotAdapter.Item> items = new ArrayList<>();
        appendSection(items, getString(R.string.act_search_trend), false, byChannel.get("0"));
        appendSection(items, getString(R.string.act_search_board_tv), true, byChannel.get("2"));
        appendSection(items, getString(R.string.act_search_board_movie), true, byChannel.get("1"));
        appendSection(items, getString(R.string.act_search_board_variety), true, byChannel.get("10"));
        return items;
    }

    private void appendSection(List<SearchHotAdapter.Item> items, String title, boolean accent, List<String> words) {
        if (words == null || words.isEmpty()) {
            return;
        }
        items.add(SearchHotAdapter.header(title, accent));
        for (String word : words) {
            if (!TextUtils.isEmpty(word)) {
                items.add(SearchHotAdapter.word(word));
            }
        }
    }

    private boolean hasWord(List<SearchHotAdapter.Item> items) {
        for (SearchHotAdapter.Item item : items) {
            if (item.getItemType() == SearchHotAdapter.Item.WORD) {
                return true;
            }
        }
        return false;
    }

    private void publishBoards(List<SearchHotAdapter.Item> items) {
        if (!isAlive() || !hasWord(items)) {
            return;
        }
        boardCache.clear();
        boardCache.addAll(items);
        if (TextUtils.isEmpty(keyword)) {
            showBoards();
        }
    }

    private void loadDoubanBoards() {
        final String[] titles = new String[]{
                getString(R.string.act_search_board_tv),
                getString(R.string.act_search_board_movie),
                getString(R.string.act_search_board_variety)
        };
        final String[] keys = new String[]{"tv_hot", "movie_hot_gaia", "tv_variety_show"};
        final List<List<String>> words = new ArrayList<>();
        for (int i = 0; i < keys.length; i++) {
            words.add(new ArrayList<String>());
        }
        final AtomicInteger pending = new AtomicInteger(keys.length);
        for (int i = 0; i < keys.length; i++) {
            final int index = i;
            OkGo.<String>get("https://m.douban.com/rexxar/api/v2/subject_collection/" + keys[i] + "/items")
                    .tag(HOT_BOARD_TAG)
                    .headers("Referer", DOUBAN_REFERER)
                    .headers("User-Agent", DOUBAN_UA)
                    .params("start", "0")
                    .params("count", String.valueOf(HOT_WORD_LIMIT))
                    .params("for_mobile", "1")
                    .execute(new AbsCallback<String>() {
                        @Override
                        public void onSuccess(Response<String> response) {
                            words.get(index).addAll(parseDoubanTitles(response.body()));
                            finishDouban(titles, words, pending);
                        }

                        @Override
                        public void onError(Response<String> response) {
                            finishDouban(titles, words, pending);
                        }

                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() == null) {
                                throw new IllegalStateException("empty douban board");
                            }
                            return response.body().string();
                        }
                    });
        }
    }

    private void finishDouban(String[] titles, List<List<String>> words, AtomicInteger pending) {
        if (pending.decrementAndGet() != 0 || !isAlive()) {
            return;
        }
        List<SearchHotAdapter.Item> items = new ArrayList<>();
        for (int i = 0; i < titles.length; i++) {
            appendSection(items, titles[i], true, words.get(i));
        }
        publishBoards(items);
    }

    private List<String> parseDoubanTitles(String body) {
        List<String> titles = new ArrayList<>();
        try {
            JsonArray items = JsonParser.parseString(body).getAsJsonObject().getAsJsonArray("subject_collection_items");
            if (items == null) {
                return titles;
            }
            for (JsonElement element : items) {
                JsonObject item = element.getAsJsonObject();
                if (!item.has("title") || item.get("title").isJsonNull()) {
                    continue;
                }
                String title = item.get("title").getAsString().trim();
                if (!title.isEmpty() && titles.size() < HOT_WORD_LIMIT) {
                    titles.add(title);
                }
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
        return titles;
    }

    private void refreshQRCode() {
        String address = ControlManager.get().getAddress(false);
        tvAddress.setText(String.format("远程搜索使用手机/电脑扫描下面二维码或者直接浏览器访问地址\n%s", address));
        ivQRCode.setImageBitmap(QRCodeGen.generateBitmap(address, 300, 300));
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void server(ServerEvent event) {
        if (event.type == ServerEvent.SERVER_SEARCH) {
            String title = (String) event.obj;
            showLoading();
            if (Hawk.get(HawkConfig.FAST_SEARCH_MODE, true)) {
                Bundle bundle = new Bundle();
                bundle.putString("title", title);
                refreshSearchHistory(title);
                jumpActivity(FastSearchActivity.class, bundle);
            } else {
                search(title);
            }
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void refresh(RefreshEvent event) {
        if (event.type == RefreshEvent.TYPE_SEARCH_RESULT) {
            if (event.session != searchSession) return;
            try {
                searchData(event.obj == null ? null : (AbsXml) event.obj);
            } catch (Exception e) {
                searchData(null);
            }
        }
    }

    private void initCheckedSourcesForSearch() {
        mCheckSources = SearchHelper.getSourcesForSearch();
    }

    private void search(String title) {
        cancel();
        showLoading();
        this.searchTitle = title;
        mGridView.setVisibility(View.GONE);
        searchAdapter.setNewData(new ArrayList<>());
        refreshSearchHistory(title);
        searchResult();
    }

    private AtomicInteger allRunCount = new AtomicInteger(0);
    private volatile int searchSession = 0;

    private void searchResult() {
        final int session = SourceViewModel.nextSearchSession();
        searchSession = session;
        try {
            sourceViewModel.initExecutor();
        } catch (Throwable th) {
            th.printStackTrace();
        } finally {
            searchAdapter.setNewData(new ArrayList<>());
            allRunCount.set(0);
        }

        List<SourceBean> searchRequestList = new ArrayList<>();

        boolean equals = this.sKey.equals("filter__home");
        if (equals) {
            SourceBean home = ApiConfig.get().getHomeSourceBean();
            if (home.isSearchable()) {
                searchRequestList.add(home);
            } else {
                Toast.makeText(mContext, "当前源不支持搜索,自动切换到全局搜索", Toast.LENGTH_SHORT).show();
                searchRequestList.addAll(ApiConfig.get().getSourceBeanList());
            }
        } else if (TextUtils.isEmpty(sKey) || ApiConfig.get().getSource(sKey) == null) {
            searchRequestList.addAll(ApiConfig.get().getSourceBeanList());
            SourceBean home = ApiConfig.get().getHomeSourceBean();
            searchRequestList.remove(home);
            searchRequestList.add(0, home);
        } else {
            searchRequestList.add(ApiConfig.get().getSource(sKey));
        }

        ArrayList<String> siteKey = new ArrayList<>();
        for (SourceBean bean : searchRequestList) {
            if (!bean.isSearchable()) {
                continue;
            }
            if (!equals && mCheckSources != null && !mCheckSources.containsKey(bean.getKey())) {
                continue;
            }
            siteKey.add(bean.getKey());
            allRunCount.incrementAndGet();
        }
        if (siteKey.isEmpty()) {
            Toast.makeText(mContext, getString(R.string.search_site), Toast.LENGTH_SHORT).show();
            showSearchIdle();
            return;
        }

        for (String key : siteKey) {
            sourceViewModel.execute(new Runnable() {
                @Override
                public void run() {
                    sourceViewModel.getSearch(key, searchTitle, session);
                }
            });
        }
    }

    private void searchData(AbsXml absXml) {
        if (absXml != null && absXml.movie != null && absXml.movie.videoList != null && absXml.movie.videoList.size() > 0) {
            List<Movie.Video> data = new ArrayList<>();
            for (Movie.Video video : absXml.movie.videoList) {
                data.add(video);
            }
            if (searchAdapter.getData().size() > 0) {
                searchAdapter.addData(data);
            } else {
                showSuccess();
                searchAdapter.setNewData(data);
                historyRoot.setVisibility(View.GONE);
                tv_history.setVisibility(View.GONE);
                searchTips.setVisibility(View.GONE);
                llWord.setVisibility(View.GONE);
                mGridView.setVisibility(View.VISIBLE);
            }
        }

        int count = allRunCount.decrementAndGet();
        if (count <= 0) {
            if (searchAdapter.getData().size() <= 0) {
                showEmpty();
            }
            cancel();
        }
    }

    private void cancel() {
        OkGo.getInstance().cancelTag(SourceViewModel.searchTag(searchSession));
    }

    private void cancelHotBoards() {
        OkGo.getInstance().cancelTag(HOT_BOARD_TAG);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        cancel();
        cancelHotBoards();
        try {
            if (sourceViewModel != null) {
                sourceViewModel.shutdownNow();
                sourceViewModel.destroyExecutor();
                JsLoader.stopAll();
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
        EventBus.getDefault().unregister(this);
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onInputMsgEvent(InputMsgEvent inputMsgEvent) {
        etSearch.setFocusableInTouchMode(true);
        etSearch.requestFocus();
        etSearch.setText(inputMsgEvent.getText());
        search(inputMsgEvent.getText());
    }
}
