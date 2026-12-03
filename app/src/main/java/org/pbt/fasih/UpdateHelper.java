package org.pbt.fasih;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.preference.PreferenceManager;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * App updates: update.json on the Fasih repository says which version is current. The app checks
 * it on start (at most once per interval, unless switched off) or when asked, downloads the APK
 * into its own files, checks its size and SHA-256, and hands it to the package installer.
 */
public final class UpdateHelper {
    public static final long AUTO_CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L;
    public static final String PREF_AUTO_CHECK_UPDATES = "auto_check_updates";
    public static final String PREF_IGNORED_VERSION_CODE = "ignored_update_version_code";
    public static final String PREF_LAST_AUTO_CHECK_MS = "last_auto_update_check_ms";
    public static final String PREF_SNOOZED_VERSION_CODE = "snoozed_update_version_code";
    public static final String PREF_SNOOZE_UNTIL_MS = "snooze_update_until_ms";
    public static final String UPDATE_JSON_URL = "https://raw.githubusercontent.com/PlanetBlindTech/Fasih-Android/main/update.json";

    private static final String FILE_PROVIDER_AUTHORITY = "org.pbt.fasih.fileprovider";
    private static final int CONNECT_TIMEOUT_MS = 10000;
    private static final int READ_TIMEOUT_MS = 15000;
    private static final int DOWNLOAD_READ_TIMEOUT_MS = 30000;
    private static final int MAX_REDIRECTS = 5;
    private static final int MAX_UPDATE_JSON_BYTES = 256 * 1024;

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean AUTO_CHECK_RUNNING = new AtomicBoolean(false);

    // Main-thread state of the update flow.
    private static AlertDialog sActiveDialog;
    private static WeakReference<Activity> sActivityRef = new WeakReference<>(null);
    private static boolean sIsResumed;
    /** A downloaded APK waiting for the activity to come back (it finished while in the background). */
    private static File sPendingApkFile;
    private static boolean sLaunchInstallerOnResume;
    /** The installer was opened to ask for the "install unknown apps" permission. */
    private static boolean sAwaitingPermissionReturn;

    /** The contents of update.json. */
    public static final class UpdateInfo {
        public final long versionCode;
        public final String versionName;
        public final String apkUrl;
        public final String sha256;
        public final long sizeBytes;
        public final String changelogAr;
        public final String changelogEn;

        public UpdateInfo(long versionCode, String versionName, String apkUrl, String sha256, long sizeBytes,
                          String changelogAr, String changelogEn) {
            this.versionCode = versionCode;
            this.versionName = versionName;
            this.apkUrl = apkUrl;
            this.sha256 = sha256;
            this.sizeBytes = sizeBytes;
            this.changelogAr = changelogAr;
            this.changelogEn = changelogEn;
        }
    }

    private interface DownloadProgress {
        void onProgress(int percent);
    }

    private UpdateHelper() {
    }

    // ---------------------------------------------------------------------------------------------
    // Main activity life cycle
    // ---------------------------------------------------------------------------------------------

    /** Removes old downloads and, when automatic checks are on and online, checks for an update. */
    public static void onMainActivityCreate(Activity activity) {
        if (activity == null) {
            return;
        }
        sActivityRef = new WeakReference<>(activity);
        final Context appContext = activity.getApplicationContext();
        new Thread(() -> cleanupOldApks(appContext), "Fasih-UpdateCleanup").start();
        if (!PreferenceManager.getDefaultSharedPreferences(appContext).getBoolean(PREF_AUTO_CHECK_UPDATES, true)
                || !FasihCompat.isNetworkAvailable(appContext)
                || !AUTO_CHECK_RUNNING.compareAndSet(false, true)) {
            return;
        }
        new Thread(() -> {
            try {
                final UpdateInfo info = fetchUpdateInfo(null);
                if (info != null && info.versionCode > 0 && shouldOfferAutomatically(appContext, info)) {
                    MAIN_HANDLER.post(() -> {
                        Activity current = sActivityRef.get();
                        if (isActivityUsable(current)) {
                            showUpdateAvailableDialog(current, info, false);
                        }
                    });
                }
            } catch (Throwable ignored) {
                // Offline or the server is unreachable: try again next time.
            } finally {
                AUTO_CHECK_RUNNING.set(false);
            }
        }, "Fasih-AutoUpdateCheck").start();
    }

