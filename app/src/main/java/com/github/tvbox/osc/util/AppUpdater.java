package com.github.tvbox.osc.util;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import com.github.tvbox.osc.BuildConfig;
import com.github.tvbox.osc.R;
import com.orhanobut.hawk.Hawk;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.dnsoverhttps.DnsOverHttps;

public final class AppUpdater {
    private static final long CHECK_TIMEOUT_MS = 5000;
    private static final HttpUrl RELEASES = HttpUrl.get("https://api.github.com/repos/caonimagfw/Box/releases");
    private static final String DOWNLOAD_PATH = "/caonimagfw/Box/releases/download/";
    private static final Pattern VERSION_CODE = Pattern.compile("(?m)^- \\*\\*Version Code\\*\\*:\\s*`([0-9]+)`\\s*$");
    private static final int PAGE_SIZE = 30;

    private final Activity activity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile Call checkCall;
    private volatile Call downloadCall;
    private volatile Call verificationCall;
    private volatile boolean closed;
    private boolean foreground;
    private Runnable checkTimeout;
    private File pendingInstall;
    private boolean awaitingInstallPermission;
    private ProgressDialog progress;
    private AlertDialog offer;

    public AppUpdater(Activity activity) {
        this.activity = activity;
    }

    public void resumeInstallIfNeeded() {
        foreground = true;
        if (pendingInstall != null) resumeInstall();
    }

    public void onResume() {
        resumeInstallIfNeeded();
        if (checkTimeout != null || !Hawk.get(HawkConfig.UPDATE_CHECK_ENABLED, false)) return;
        String name = updateAssetName();
        if (name == null) return;
        SharedPreferences state = activity.getSharedPreferences("release_check", Activity.MODE_PRIVATE);
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
        if (today.equals(state.getString("attempt_day", ""))) return;
        state.edit().putString("attempt_day", today).apply();
        startCheck(name, false);
    }

