package com.github.tvbox.osc.util;

import com.orhanobut.hawk.Hawk;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.Request;
import okhttp3.Response;

public final class GitHubProxy implements Interceptor {
    public static final List<String> ADDRESSES = Collections.unmodifiableList(Arrays.asList(
            "https://gh-proxy.com", "https://ghproxy.net"));

    public static String selectedAddress() {
        String address = Hawk.get(HawkConfig.GITHUB_PROXY_URL, ADDRESSES.get(0));
        return ADDRESSES.contains(address) ? address : ADDRESSES.get(0);
    }

    @Override
    public Response intercept(Chain chain) throws IOException {
        Request request = chain.request();
        if (isPublicDownload(request) && Hawk.get(HawkConfig.GITHUB_PROXY_ENABLED, false)) {
            request = forward(request, selectedAddress());
        }
        return chain.proceed(request);
    }

    static boolean isPublicDownload(Request request) {
        HttpUrl url = request.url();
        if (!"raw.githubusercontent.com".equals(url.host()) && !"github.com".equals(url.host())) return false;
        if (!url.isHttps() || url.port() != 443 || !url.username().isEmpty() || !url.password().isEmpty()) return false;
        if (!"GET".equals(request.method()) && !"HEAD".equals(request.method())) return false;
        // Third-party mirrors must not receive authenticated downloads or signed links.
        if (request.header("Authorization") != null || request.header("Cookie") != null
                || request.header("Proxy-Authorization") != null || request.header("X-Api-Key") != null
                || request.header("Private-Token") != null || request.header("X-GitHub-Token") != null) return false;
        for (String name : url.queryParameterNames()) {
            String key = name.toLowerCase(Locale.ROOT);
            if (key.contains("token") || key.contains("signature") || key.contains("credential")
                    || key.equals("auth") || key.equals("key") || key.equals("api_key")
                    || key.equals("sig") || key.equals("sign")) return false;
        }
        return true;
    }

    static Request forward(Request request, String address) {
        // Glide may supply an explicit Host; let OkHttp derive it from the mirror URL.
        return request.newBuilder().url(address + "/" + request.url()).removeHeader("Host").build();
    }
}