    /** Newer than installed, not ignored, not snoozed, and served over HTTPS. Records the check time. */
    private static boolean shouldOfferAutomatically(Context context, UpdateInfo info) {
        long now = System.currentTimeMillis();
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        prefs.edit().putLong(PREF_LAST_AUTO_CHECK_MS, now).apply();
        if (info.versionCode <= getInstalledVersionCode(context)) {
            return false;
        }
        if (info.versionCode == prefs.getLong(PREF_IGNORED_VERSION_CODE, -1L)) {
            return false;
        }
        boolean snoozed = info.versionCode == prefs.getLong(PREF_SNOOZED_VERSION_CODE, -1L)
                && now < prefs.getLong(PREF_SNOOZE_UNTIL_MS, 0L);
        return !snoozed && isHttpsUrl(info.apkUrl);
    }

    /** Opens the installer for an APK that finished downloading, or after the permission screen. */
    public static void onMainActivityResume(final Activity activity) {
        if (activity == null) {
            return;
        }
        sActivityRef = new WeakReference<>(activity);
        sIsResumed = true;
        final File apk = sPendingApkFile;
        if (sLaunchInstallerOnResume && apk != null && apk.isFile()) {
            sLaunchInstallerOnResume = false;
            launchWhenReady(activity, apk);
        } else if (sAwaitingPermissionReturn) {
            sAwaitingPermissionReturn = false;
            if (apk != null && apk.isFile() && canInstallPackages(activity)) {
                launchWhenReady(activity, apk);
            } else {
                sPendingApkFile = null;
            }
        }
    }

    private static void launchWhenReady(final Activity activity, final File apk) {
        activity.getWindow().getDecorView().post(() -> {
            if (isActivityUsable(activity)) {
                launchPackageInstaller(activity, apk);
            }
        });
    }

    public static void onMainActivityPause(Activity activity) {
        Activity current = sActivityRef.get();
        if (current == null || current == activity) {
            sIsResumed = false;
        }
    }