    public void checkNow() {
        if (!isForeground() || checkTimeout != null) return;
        String name = updateAssetName();
        if (name == null) {
            Toast.makeText(activity, R.string.update_unsupported, Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(activity, R.string.update_checking, Toast.LENGTH_SHORT).show();
        startCheck(name, true);
    }

    private void startCheck(String name, boolean manual) {
        String proxy = Hawk.get(HawkConfig.GITHUB_PROXY_ENABLED, false) ? GitHubProxy.selectedAddress() : null;
        OkHttpClient client = newClient();
        long deadline = SystemClock.elapsedRealtime() + CHECK_TIMEOUT_MS;
        Runnable timeout = () -> {
            checkTimeout = null;
            Call call = checkCall;
            if (call != null) call.cancel();
            if (manual && isForeground()) Toast.makeText(activity, R.string.update_timeout, Toast.LENGTH_SHORT).show();
        };
        checkTimeout = timeout;
        main.postDelayed(timeout, CHECK_TIMEOUT_MS);
        worker.execute(() -> {
            Release result = null;
            int message = R.string.update_latest;
            try {
                result = findRelease(client, name, proxy, deadline);
            } catch (java.io.InterruptedIOException e) {
                message = R.string.update_timeout;
            } catch (Exception e) {
                message = R.string.update_check_failed;
            }
            Release release = result;
            int status = message;
            main.post(() -> {
                if (checkTimeout != timeout) return;
                main.removeCallbacks(timeout);
                checkTimeout = null;
                if (!isForeground() || (!manual && !Hawk.get(HawkConfig.UPDATE_CHECK_ENABLED, false))) return;
                if (SystemClock.elapsedRealtime() >= deadline) {
                    timeout.run();
                } else if (release != null) {
                    showOffer(client, release, proxy);
                } else if (manual) {
                    Toast.makeText(activity, status, Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private static OkHttpClient newClient() {
        boolean allowIpv6 = !Hawk.get(HawkConfig.IPV4_ONLY, true);
        return new OkHttpClient.Builder()
                .dns(host -> DnsOverHttps.orderAddresses(host, okhttp3.Dns.SYSTEM.lookup(host), allowIpv6))
                .followSslRedirects(false)
                .build();
    }

    private Release findRelease(OkHttpClient client, String apkName, String proxy, long deadline) throws Exception {
        Release best = null;
        for (int page = 1; !closed && SystemClock.elapsedRealtime() < deadline; page++) {
            HttpUrl url = RELEASES.newBuilder().addQueryParameter("per_page", String.valueOf(PAGE_SIZE))
                    .addQueryParameter("page", String.valueOf(page)).build();
            Call call = client.newCall(request(url, proxy).header("Accept", "application/vnd.github+json").build());
            checkCall = call;
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (closed || remaining <= 0) {
                call.cancel();
                checkCall = null;
                break;
            }
            call.timeout().timeout(remaining, TimeUnit.MILLISECONDS);
            try (Response response = call.execute()) {
                ResponseBody body = response.body();
                if (!response.isSuccessful() || body == null
                        || (proxy == null && !url.equals(response.request().url()))) {
                    throw new IOException("Invalid release response: HTTP " + response.code());
                }
                JSONArray releases = new JSONArray(body.string());
                for (int i = 0; i < releases.length(); i++) {
                    Release candidate = parseRelease(releases.optJSONObject(i), apkName,
                            best == null ? BuildConfig.VERSION_CODE : best.code);
                    if (candidate != null) best = candidate;
                }
                if (releases.length() < PAGE_SIZE) return best;
            } finally {
                checkCall = null;
            }
        }
        return null;
    }

    private static Release parseRelease(JSONObject release, String apkName, long minimumCode) throws Exception {
        if (release == null || release.optBoolean("draft") || release.optBoolean("prerelease")) return null;
        Matcher matcher = VERSION_CODE.matcher(release.optString("body"));
        if (!matcher.find()) return null;
        long code;
        try {
            code = Long.parseLong(matcher.group(1));
        } catch (NumberFormatException ignored) {
            return null;
        }
        if (code <= minimumCode) return null;
        JSONArray assets = release.optJSONArray("assets");
        if (assets == null) return null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset == null || !apkName.equals(asset.optString("name"))) continue;
            HttpUrl url = HttpUrl.parse(asset.optString("browser_download_url"));
            if (url == null || !url.isHttps() || url.port() != 443 || !"github.com".equals(url.host())
                    || !url.username().isEmpty() || !url.password().isEmpty() || url.query() != null
                    || !url.encodedPath().startsWith(DOWNLOAD_PATH)
                    || !apkName.equals(url.pathSegments().get(url.pathSize() - 1))) continue;
            String digest = asset.optString("digest", "");
            if (!digest.matches("sha256:[a-fA-F0-9]{64}")) continue;
            return new Release(code, url, asset.optLong("size", -1), digest);
        }
        return null;
    }

    private static Request.Builder request(HttpUrl url, String proxy) {
        return new Request.Builder().url(proxy == null ? url.toString() : proxy + "/" + url);
    }

    private static String updateAssetName() {
        if (!"release".equals(BuildConfig.BUILD_TYPE)) return null;
        return BuildConfig.RELEASE_APK_NAME;
    }

    private void showOffer(OkHttpClient client, Release release, String proxy) {
        offer = new AlertDialog.Builder(activity).setTitle(R.string.update_offer_title)
                .setMessage(activity.getString(R.string.update_offer_message, BuildConfig.VERSION_CODE, release.code))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.update_download, (dialog, which) -> startDownload(client, release, proxy))
                .create();
        offer.show();
    }

    private void startDownload(OkHttpClient client, Release release, String proxy) {
        if (!isForeground() || downloadCall != null) return;
        Call call = client.newCall(request(release.url, proxy).build());
        downloadCall = call;
        progress = new ProgressDialog(activity);
        progress.setTitle(R.string.update_download);
        progress.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        progress.setIndeterminate(release.size <= 0);
        progress.setMax(100);
        progress.setCancelable(true);
        progress.setOnCancelListener(dialog -> cancelDownload(call));
        progress.setButton(ProgressDialog.BUTTON_NEGATIVE, activity.getText(android.R.string.cancel),
                (dialog, which) -> cancelDownload(call));
        progress.show();
        worker.execute(() -> download(call, release, client, proxy != null));
    }

    private void cancelDownload(Call call) {
        call.cancel();
        Call verification = verificationCall;
        if (verification != null) verification.cancel();
    }

    private void download(Call call, Release release, OkHttpClient client, boolean mirrored) {
        File file = null;
        try {
            Release trusted = mirrored ? verifyMirroredRelease(client, release) : release;
            if (call.isCanceled()) throw new IOException("Download canceled");
            file = downloadVerifiedApk(call, trusted);
            File apk = file;
            main.post(() -> finishDownload(call, apk));
            file = null;
        } catch (Exception ignored) {
            main.post(() -> finishDownload(call, null));
        } finally {
            if (file != null) file.delete();
        }
    }

    private Release verifyMirroredRelease(OkHttpClient client, Release candidate) throws Exception {
        // The repository publishes its signing key, so certificate equality cannot authenticate mirror metadata.
        String tag = candidate.url.pathSegments().get(candidate.url.pathSize() - 2);
        HttpUrl url = RELEASES.newBuilder().addPathSegment("tags").addPathSegment(tag).build();
        Call call = client.newCall(request(url, null).header("Accept", "application/vnd.github+json").build());
        verificationCall = call;
        try {
            Call download = downloadCall;
            if (closed || download == null || download.isCanceled()) throw new IOException("Download canceled");
            call.timeout().timeout(CHECK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            try (Response response = call.execute()) {
                ResponseBody body = response.body();
                if (!response.isSuccessful() || body == null || !url.equals(response.request().url())) {
                    throw new IOException("Could not verify release provenance");
                }
                Release trusted = parseRelease(new JSONObject(body.string()), updateAssetName(), candidate.code - 1);
                if (trusted == null || trusted.code != candidate.code || !trusted.url.equals(candidate.url)
                        || !trusted.digest.matches("sha256:[a-fA-F0-9]{64}")) {
                    throw new IOException("GitHub did not confirm the mirrored asset");
                }
                return trusted;
            }
        } finally {
            verificationCall = null;
        }
    }

    private File downloadVerifiedApk(Call call, Release release) throws Exception {
        File file = null;
        try (Response response = call.execute()) {
            ResponseBody body = response.body();
            if (!response.isSuccessful() || body == null) throw new IOException("Invalid APK response");
            file = File.createTempFile("box-update-", ".apk", activity.getCacheDir());
            long expected = release.size > 0 ? release.size : body.contentLength();
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            long bytes = 0;
            long lastUpdate = 0;
            try (InputStream input = body.byteStream(); FileOutputStream output = new FileOutputStream(file)) {
                byte[] buffer = new byte[32768];
                for (int count; (count = input.read(buffer)) != -1; ) {
                    if (call.isCanceled()) throw new IOException("Download canceled");
                    bytes += count;
                    if (expected > 0 && bytes > expected) throw new IOException("APK exceeds asset size");
                    output.write(buffer, 0, count);
                    sha256.update(buffer, 0, count);
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastUpdate >= 200) {
                        long downloaded = bytes;
                        main.post(() -> showProgress(call, expected, downloaded));
                        lastUpdate = now;
                    }
                }
            }
            if ((expected > 0 && bytes != expected) || !matchesDigest(release.digest, sha256.digest())
                    || !verifyApk(file, release.code) || call.isCanceled()) throw new IOException("APK verification failed");
            File apk = file;
            file = null;
            return apk;
        } finally {
            if (file != null) file.delete();
        }
    }

    private void showProgress(Call call, long expected, long downloaded) {
        if (downloadCall != call || progress == null || call.isCanceled()) return;
        progress.setIndeterminate(expected <= 0);
        if (expected > 0) progress.setProgress((int) (100d * downloaded / expected));
        else progress.setMessage(activity.getString(R.string.update_downloaded_bytes, downloaded));
    }

    private static boolean matchesDigest(String expected, byte[] digest) {
        StringBuilder hex = new StringBuilder("sha256:");
        for (byte value : digest) hex.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        return expected.equalsIgnoreCase(hex.toString());
    }

    @SuppressWarnings("deprecation")
    private boolean verifyApk(File apk, long expectedCode) throws PackageManager.NameNotFoundException {
        PackageManager manager = activity.getPackageManager();
        PackageInfo installed = manager.getPackageInfo(activity.getPackageName(), PackageManager.GET_SIGNATURES);
        PackageInfo archive = manager.getPackageArchiveInfo(apk.getPath(), PackageManager.GET_SIGNATURES);
        return archive != null && activity.getPackageName().equals(archive.packageName)
                && archive.versionCode == expectedCode && archive.versionCode > installed.versionCode
                && installed.signatures != null && installed.signatures.length > 0
                && Arrays.equals(installed.signatures, archive.signatures);
    }

    private void finishDownload(Call call, File apk) {
        if (downloadCall != call || closed || call.isCanceled()) {
            if (apk != null) apk.delete();
        } else if (apk == null) {
            notifyFailure();
        }
        if (downloadCall != call) return;
        downloadCall = null;
        if (progress != null) progress.dismiss();
        progress = null;
        if (apk == null || closed || call.isCanceled()) return;
        pendingInstall = apk;
        if (foreground) resumeInstall();
    }

    private void resumeInstall() {
        File apk = pendingInstall;
        if (canInstall()) {
            pendingInstall = null;
            awaitingInstallPermission = false;
            openInstaller(apk);
            return;
        }
        if (!awaitingInstallPermission) {
            try {
                awaitingInstallPermission = true;
                activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.getPackageName())));
                return;
            } catch (RuntimeException ignored) {
                notifyFailure();
            }
        }
        pendingInstall = null;
        awaitingInstallPermission = false;
        apk.delete();
    }

    private boolean canInstall() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O || activity.getPackageManager().canRequestPackageInstalls();
    }

    private void openInstaller(File apk) {
        try {
            Uri uri = FileProvider.getUriForFile(activity, activity.getPackageName() + ".fileprovider", apk);
            activity.startActivity(new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (RuntimeException e) {
            apk.delete();
            notifyFailure();
        }
    }

    private boolean isForeground() {
        return foreground && !closed && !activity.isFinishing();
    }

    private void notifyFailure() {
        if (isForeground()) Toast.makeText(activity, R.string.update_failed, Toast.LENGTH_SHORT).show();
    }

    public void onPause() {
        foreground = false;
        if (offer != null) offer.dismiss();
        offer = null;
    }

    public void close() {
        closed = true;
        if (checkTimeout != null) main.removeCallbacks(checkTimeout);
        checkTimeout = null;
        Call call = checkCall;
        if (call != null) call.cancel();
        if (downloadCall != null) cancelDownload(downloadCall);
        if (progress != null) progress.dismiss();
        if (pendingInstall != null) pendingInstall.delete();
        worker.shutdownNow();
    }

    private static final class Release {
        final long code;
        final HttpUrl url;
        final long size;
        final String digest;

        Release(long code, HttpUrl url, long size, String digest) {
            this.code = code;
            this.url = url;
            this.size = size;
            this.digest = digest;
        }
    }
}
