package com.github.tvbox.osc.api;

import static com.github.tvbox.osc.util.RegexUtils.getPattern;
import android.app.Activity;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Base64;

import com.github.catvod.crawler.JarLoader;
import com.github.catvod.crawler.JsLoader;
import com.github.catvod.crawler.pyLoader;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.python.IPyLoader;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.bean.Depot;
import com.github.tvbox.osc.bean.IJKCode;
import com.github.tvbox.osc.bean.LiveChannelGroup;
import com.github.tvbox.osc.bean.LiveChannelItem;
import com.github.tvbox.osc.bean.ParseBean;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.ui.activity.HomeActivity;
import com.github.tvbox.osc.util.AES;
import com.github.tvbox.osc.util.AdBlocker;
import com.github.tvbox.osc.util.ConfigStore;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.M3U8;
import com.github.tvbox.osc.util.MD5;
import com.github.tvbox.osc.util.FileUtils;
import com.github.tvbox.osc.util.OkGoHelper;
import com.github.tvbox.osc.util.VideoParseRuler;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.Response;
import com.orhanobut.hawk.Hawk;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;

import com.github.tvbox.osc.util.LOG;
/**
 * @author pj567
 * @date :2020/12/18
 * @description:
 */
public class ApiConfig {
    private static ApiConfig instance;
    private final LinkedHashMap<String, SourceBean> sourceBeanList;
    private SourceBean mHomeSource;
    private ParseBean mDefaultParse;
    private final List<LiveChannelGroup> liveChannelGroupList;
    private JsonArray inlineLiveGroups = new JsonArray();
    private final List<ParseBean> parseBeanList;
    private List<String> vipParseFlags;
    private List<IJKCode> ijkCodes;
    private String spider = null;
    public String wallpaper = "";
    public JsonArray livePlayHeaders;
    private final SourceBean emptyHome = new SourceBean();

    private final JarLoader jarLoader = new JarLoader();
    private final JsLoader jsLoader = new JsLoader();
    private final IPyLoader pyLoader =  new pyLoader();
    private final String userAgent = "okhttp/3.15";
    private final ExecutorService configExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService jarExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ConfigCacheManager cacheManager = new ConfigCacheManager(App.getInstance().getFilesDir());
    private final AtomicReference<Call> activeConfigCall = new AtomicReference<>(null);
    private final Object loadStateLock = new Object();
    private final List<LoadConfigCallback> pendingCallbacks = new ArrayList<>();
    private String inFlightKey = null;
    private long inFlightGen = 0L;

    private final String requestAccept = "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.9";

    private ApiConfig() {
        clearLoader();
        sourceBeanList = new LinkedHashMap<>();
        liveChannelGroupList = new ArrayList<>();
        parseBeanList = new ArrayList<>();
    }

    public static ApiConfig get() {
        if (instance == null) {
            synchronized (ApiConfig.class) {
                if (instance == null) {
                    instance = new ApiConfig();
                }
            }
        }
        return instance;
    }