    public static void onMainActivityDestroy(Activity activity) {
        if (sActivityRef.get() == activity) {
            sIsResumed = false;
            dismissActiveDialog();
            sActivityRef = new WeakReference<>(null);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Checking and dialogs
    // ---------------------------------------------------------------------------------------------

    /** "Check for updates": always answers, also when up to date or when the check fails. */
    public static void checkManually(Activity activity) {
        if (!isActivityUsable(activity)) {
            return;
        }
        sActivityRef = new WeakReference<>(activity);
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        showCheckingDialog(activity, cancelled);
        final Context appContext = activity.getApplicationContext();
        new Thread(() -> {
            UpdateInfo fetched = null;
            try {
                fetched = fetchUpdateInfo(cancelled);
            } catch (Throwable ignored) {
            }
            final UpdateInfo info = fetched != null && fetched.versionCode > 0 ? fetched : null;
            MAIN_HANDLER.post(() -> {
                if (cancelled.get()) {
                    return;
                }
                dismissActiveDialog();
                Activity current = sActivityRef.get();
                if (!isActivityUsable(current)) {
                    return;
                }
                if (info == null) {
                    showMessageDialog(current, current.getString(R.string.update_check_failed));
                } else if (info.versionCode <= getInstalledVersionCode(appContext) || !isHttpsUrl(info.apkUrl)) {
                    showMessageDialog(current, current.getString(R.string.update_up_to_date));
                } else {
                    showUpdateAvailableDialog(current, info, true);
                }
            });
        }, "Fasih-ManualUpdateCheck").start();
    }

    private static void showCheckingDialog(Activity activity, final AtomicBoolean cancelled) {
        dismissActiveDialog();
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.HORIZONTAL);
        content.setGravity(Gravity.CENTER_VERTICAL);
        int side = dp(activity, 24);
        content.setPadding(side, dp(activity, 20), side, dp(activity, 12));
        ProgressBar spinner = new ProgressBar(activity);
        spinner.setIndeterminate(true);
        LinearLayout.LayoutParams spinnerParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spinnerParams.setMarginEnd(dp(activity, 16));
        content.addView(spinner, spinnerParams);
        TextView message = new TextView(activity);
        message.setText(R.string.update_checking_msg);
        message.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        content.addView(message);
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setView(content)
                .setNegativeButton(R.string.update_cancel_btn, (d, which) -> {
                    cancelled.set(true);
                    d.dismiss();
                })
                .setOnCancelListener(d -> cancelled.set(true))
                .create();
        sActiveDialog = dialog;
        dialog.show();
    }

    public static void showMessageDialog(Activity activity, String message) {
        dismissActiveDialog();
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setMessage(message)
                .setPositiveButton(R.string.update_ok_btn, null)
                .create();
        sActiveDialog = dialog;
        dialog.show();
    }

    /**
     * The new version and its changes. Offered automatically ({@code manual} false), "cancel"
     * snoozes the version and "ignore" hides it for good; asked for, "cancel" only closes.
     */
    public static void showUpdateAvailableDialog(final Activity activity, final UpdateInfo info, final boolean manual) {
        dismissActiveDialog();
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        int side = dp(activity, 24);
        int top = dp(activity, 12);
        content.setPadding(side, top, side, top);

        TextView version = new TextView(activity);
        version.setText(activity.getString(R.string.update_version_label,
                !TextUtils.isEmpty(info.versionName) ? info.versionName : String.valueOf(info.versionCode)));
        version.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        version.setTypeface(null, Typeface.BOLD);
        content.addView(version);

        String changelog = selectLocalizedChangelog(activity, info);
        if (!TextUtils.isEmpty(changelog)) {
            TextView heading = new TextView(activity);
            heading.setText(R.string.update_whats_new_label);
            heading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            heading.setTypeface(null, Typeface.BOLD);
            LinearLayout.LayoutParams headingParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            headingParams.topMargin = dp(activity, 12);
            headingParams.bottomMargin = dp(activity, 6);
            content.addView(heading, headingParams);
            TextView changes = new TextView(activity);
            changes.setText(changelog);
            changes.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            changes.setLineSpacing(0, 1.25f);
            content.addView(changes);
        }
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(R.string.update_available_title)
                .setView(scroll)
                .setPositiveButton(R.string.update_download_btn, (d, which) -> {
                    d.dismiss();
                    startDownload(activity, info);
                })
                .setNegativeButton(R.string.update_cancel_btn, (d, which) -> {
                    if (!manual) {
                        snoozeVersion(activity, info.versionCode);
                    }
                    d.dismiss();
                });
        if (!manual) {
            builder.setOnCancelListener(d -> snoozeVersion(activity, info.versionCode));
            builder.setNeutralButton(R.string.update_ignore_btn, (d, which) -> {
                PreferenceManager.getDefaultSharedPreferences(activity.getApplicationContext()).edit()
                        .putLong(PREF_IGNORED_VERSION_CODE, info.versionCode).apply();
                d.dismiss();
            });
        }
        AlertDialog dialog = builder.create();
        sActiveDialog = dialog;
        dialog.show();
    }

    /** "Later": the automatic check stays quiet about this version for a while. */
    public static void snoozeVersion(Context context, long versionCode) {
        if (context == null || versionCode <= 0) {
            return;
        }
        PreferenceManager.getDefaultSharedPreferences(context.getApplicationContext()).edit()
                .putLong(PREF_SNOOZED_VERSION_CODE, versionCode)
                .putLong(PREF_SNOOZE_UNTIL_MS, System.currentTimeMillis() + AUTO_CHECK_INTERVAL_MS)
                .apply();
    }

    // ---------------------------------------------------------------------------------------------
    // Downloading and installing
    // ---------------------------------------------------------------------------------------------

    /** Downloads the update with a progress dialog (or reuses a valid earlier download) and installs it. */
    public static void startDownload(Activity activity, final UpdateInfo info) {
        if (!isActivityUsable(activity)) {
            return;
        }
        final File updatesDir = new File(activity.getApplicationContext().getFilesDir(), "updates");
        if (!updatesDir.exists()) {
            updatesDir.mkdirs();
        }
        final File apk = new File(updatesDir, "update_" + info.versionCode + ".apk");
        if (apk.isFile() && isDownloadedApkValid(apk, info)) {
            launchPackageInstaller(activity, apk);
            return;
        }
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        dismissActiveDialog();
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        int side = dp(activity, 24);
        content.setPadding(side, dp(activity, 16), side, dp(activity, 8));
        final ProgressBar bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setIndeterminate(true);
        content.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        final TextView percentText = new TextView(activity);
        percentText.setText("0%");
        percentText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        textParams.topMargin = dp(activity, 10);
        content.addView(percentText, textParams);
        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.update_downloading_title)
                .setView(content)
                .setCancelable(false)
                .setNegativeButton(R.string.update_cancel_btn, (d, which) -> {
                    cancelled.set(true);
                    d.dismiss();
                })
                .create();
        sActiveDialog = dialog;
        dialog.show();

        final File partFile = new File(updatesDir, "update_" + info.versionCode + ".apk.part");
        new Thread(() -> {
            final boolean ok = downloadApk(info, updatesDir, apk, partFile, cancelled,
                    percent -> MAIN_HANDLER.post(() -> {
                        if (!cancelled.get() && dialog.isShowing()) {
                            bar.setIndeterminate(false);
                            bar.setProgress(percent);
                            percentText.setText(percent + "%");
                        }
                    }));
            MAIN_HANDLER.post(() -> {
                if (cancelled.get()) {
                    return;
                }
                dismissActiveDialog();
                Activity current = sActivityRef.get();
                if (!isActivityUsable(current)) {
                    return;
                }
                if (!ok || !apk.isFile()) {
                    showMessageDialog(current, current.getString(R.string.update_download_failed));
                } else if (sIsResumed) {
                    launchPackageInstaller(current, apk);
                } else {
                    sPendingApkFile = apk;
                    sLaunchInstallerOnResume = true;
                }
            });
        }, "Fasih-UpdateDownload").start();
    }

    /**
     * Downloads the APK into {@code partFile}, checks size and SHA-256, and moves it to
     * {@code apkFile}. Progress is reported at most every 150 ms.
     */
    private static boolean downloadApk(UpdateInfo info, File updatesDir, File apkFile, File partFile,
                                       AtomicBoolean cancelled, DownloadProgress progress) {
        HttpURLConnection connection = null;
        InputStream in = null;
        FileOutputStream out = null;
        boolean ok = false;
        try {
            if (partFile.exists()) {
                partFile.delete();
            }
            connection = openWithRedirects(info.apkUrl, cancelled, DOWNLOAD_READ_TIMEOUT_MS);
            long contentLength = getConnectionContentLength(connection);
            if (contentLength <= 0 && info.sizeBytes > 0) {
                contentLength = info.sizeBytes;
            }
            in = new BufferedInputStream(connection.getInputStream(), 16384);
            out = new FileOutputStream(partFile);
            MessageDigest digest = TextUtils.isEmpty(info.sha256) ? null : MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[16384];
            long total = 0;
            long lastReportMs = 0;
            int lastPercent = -1;
            int read;
            while ((read = in.read(buffer)) != -1 && !cancelled.get()) {
                out.write(buffer, 0, read);
                if (digest != null) {
                    digest.update(buffer, 0, read);
                }
                total += read;
                if (contentLength > 0) {
                    int percent = (int) Math.min(100L, total * 100 / contentLength);
                    long now = System.currentTimeMillis();
                    if (percent != lastPercent && (now - lastReportMs >= 150 || percent == 100)) {
                        progress.onProgress(percent);
                        lastPercent = percent;
                        lastReportMs = now;
                    }
                }
            }
            out.close();
            out = null;
            in.close();
            in = null;
            if (!cancelled.get() && total > 0) {
                boolean sizeOk = info.sizeBytes <= 0 || total == info.sizeBytes;
                boolean hashOk = digest == null || bytesToHex(digest.digest()).equalsIgnoreCase(info.sha256.trim());
                if (sizeOk && hashOk) {
                    cleanupOtherApks(updatesDir, apkFile.getName());
                    if (apkFile.exists()) {
                        apkFile.delete();
                    }
                    ok = partFile.renameTo(apkFile);
                }
            }
        } catch (Throwable ignored) {
            ok = false;
        } finally {
            closeQuietly(out);
            closeQuietly(in);
            if (connection != null) {
                try {
                    connection.disconnect();
                } catch (Throwable ignored) {
                }
            }
            if (!ok && partFile.exists()) {
                partFile.delete();
            }
        }
        return ok;
    }