    public static String FindResult(String json, String configKey) {
        String content = json;
        try {
            if (AES.isJson(content)) return content;
            Pattern pattern = getPattern("[A-Za-z0]{8}\\*\\*");
            Matcher matcher = pattern.matcher(content);
            if (matcher.find()) {
                content = content.substring(content.indexOf(matcher.group()) + 10);
                content = new String(Base64.decode(content, Base64.DEFAULT));
            }
            if (content.startsWith("2423")) {
                String data = content.substring(content.indexOf("2324") + 4, content.length() - 26);
                content = new String(AES.toBytes(content)).toLowerCase();
                String key = AES.rightPadding(content.substring(content.indexOf("$#") + 2, content.indexOf("#$")), "0", 16);
                String iv = AES.rightPadding(content.substring(content.length() - 13), "0", 16);
                json = AES.CBC(data, key, iv);
            } else if (configKey != null && !AES.isJson(content)) {
                json = AES.ECB(content, configKey);
            } else {
                json = content;
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return json;
    }

    private static byte[] getImgJar(String body) {
        Pattern pattern = getPattern("[A-Za-z0]{8}\\*\\*");
        Matcher matcher = pattern.matcher(body);
        if (matcher.find()) {
            body = body.substring(body.indexOf(matcher.group()) + 10);
            return Base64.decode(body, Base64.DEFAULT);
        }
        return "".getBytes();
    }

    public String getActiveUrl() {
        String active = Hawk.get(HawkConfig.API_ACTIVE_URL, "");
        if (active == null || active.length() == 0) {
            active = Hawk.get(HawkConfig.API_URL, "");
        }
        return active == null ? "" : active;
    }

    public void loadConfig(boolean useCache, LoadConfigCallback callback, Activity activity) {
        loadConfig(ConfigCacheManager.LoadMode.NORMAL, callback, activity);
    }

    public void loadConfig(final ConfigCacheManager.LoadMode mode, final LoadConfigCallback callback, Activity activity) {
        final String apiUrl = Hawk.get(HawkConfig.API_URL, HomeActivity.getRes().getString(R.string.app_source));
        if (apiUrl == null || apiUrl.isEmpty()) {
            if (callback != null) callback.error("源地址为空");
            return;
        }
        final ConfigCacheManager.LoadMode effectiveMode = mode != null ? mode : ConfigCacheManager.LoadMode.NORMAL;
        final String pick = ConfigStore.findPick(apiUrl);
        final String requestKey = apiUrl + "|" + pick + "|" + effectiveMode.name();
        final long requestGen;

        synchronized (loadStateLock) {
            if (requestKey.equals(inFlightKey) && inFlightGen == cacheManager.currentGeneration()) {
                if (callback != null) pendingCallbacks.add(callback);
                return;
            }
            requestGen = cacheManager.nextGeneration();
            inFlightKey = requestKey;
            inFlightGen = requestGen;
            pendingCallbacks.clear();
            if (callback != null) pendingCallbacks.add(callback);
            Call prev = activeConfigCall.getAndSet(null);
            if (prev != null) prev.cancel();
        }

        configExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final ConfigCacheManager.ResolutionResult result = cacheManager.resolve(
                        apiUrl,
                        effectiveMode,
                        requestGen,
                        new ConfigCacheManager.Fetcher() {
                            @Override
                            public String fetch(String url) throws Exception {
                                return fetchRemoteOrLocal(url);
                            }
                        },
                        new ConfigCacheManager.PickProvider() {
                            @Override
                            public String findPick(String rootUrl) {
                                return ConfigStore.findPick(rootUrl);
                            }
                        }
                );

                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        List<LoadConfigCallback> callbacks;
                        synchronized (loadStateLock) {
                            if (requestGen != inFlightGen || requestGen != cacheManager.currentGeneration()) {
                                return;
                            }
                            callbacks = new ArrayList<>(pendingCallbacks);
                            pendingCallbacks.clear();
                            inFlightKey = null;
                        }
                        publishConfigResult(result, callbacks);
                    }
                });
            }
        });
    }

    private void publishConfigResult(ConfigCacheManager.ResolutionResult result, List<LoadConfigCallback> callbacks) {
        if (result == null || result.status == ConfigCacheManager.Status.STALE) {
            return;
        }
        if (result.status == ConfigCacheManager.Status.SUCCESS || result.status == ConfigCacheManager.Status.FALLBACK_USED) {
            try {
                if (!result.rootDepots.isEmpty()) {
                    ConfigStore.saveDepot(result.rootUrl, result.rootDepots);
                } else {
                    ConfigStore.clearDepot();
                }
                Hawk.put(HawkConfig.API_ACTIVE_URL, result.activeUrl);
                parseJson(result.activeUrl, result.finalStrippedJson);
            } catch (Throwable th) {
                th.printStackTrace();
                for (LoadConfigCallback cb : callbacks) {
                    cb.error("解析配置失败");
                }
                return;
            }
            for (LoadConfigCallback cb : callbacks) {
                if (result.status == ConfigCacheManager.Status.FALLBACK_USED && cb instanceof ConfigResultCallback) {
                    ((ConfigResultCallback) cb).fallback(result.errorMessage);
                } else {
                    cb.success();
                }
            }
            return;
        }
        String err = (result.errorMessage != null && !result.errorMessage.isEmpty())
                ? "拉取配置失败\n" + result.errorMessage
                : "拉取配置失败";
        for (LoadConfigCallback cb : callbacks) {
            cb.error(err);
        }
    }

    private String fetchRemoteOrLocal(String fetchUrl) throws Exception {
        final String[] target = resolveFetch(fetchUrl);
        String requestUrl = target[0];
        String key = (target[1] == null || target[1].length() == 0) ? null : target[1];
        String rawBody;

        if (requestUrl.startsWith("file://")) {
            String path = Uri.parse(requestUrl).getPath();
            if (path == null || path.isEmpty()) {
                throw new IOException("本地路径无效");
            }
            rawBody = readLocalFileUtf8(new File(path));
        } else {
            OkHttpClient client = OkGoHelper.getDefaultClient();
            Request req = new Request.Builder()
                    .url(requestUrl)
                    .header("User-Agent", userAgent)
                    .header("Accept", requestAccept)
                    .build();
            Call call = client.newCall(req);
            activeConfigCall.set(call);
            okhttp3.Response resp = null;
            try {
                resp = call.execute();
                if (!resp.isSuccessful() || resp.body() == null) {
                    throw new IOException("HTTP " + (resp != null ? resp.code() : -1));
                }
                rawBody = resp.body().string();
            } finally {
                activeConfigCall.compareAndSet(call, null);
                if (resp != null) resp.close();
            }
        }

        String result = FindResult(rawBody, key);
        if (fetchUrl.startsWith("clan")) {
            result = clanContentFix(clanToAddress(fetchUrl), result);
        }
        return fixContentPath(fetchUrl, result);
    }

    private static String readLocalFileUtf8(File file) throws IOException {
        FileInputStream fis = new FileInputStream(file);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            fis.close();
        }
    }

    /** @return [requestUrl, decryptKey or empty] */
    private String[] resolveFetch(String apiUrl) {
        String configKey = "";
        String configUrl;
        String pk = ";pk;";
        if (apiUrl.contains(pk)) {
            String[] parts = apiUrl.split(pk);
            configKey = parts.length > 1 ? parts[1] : "";
            String address = parts[0];
            if (address.startsWith("clan")) configUrl = clanToAddress(address);
            else if (address.startsWith("http")) configUrl = address;
            else configUrl = "http://" + address;
        } else if (apiUrl.startsWith("clan")) {
            configUrl = clanToAddress(apiUrl);
        } else if (apiUrl.startsWith("file://") || apiUrl.startsWith("http")) {
            configUrl = apiUrl;
        } else {
            configUrl = "http://" + apiUrl;
        }
        return new String[]{configUrl, configKey};
    }

    static boolean shouldUseCachedJar(boolean useCache, boolean forceRefresh, boolean jarCacheEnabled,
                                      boolean cacheExists, boolean isWeekAgo,
                                      String expectedMd5, String actualMd5) {
        if (!cacheExists) {
            return false;
        }
        if (expectedMd5 != null && !expectedMd5.isEmpty()) {
            if (useCache && !forceRefresh) {
                return true;
            }
            return actualMd5 != null && actualMd5.equalsIgnoreCase(expectedMd5);
        }
        if (forceRefresh) {
            return false;
        }
        if (useCache) {
            return true;
        }
        return jarCacheEnabled && !isWeekAgo;
    }

    public void loadJar(boolean useCache, String spider, LoadConfigCallback callback) {
        loadJar(useCache, false, spider, callback);
    }

    /**
     * Disk checks and spider initialisation can take many seconds, so they never run on the caller's thread.
     * The callback is always delivered on the main thread.
     */
    public void loadJar(boolean useCache, boolean forceRefresh, String spider, LoadConfigCallback callback) {
        LoadConfigCallback mainThreadCallback = new LoadConfigCallback() {
            @Override
            public void success() {
                mainHandler.post(callback::success);
            }

            @Override
            public void retry() {
                mainHandler.post(callback::retry);
            }

            @Override
            public void error(String msg) {
                mainHandler.post(() -> callback.error(msg));
            }
        };
        jarExecutor.execute(() -> loadJarBlocking(useCache, forceRefresh, spider, mainThreadCallback));
    }

    private void loadJarBlocking(boolean useCache, boolean forceRefresh, String spider, LoadConfigCallback callback) {
        if (forceRefresh) {
            clearLoader();
            FileUtils.recursiveDelete(new File(App.getInstance().getCacheDir(), "catvod_csp"));
        }
        String[] urls = spider.split(";md5;");
        String jarUrl = urls[0];
        String md5 = urls.length > 1 ? urls[1].trim() : "";
        File cache = new File(App.getInstance().getFilesDir().getAbsolutePath() + "/csp/"+MD5.string2MD5(jarUrl)+".jar");
        boolean cacheExists = cache.exists();
        String actualMd5 = (cacheExists && !md5.isEmpty()) ? MD5.getFileMd5(cache) : "";
        boolean isWeekAgo = cacheExists && FileUtils.isWeekAgo(cache);
        if (shouldUseCachedJar(useCache, forceRefresh, Boolean.parseBoolean(jarCache), cacheExists, isWeekAgo, md5, actualMd5)) {
            if (jarLoader.load(cache.getAbsolutePath())) {
                callback.success();
                return;
            } else if (!forceRefresh && (!md5.isEmpty() || useCache)) {
                callback.error("从缓存加载jar失败");
                return;
            }
        }

        boolean isJarInImg = jarUrl.startsWith("img+");
        jarUrl = jarUrl.replace("img+", "");
        OkGo.<File>get(jarUrl)
                .headers("User-Agent", userAgent)
                .headers("Accept", requestAccept)
                .execute(new AbsCallback<File>() {

                    @Override
                    public File convertResponse(okhttp3.Response response) throws IOException {
                        // An HTTP error page must never replace a working jar.
                        if (!response.isSuccessful() || response.body() == null) {
                            throw new IOException("HTTP " + response.code());
                        }
                        File cacheDir = cache.getParentFile();
                        assert cacheDir != null;
                        if (!cacheDir.exists()) cacheDir.mkdirs();
                        File tmp = new File(cache.getAbsolutePath() + ".tmp");
                        if (tmp.exists()) tmp.delete();
                        try (FileOutputStream fos = new FileOutputStream(tmp)) {
                            if (isJarInImg) {
                                String respData = response.body().string();
                                LOG.i("echo---jar Response: " + respData);
                                byte[] imgJar = getImgJar(respData);
                                if (imgJar == null || imgJar.length == 0) {
                                    LOG.e("echo---Generated JAR data is empty");
                                    throw new IOException("JAR data is empty");
                                }
                                fos.write(imgJar);
                            } else {
                                // 使用流式传输避免内存溢出
                                InputStream inputStream = response.body().byteStream();
                                byte[] buffer = new byte[4096];
                                int bytesRead;
                                while ((bytesRead = inputStream.read(buffer)) != -1) {
                                    fos.write(buffer, 0, bytesRead);
                                }
                            }
                            fos.flush();
                        } catch (IOException e) {
                            tmp.delete();
                            throw e;
                        }
                        if (tmp.length() <= 0) {
                            tmp.delete();
                            throw new IOException("JAR data is empty");
                        }
                        if (!md5.isEmpty() && !md5.equalsIgnoreCase(MD5.getFileMd5(tmp))) {
                            // Some published configs carry a stale digest; keep the old behaviour of using the download.
                            LOG.e("echo---jar md5 differs from config: " + cache.getName());
                        }
                        // rename() replaces the target atomically, so a failure leaves the previous jar intact.
                        if (!tmp.renameTo(cache)) {
                            tmp.delete();
                            throw new IOException("Cannot replace cached jar");
                        }
                        return cache;
                    }

                    @Override
                    public void onSuccess(Response<File> response) {
                        File file = response.body();
                        jarExecutor.execute(() -> loadDownloadedJar(file, callback));
                    }

                    @Override
                    public void onError(Response<File> response) {
                        Throwable ex = response.getException();
                        if (ex != null) {
                            LOG.i("echo---jar Request failed: " + ex.getMessage());
                        }
                        String message = ex != null ? "从网络上加载jar失败：" + ex.getMessage() : "未知网络错误";
                        jarExecutor.execute(() -> loadCachedJarAfterFailure(cache, forceRefresh, message, callback));
                    }
                });
    }

    private void loadDownloadedJar(File file, LoadConfigCallback callback) {
        if (file == null || !file.exists()) {
            LOG.e("echo---jar File not found");
            callback.error("从网络上加载jar地址字节数据为空");
            return;
        }
        try {
            // A fresh jar at an unchanged path must not reuse the previous class loader or its odex output.
            clearJarLoader();
            FileUtils.recursiveDelete(new File(App.getInstance().getCacheDir(), "catvod_csp"));
            if (jarLoader.load(file.getAbsolutePath())) {
                callback.success();
            } else {
                LOG.e("echo---jar Loader returned false");
                callback.error("从网络上加载jar写入缓存后加载失败");
            }
        } catch (Exception e) {
            LOG.e("echo---jar Loader threw exception: " + e.getMessage());
            callback.error("JAR加载异常: " + e.getMessage());
        }
    }

    /**
     * Keeps the home usable on the last good jar. A manual refresh still reports the failure.
     */
    private void loadCachedJarAfterFailure(File cache, boolean forceRefresh, String message, LoadConfigCallback callback) {
        boolean loaded = cache.exists() && jarLoader.load(cache.getAbsolutePath());
        if (loaded && !forceRefresh) {
            callback.success();
        } else {
            callback.error(message);
        }
    }

    private void parseJson(String apiUrl, File f) throws Throwable {
        System.out.println("从本地缓存加载" + f.getAbsolutePath());
        BufferedReader bReader = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String s = "";
        while ((s = bReader.readLine()) != null) {
            sb.append(s + "\n");
        }
        bReader.close();
        parseJson(apiUrl, sb.toString());
    }

    private static  String jarCache ="true";
    private void parseJson(String apiUrl, String jsonStr) {
//        pyLoader.setConfig(jsonStr);
        jsonStr = JsonCommentStripper.strip(jsonStr);
        JsonObject infoJson = new Gson().fromJson(jsonStr, JsonObject.class);
        sourceBeanList.clear();
        jarCache = DefaultConfig.safeJsonString(infoJson, "jarCache", "true");
        // spider
        spider = DefaultConfig.safeJsonString(infoJson, "spider", "");
        // wallpaper
        wallpaper = DefaultConfig.safeJsonString(infoJson, "wallpaper", "");
        // 直播播放请求头
        livePlayHeaders = infoJson.has("livePlayHeaders") && infoJson.get("livePlayHeaders").isJsonArray()
                ? infoJson.getAsJsonArray("livePlayHeaders") : new JsonArray();
        // 远端站点源
        SourceBean firstSite = null;
        JsonArray sites = infoJson.has("video") ? infoJson.getAsJsonObject("video").getAsJsonArray("sites") : infoJson.get("sites").getAsJsonArray();
        for (JsonElement opt : sites) {
            JsonObject obj = (JsonObject) opt;
            SourceBean sb = new SourceBean();
            String siteKey = obj.get("key").getAsString().trim();
            sb.setKey(siteKey);
            sb.setName(obj.has("name")?obj.get("name").getAsString().trim():siteKey);
            sb.setType(obj.get("type").getAsInt());
            sb.setApi(obj.get("api").getAsString().trim());
            sb.setSearchable(DefaultConfig.safeJsonInt(obj, "searchable", 1));
            sb.setQuickSearch(DefaultConfig.safeJsonInt(obj, "quickSearch", 1));
            if(siteKey.startsWith("py_")){
                sb.setFilterable(1);
            }else {
                sb.setFilterable(DefaultConfig.safeJsonInt(obj, "filterable", 1));
            }
            sb.setHide(DefaultConfig.safeJsonInt(obj, "hide", 0));
            sb.setPlayerUrl(DefaultConfig.safeJsonString(obj, "playUrl", ""));
            sb.setExt(DefaultConfig.safeJsonString(obj, "ext", ""));
            sb.setJar(DefaultConfig.safeJsonString(obj, "jar", ""));
            sb.setPlayerType(DefaultConfig.safeJsonInt(obj, "playerType", -1));
            sb.setCategories(DefaultConfig.safeJsonStringList(obj, "categories"));
            sb.setClickSelector(DefaultConfig.safeJsonString(obj, "click", ""));
            sb.setStyle(DefaultConfig.safeJsonString(obj, "style", ""));
            if (firstSite == null && sb.getHide() == 0)
                firstSite = sb;
            sourceBeanList.put(siteKey, sb);
        }
        if (sourceBeanList != null && sourceBeanList.size() > 0) {
            String home = Hawk.get(HawkConfig.HOME_API, "");
            SourceBean sh = getSource(home);
            if (sh == null || sh.getHide() == 1)
                setSourceBean(firstSite);
            else
                setSourceBean(sh);
        }
        // 需要使用vip解析的flag
        vipParseFlags = DefaultConfig.safeJsonStringList(infoJson, "flags");
        // 解析地址
        parseBeanList.clear();
        if (infoJson.has("parses")) {
            JsonArray parses = infoJson.get("parses").getAsJsonArray();
            for (JsonElement opt : parses) {
                JsonObject obj = (JsonObject) opt;
                ParseBean pb = new ParseBean();
                pb.setName(obj.get("name").getAsString().trim());
                pb.setUrl(obj.get("url").getAsString().trim());
                String ext = obj.has("ext") ? obj.get("ext").getAsJsonObject().toString() : "";
                pb.setExt(ext);
                pb.setType(DefaultConfig.safeJsonInt(obj, "type", 0));
                parseBeanList.add(pb);
            }
            if(!parseBeanList.isEmpty()){
                addSuperParse();
            }
        }
        // 获取默认解析
        if (parseBeanList != null && parseBeanList.size() > 0) {
            String defaultParse = Hawk.get(HawkConfig.DEFAULT_PARSE, "");
            if (!TextUtils.isEmpty(defaultParse))
                for (ParseBean pb : parseBeanList) {
                    if (pb.getName().equals(defaultParse))
                        setDefaultParse(pb);
                }
            if (mDefaultParse == null)
                setDefaultParse(parseBeanList.get(0));
        }

        // Video parse rule for host
        if (infoJson.has("rules")) {
            VideoParseRuler.clearRule();
            for(JsonElement oneHostRule : infoJson.getAsJsonArray("rules")) {
                JsonObject obj = (JsonObject) oneHostRule;
                //嗅探过滤规则
                if (obj.has("host")) {
                    String host = obj.get("host").getAsString();
                    if (obj.has("rule")) {
                        JsonArray ruleJsonArr = obj.getAsJsonArray("rule");
                        ArrayList<String> rule = new ArrayList<>();
                        for (JsonElement one : ruleJsonArr) {
                            String oneRule = one.getAsString();
                            rule.add(oneRule);
                        }
                        if (rule.size() > 0) {
                            VideoParseRuler.addHostRule(host, rule);
                        }
                    }
                    if (obj.has("filter")) {
                        JsonArray filterJsonArr = obj.getAsJsonArray("filter");
                        ArrayList<String> filter = new ArrayList<>();
                        for (JsonElement one : filterJsonArr) {
                            String oneFilter = one.getAsString();
                            filter.add(oneFilter);
                        }
                        if (filter.size() > 0) {
                            VideoParseRuler.addHostFilter(host, filter);
                        }
                    }
                }
                //广告过滤规则
                if (obj.has("hosts") && obj.has("regex")) {
                    ArrayList<String> rule = new ArrayList<>();
                    ArrayList<String> ads = new ArrayList<>();
                    JsonArray regexArray = obj.getAsJsonArray("regex");
                    for (JsonElement one : regexArray) {
                        String regex = one.getAsString();
                        if (M3U8.isAd(regex)) ads.add(regex);
                        else rule.add(regex);
                    }
                    JsonArray array = obj.getAsJsonArray("hosts");
                    for (JsonElement one : array) {
                        String host = one.getAsString();
                        VideoParseRuler.addHostRule(host, rule);
                        VideoParseRuler.addHostRegex(host, ads);
                    }
                }
                //嗅探脚本规则 如 click
                if (obj.has("hosts") && obj.has("script")) {
                    ArrayList<String> scripts = new ArrayList<>();
                    JsonArray scriptArray = obj.getAsJsonArray("script");
                    for (JsonElement one : scriptArray) {
                        String script = one.getAsString();
                        scripts.add(script);
                    }
                    JsonArray array = obj.getAsJsonArray("hosts");
                    for (JsonElement one : array) {
                        String host = one.getAsString();
                        VideoParseRuler.addHostScript(host, scripts);
                    }
                }
            }
        }

        String defaultIJKADS = "{\"ijk\":[{\"options\":[{\"name\":\"opensles\",\"category\":4,\"value\":\"0\"},{\"name\":\"overlay-format\",\"category\":4,\"value\":\"842225234\"},{\"name\":\"framedrop\",\"category\":4,\"value\":\"0\"},{\"name\":\"soundtouch\",\"category\":4,\"value\":\"1\"},{\"name\":\"start-on-prepared\",\"category\":4,\"value\":\"1\"},{\"name\":\"http-detect-rangeupport\",\"category\":1,\"value\":\"0\"},{\"name\":\"fflags\",\"category\":1,\"value\":\"fastseek\"},{\"name\":\"skip_loop_filter\",\"category\":2,\"value\":\"48\"},{\"name\":\"reconnect\",\"category\":4,\"value\":\"1\"},{\"name\":\"enable-accurate-seek\",\"category\":4,\"value\":\"0\"},{\"name\":\"mediacodec\",\"category\":4,\"value\":\"0\"},{\"name\":\"mediacodec-auto-rotate\",\"category\":4,\"value\":\"0\"},{\"name\":\"mediacodec-handle-resolution-change\",\"category\":4,\"value\":\"0\"},{\"name\":\"mediacodec-hevc\",\"category\":4,\"value\":\"0\"},{\"name\":\"dns_cache_timeout\",\"category\":1,\"value\":\"600000000\"}],\"group\":\"软解码\"},{\"options\":[{\"name\":\"opensles\",\"category\":4,\"value\":\"0\"},{\"name\":\"overlay-format\",\"category\":4,\"value\":\"842225234\"},{\"name\":\"framedrop\",\"category\":4,\"value\":\"0\"},{\"name\":\"soundtouch\",\"category\":4,\"value\":\"1\"},{\"name\":\"start-on-prepared\",\"category\":4,\"value\":\"1\"},{\"name\":\"http-detect-rangeupport\",\"category\":1,\"value\":\"0\"},{\"name\":\"fflags\",\"category\":1,\"value\":\"fastseek\"},{\"name\":\"skip_loop_filter\",\"category\":2,\"value\":\"48\"},{\"name\":\"reconnect\",\"category\":4,\"value\":\"1\"},{\"name\":\"enable-accurate-seek\",\"category\":4,\"value\":\"0\"},{\"name\":\"mediacodec\",\"category\":4,\"value\":\"1\"},{\"name\":\"mediacodec-auto-rotate\",\"category\":4,\"value\":\"1\"},{\"name\":\"mediacodec-handle-resolution-change\",\"category\":4,\"value\":\"1\"},{\"name\":\"mediacodec-hevc\",\"category\":4,\"value\":\"1\"},{\"name\":\"dns_cache_timeout\",\"category\":1,\"value\":\"600000000\"}],\"group\":\"硬解码\"}],\"ads\":[\"mimg.0c1q0l.cn\",\"www.googletagmanager.com\",\"www.google-analytics.com\",\"mc.usihnbcq.cn\",\"mg.g1mm3d.cn\",\"mscs.svaeuzh.cn\",\"cnzz.hhttm.top\",\"tp.vinuxhome.com\",\"cnzz.mmstat.com\",\"www.baihuillq.com\",\"s23.cnzz.com\",\"z3.cnzz.com\",\"c.cnzz.com\",\"stj.v1vo.top\",\"z12.cnzz.com\",\"img.mosflower.cn\",\"tips.gamevvip.com\",\"ehwe.yhdtns.com\",\"xdn.cqqc3.com\",\"www.jixunkyy.cn\",\"sp.chemacid.cn\",\"hm.baidu.com\",\"s9.cnzz.com\",\"z6.cnzz.com\",\"um.cavuc.com\",\"mav.mavuz.com\",\"wofwk.aoidf3.com\",\"z5.cnzz.com\",\"xc.hubeijieshikj.cn\",\"tj.tianwenhu.com\",\"xg.gars57.cn\",\"k.jinxiuzhilv.com\",\"cdn.bootcss.com\",\"ppl.xunzhuo123.com\",\"xomk.jiangjunmh.top\",\"img.xunzhuo123.com\",\"z1.cnzz.com\",\"s13.cnzz.com\",\"xg.huataisangao.cn\",\"z7.cnzz.com\",\"xg.huataisangao.cn\",\"z2.cnzz.com\",\"s96.cnzz.com\",\"q11.cnzz.com\",\"thy.dacedsfa.cn\",\"xg.whsbpw.cn\",\"s19.cnzz.com\",\"z8.cnzz.com\",\"s4.cnzz.com\",\"f5w.as12df.top\",\"ae01.alicdn.com\",\"www.92424.cn\",\"k.wudejia.com\",\"vivovip.mmszxc.top\",\"qiu.xixiqiu.com\",\"cdnjs.hnfenxun.com\",\"cms.qdwght.com\"]}";
        JsonObject defaultJson = new Gson().fromJson(defaultIJKADS, JsonObject.class);
        ArrayList<String> adSnapshot = new ArrayList<>();
        for (JsonElement host : defaultJson.getAsJsonArray("ads")) {
            adSnapshot.add(host.getAsString());
        }
        if (infoJson.has("ads")) {
            for (JsonElement host : infoJson.getAsJsonArray("ads")) {
                adSnapshot.add(host.getAsString());
            }
        }
        AdBlocker.replaceHosts(adSnapshot);
        // IJK解码配置
        if (ijkCodes == null) {
            ijkCodes = new ArrayList<>();
            boolean foundOldSelect = false;
            String ijkCodec = Hawk.get(HawkConfig.IJK_CODEC, "");
            JsonArray ijkJsonArray = infoJson.has("ijk") ? infoJson.get("ijk").getAsJsonArray() : defaultJson.get("ijk").getAsJsonArray();
            for (JsonElement opt : ijkJsonArray) {
                JsonObject obj = (JsonObject) opt;
                String name = obj.get("group").getAsString();
                LinkedHashMap<String, String> baseOpt = new LinkedHashMap<>();
                for (JsonElement cfg : obj.get("options").getAsJsonArray()) {
                    JsonObject cObj = (JsonObject) cfg;
                    String key = cObj.get("category").getAsString() + "|" + cObj.get("name").getAsString();
                    String val = cObj.get("value").getAsString();
                    baseOpt.put(key, val);
                }
                IJKCode codec = new IJKCode();
                codec.setName(name);
                codec.setOption(baseOpt);
                if (name.equals(ijkCodec) || TextUtils.isEmpty(ijkCodec)) {
                    codec.selected(true);
                    ijkCodec = name;
                    foundOldSelect = true;
                } else {
                    codec.selected(false);
                }
                ijkCodes.add(codec);
            }
            if (!foundOldSelect && ijkCodes.size() > 0) {
                ijkCodes.get(0).selected(true);
            }
        }
        configureLives(apiUrl, infoJson);
    }

    private void configureLives(String apiUrl, JsonObject config) {
        liveChannelGroupList.clear();
        LiveSubscriptions lives = new LiveSubscriptions(resolveFetch(apiUrl)[0], config);
        inlineLiveGroups = lives.groups;
        String current = Hawk.get(HawkConfig.LIVE_URL, "").trim();
        Map<String, JsonObject> sources = new LinkedHashMap<>();
        for (Map.Entry<String, JsonObject> entry : lives.sources.entrySet()) {
            String url = entry.getKey();
            if (url.startsWith("file://")) url = "clan://localhost/" + url.substring(7);
            if (url.startsWith("clan://")) {
                if (url.indexOf('/', 7) <= 7) continue;
                url = clanToAddress(url);
            }
            sources.put(url, entry.getValue());
        }
        if (!sources.isEmpty()) {
            if (current.isEmpty()) {
                current = sources.keySet().iterator().next();
                Hawk.put(HawkConfig.LIVE_URL, current);
            }
            mergeLiveHistory(HawkConfig.LIVE_HISTORY, sources.keySet(), current);
            applyLiveOptions(sources, current);
        }
        if (current.isEmpty()) {
            loadLives(new JsonArray());
            return;
        }
        String ext = Base64.encodeToString(current.getBytes(StandardCharsets.UTF_8), Base64.URL_SAFE | Base64.NO_WRAP);
        LiveChannelGroup group = new LiveChannelGroup();
        group.setGroupName("http://127.0.0.1:9978/proxy?do=live&type=txt&ext=" + ext);
        liveChannelGroupList.add(group);
    }

    private void applyLiveOptions(Map<String, JsonObject> sources, String current) {
        JsonObject selected = sources.get(current);
        String epg = Hawk.get(HawkConfig.EPG_URL, "").trim();
        if (selected != null) {
            int player = DefaultConfig.safeJsonInt(selected, "playerType", -1);
            Hawk.put(HawkConfig.LIVE_PLAYER_TYPE, player >= 0 && player <= 3 ? player : -1);
            if (epg.isEmpty()) {
                epg = Depot.string(selected, "epg");
                if (!epg.isEmpty()) Hawk.put(HawkConfig.EPG_URL, epg);
            }
        }
        List<String> guides = new ArrayList<>();
        for (JsonObject source : sources.values()) {
            String guide = Depot.string(source, "epg");
            if (!guide.isEmpty()) guides.add(guide);
        }
        if (!guides.isEmpty()) mergeLiveHistory(HawkConfig.EPG_HISTORY, guides, epg);
    }

    private void mergeLiveHistory(String key, Iterable<String> urls, String current) {
        ArrayList<String> history = Hawk.get(key, new ArrayList<String>());
        ArrayList<String> merged = LiveSubscriptions.mergeHistory(history, urls, current);
        if (!merged.equals(history)) Hawk.put(key, merged);
    }

    public void loadLives(JsonArray livesArray) {
        liveChannelGroupList.clear();
        JsonArray groups = new JsonArray();
        groups.addAll(livesArray);
        groups.addAll(inlineLiveGroups);
        int groupIndex = 0;
        int channelIndex = 0;
        int channelNum = 0;
        for (JsonElement groupElement : groups) {
            LiveChannelGroup liveChannelGroup = new LiveChannelGroup();
            liveChannelGroup.setLiveChannels(new ArrayList<LiveChannelItem>());
            liveChannelGroup.setGroupIndex(groupIndex++);
            String groupName = ((JsonObject) groupElement).get("group").getAsString().trim();
            String[] splitGroupName = groupName.split("_", 2);
            liveChannelGroup.setGroupName(splitGroupName[0]);
            if (splitGroupName.length > 1)
                liveChannelGroup.setGroupPassword(splitGroupName[1]);
            else
                liveChannelGroup.setGroupPassword("");
            channelIndex = 0;
            for (JsonElement channelElement : ((JsonObject) groupElement).get("channels").getAsJsonArray()) {
                JsonObject obj = (JsonObject) channelElement;
                LiveChannelItem liveChannelItem = new LiveChannelItem();
                liveChannelItem.setChannelName(obj.get("name").getAsString().trim());
                liveChannelItem.setChannelIndex(channelIndex++);
                liveChannelItem.setChannelNum(++channelNum);
                ArrayList<String> urls = DefaultConfig.safeJsonStringList(obj, "urls");
                ArrayList<String> sourceNames = new ArrayList<>();
                ArrayList<String> sourceUrls = new ArrayList<>();
                int sourceIndex = 1;
                for (String url : urls) {
                    String[] splitText = url.split("\\$", 2);
                    sourceUrls.add(splitText[0]);
                    if (splitText.length > 1)
                        sourceNames.add(splitText[1]);
                    else
                        sourceNames.add("源" + sourceIndex);
                    sourceIndex++;
                }
                liveChannelItem.setChannelSourceNames(sourceNames);
                liveChannelItem.setChannelUrls(sourceUrls);
                liveChannelGroup.getLiveChannels().add(liveChannelItem);
            }
            liveChannelGroupList.add(liveChannelGroup);
        }
    }

    public String getSpider() {
        return spider;
    }

    public Spider getCSP(SourceBean sourceBean) {
        if (sourceBean.getApi().endsWith(".js") || sourceBean.getApi().contains(".js?")){
            return jsLoader.getSpider(sourceBean.getKey(), sourceBean.getApi(), sourceBean.getExt(), sourceBean.getJar());
        }else if (sourceBean.getApi().contains(".py")) {
            return pyLoader.getSpider(sourceBean.getKey(), sourceBean.getApi(), sourceBean.getExt());
        } else {
            return jarLoader.getSpider(sourceBean.getKey(), sourceBean.getApi(), sourceBean.getExt(), sourceBean.getJar());
        }
    }

    public Spider getPyCSP(String url) {
        return pyLoader.getSpider(MD5.string2MD5(url), url, "");
    }
	
    public Object[] proxyLocal(Map<String,String> param) {
        if ("js".equals(param.get("do"))) {
            return jsLoader.proxyInvoke(param);
        }
        SourceBean sourceBean = ApiConfig.get().getHomeSourceBean(); 
        String apiString = sourceBean.getApi();
        return apiString.contains(".py") ? pyLoader.proxyInvoke(param) : jarLoader.proxyInvoke(param);
    }

    public JSONObject jsonExt(String key, LinkedHashMap<String, String> jxs, String url) {
        return jarLoader.jsonExt(key, jxs, url);
    }

    public JSONObject jsonExtMix(String flag, String key, String name, LinkedHashMap<String, HashMap<String, String>> jxs, String url) {
        return jarLoader.jsonExtMix(flag, key, name, jxs, url);
    }

    public interface LoadConfigCallback {
        void success();

        void retry();

        void error(String msg);
    }

    public interface ConfigResultCallback extends LoadConfigCallback {
        void fallback(String msg);
    }

    public interface FastParseCallback {
        void success(boolean parse, String url, Map<String, String> header);

        void fail(int code, String msg);
    }

    public SourceBean getSource(String key) {
        if (!sourceBeanList.containsKey(key))
            return null;
        return sourceBeanList.get(key);
    }

    public void setSourceBean(SourceBean sourceBean) {
        this.mHomeSource = sourceBean;
        Hawk.put(HawkConfig.HOME_API, sourceBean.getKey());
    }

    public void setDefaultParse(ParseBean parseBean) {
        if (this.mDefaultParse != null)
            this.mDefaultParse.setDefault(false);
        this.mDefaultParse = parseBean;
        Hawk.put(HawkConfig.DEFAULT_PARSE, parseBean.getName());
        parseBean.setDefault(true);
    }

    public ParseBean getDefaultParse() {
        return mDefaultParse;
    }

    public List<SourceBean> getSourceBeanList() {
        return new ArrayList<>(sourceBeanList.values());
    }

    public List<ParseBean> getParseBeanList() {
        return parseBeanList;
    }

    public List<String> getVipParseFlags() {
        return vipParseFlags;
    }

    public SourceBean getHomeSourceBean() {
        return mHomeSource == null ? emptyHome : mHomeSource;
    }

    public List<LiveChannelGroup> getChannelGroupList() {
        return liveChannelGroupList;
    }

    public List<IJKCode> getIjkCodes() {
        return ijkCodes;
    }

    public IJKCode getCurrentIJKCode() {
        String codeName = Hawk.get(HawkConfig.IJK_CODEC, "");
        return getIJKCodec(codeName);
    }

    public IJKCode getIJKCodec(String name) {
        for (IJKCode code : ijkCodes) {
            if (code.getName().equals(name))
                return code;
        }
        return ijkCodes.get(0);
    }

    public JsonArray getLivePlayHeaders() {
        return livePlayHeaders;
    }

    String clanToAddress(String lanLink) {
        if (lanLink.startsWith("clan://localhost/")) {
            return lanLink.replace("clan://localhost/", ControlManager.get().getAddress(true) + "file/");
        } else {
            String link = lanLink.substring(7);
            int end = link.indexOf('/');
            return "http://" + link.substring(0, end) + "/file/" + link.substring(end + 1);
        }
    }

    String clanContentFix(String lanLink, String content) {
        String fix = lanLink.substring(0, lanLink.indexOf("/file/") + 6);
        return content.replace("clan://", fix);
    }

    String fixContentPath(String url, String content) {
        if (content.contains("\"./")) {
            url=url.replace("file://","clan://localhost/");
            if (!url.startsWith("http") && !url.startsWith("clan://")) {
                url = "http://" + url;
            }
            if (url.startsWith("clan://")) url = clanToAddress(url);
            content = content.replace("./", url.substring(0, url.lastIndexOf("/") + 1));
        }
        return content;
    }

    public void clearJarLoader()
    {
        jarLoader.clear();
    }
    private void addSuperParse(){
        ParseBean superPb = new ParseBean();
        superPb.setName("超级解析");
        superPb.setUrl("SuperParse");
        superPb.setExt("");
        superPb.setType(4);
        parseBeanList.add(0, superPb);
    }
    public void clearLoader(){
        jarLoader.clear();
        pyLoader.clear();
        jsLoader.clear();
    }
    String miTV(String url) {
        if (url.startsWith("p") || url.startsWith("mitv")) {

        }
        return url;
    }

}