    /**
     * Opens the package installer for {@code apk}. Without the "install unknown apps" permission,
     * Android shows its permission screen first; the install continues on return.
     */
    public static void launchPackageInstaller(Activity activity, File apk) {
        if (!isActivityUsable(activity) || apk == null || !apk.isFile()) {
            return;
        }
        try {
            sPendingApkFile = apk;
            sAwaitingPermissionReturn = !canInstallPackages(activity);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(buildUpdateFileUri(apk), "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(intent);
        } catch (Throwable viewFailed) {
            try {
                Intent intent = new Intent(Intent.ACTION_INSTALL_PACKAGE);
                intent.setData(buildUpdateFileUri(apk));
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                activity.startActivity(intent);
            } catch (Throwable installFailed) {
                sAwaitingPermissionReturn = false;
                sPendingApkFile = null;
                showMessageDialog(activity, activity.getString(R.string.update_download_failed));
            }
        }
    }

    private static Uri buildUpdateFileUri(File apk) {
        return new Uri.Builder()
                .scheme("content")
                .authority(FILE_PROVIDER_AUTHORITY)
                .encodedPath("/updates/" + Uri.encode(apk.getName()))
                .build();
    }

    private static boolean canInstallPackages(Context context) {
        if (Build.VERSION.SDK_INT < 26) {
            return true;
        }
        try {
            return context.getPackageManager().canRequestPackageInstalls();
        } catch (Throwable t) {
            return true;
        }
    }

    /** Downloads and parses update.json (bypassing caches); null when cancelled. */
    public static UpdateInfo fetchUpdateInfo(AtomicBoolean cancelled) throws Exception {
        HttpURLConnection connection = null;
        InputStream in = null;
        try {
            connection = openWithRedirects(UPDATE_JSON_URL + "?t=" + System.currentTimeMillis(), cancelled, READ_TIMEOUT_MS);
            in = new BufferedInputStream(connection.getInputStream(), 8192);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (cancelled != null && cancelled.get()) {
                    return null;
                }
                total += read;
                if (total > MAX_UPDATE_JSON_BYTES) {
                    throw new IllegalStateException("update.json too large");
                }
                out.write(buffer, 0, read);
            }
            return parseUpdateJson(new String(out.toByteArray(), StandardCharsets.UTF_8));
        } finally {
            closeQuietly(in);
            if (connection != null) {
                try {
                    connection.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void closeQuietly(Closeable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (Throwable ignored) {
            }
        }
    }

    public static UpdateInfo parseUpdateJson(String json) throws Exception {
        JSONObject root = new JSONObject(json);
        return new UpdateInfo(root.optLong("versionCode", 0L), text(root, "versionName"), text(root, "apkUrl"),
                text(root, "sha256"), root.optLong("sizeBytes", 0L), text(root, "changelogAr"), text(root, "changelogEn"));
    }

    /** A trimmed text field; missing or JSON null gives "" (Android's optString would give "null"). */
    private static String text(JSONObject object, String name) {
        return object.isNull(name) ? "" : object.optString(name, "").trim();
    }

    /** Opens an HTTPS URL, following up to five redirects (HTTPS only); only 2xx responses are returned. */
    public static HttpURLConnection openWithRedirects(String url, AtomicBoolean cancelled, int readTimeoutMs) throws Exception {
        for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
            if (cancelled != null && cancelled.get()) {
                throw new InterruptedException("Cancelled");
            }
            if (!isHttpsUrl(url)) {
                throw new SecurityException("Only HTTPS URLs are allowed");
            }
            URL current = new URL(url);
            HttpURLConnection connection = (HttpURLConnection) current.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(readTimeoutMs);
            connection.setUseCaches(false);
            connection.setRequestProperty("Cache-Control", "no-cache");
            connection.setRequestProperty("User-Agent", "Fasih-Android");
            int code = connection.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String location = connection.getHeaderField("Location");
                connection.disconnect();
                if (TextUtils.isEmpty(location)) {
                    throw new IllegalStateException("Redirect missing Location");
                }
                url = new URL(current, location).toString();
            } else if (code < 200 || code >= 300) {
                connection.disconnect();
                throw new IllegalStateException("HTTP " + code);
            } else {
                return connection;
            }
        }
        throw new IllegalStateException("Too many redirects");
    }

    /** True when the downloaded APK has the announced size and, if one is announced, SHA-256. */
    private static boolean isDownloadedApkValid(File apk, UpdateInfo info) {
        try {
            if (info.sizeBytes > 0 && apk.length() != info.sizeBytes) {
                return false;
            }
            if (TextUtils.isEmpty(info.sha256)) {
                return apk.length() > 1024;
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = new BufferedInputStream(new FileInputStream(apk), 16384)) {
                byte[] buffer = new byte[16384];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            return bytesToHex(digest.digest()).equalsIgnoreCase(info.sha256.trim());
        } catch (Throwable t) {
            return false;
        }
    }

    /** The response size from Content-Length, or -1 when unknown. */
    public static long getConnectionContentLength(HttpURLConnection connection) {
        try {
            String header = connection.getHeaderField("Content-Length");
            if (!TextUtils.isEmpty(header)) {
                long length = Long.parseLong(header.trim());
                if (length > 0) {
                    return length;
                }
            }
        } catch (Throwable ignored) {
        }
        int length = connection.getContentLength();
        return length > 0 ? length : -1L;
    }

    /** Deletes every downloaded APK except {@code keepName}. */
    public static void cleanupOtherApks(File updatesDir, String keepName) {
        File[] files = updatesDir.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            if (file != null && file.isFile() && file.getName().endsWith(".apk") && !file.getName().equals(keepName)) {
                file.delete();
            }
        }
    }

    /** Deletes unfinished downloads and APKs that are not newer than the installed version. */
    public static void cleanupOldApks(Context context) {
        try {
            File[] files = new File(context.getFilesDir(), "updates").listFiles();
            if (files == null) {
                return;
            }
            long installed = getInstalledVersionCode(context);
            PackageManager packageManager = context.getPackageManager();
            for (File file : files) {
                if (file == null || !file.isFile()) {
                    continue;
                }
                String name = file.getName();
                if (name.endsWith(".part")) {
                    if (sPendingApkFile == null) {
                        file.delete();
                    }
                } else if (name.endsWith(".apk")) {
                    PackageInfo archive = packageManager.getPackageArchiveInfo(file.getAbsolutePath(), 0);
                    if (archive == null || versionCodeOf(archive) <= installed) {
                        file.delete();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static long getInstalledVersionCode(Context context) {
        try {
            return versionCodeOf(context.getPackageManager().getPackageInfo(context.getPackageName(), 0));
        } catch (Throwable t) {
            return 0L;
        }
    }

    @SuppressWarnings("deprecation")
    private static long versionCodeOf(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    /** The changes in the interface's language (Arabic or English), else in the other one. */
    public static String selectLocalizedChangelog(Context context, UpdateInfo info) {
        if (info == null) {
            return "";
        }
        boolean arabic = isArabicAppLocale(context);
        String preferred = arabic ? info.changelogAr : info.changelogEn;
        if (TextUtils.isEmpty(preferred)) {
            return arabic ? info.changelogEn : info.changelogAr;
        }
        return preferred;
    }

    @SuppressWarnings("deprecation")
    public static boolean isArabicAppLocale(Context context) {
        try {
            Configuration configuration = context.getResources().getConfiguration();
            String language;
            if (Build.VERSION.SDK_INT >= 24 && !configuration.getLocales().isEmpty()) {
                language = configuration.getLocales().get(0).getLanguage();
            } else {
                language = configuration.locale != null ? configuration.locale.getLanguage() : null;
            }
            if (TextUtils.isEmpty(language)) {
                language = Locale.getDefault().getLanguage();
            }
            return "ar".equalsIgnoreCase(language);
        } catch (Throwable t) {
            return "ar".equalsIgnoreCase(Locale.getDefault().getLanguage());
        }
    }

    public static boolean isHttpsUrl(String url) {
        return url != null && url.toLowerCase(Locale.US).startsWith("https://");
    }

    public static boolean isActivityUsable(Activity activity) {
        return activity != null && !activity.isFinishing() && !activity.isDestroyed();
    }

    public static void dismissActiveDialog() {
        try {
            if (sActiveDialog != null && sActiveDialog.isShowing()) {
                sActiveDialog.dismiss();
            }
        } catch (Throwable ignored) {
        }
        sActiveDialog = null;
    }

    private static int dp(Context context, int dp) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp,
                context.getResources().getDisplayMetrics()));
    }

    public static String bytesToHex(byte[] bytes) {
        StringBuilder hex = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return hex.toString();
    }
}
