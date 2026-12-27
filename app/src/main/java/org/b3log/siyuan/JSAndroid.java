package org.b3log.siyuan;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.media.MediaScannerConnection;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.MimeTypeMap;
import android.webkit.WebView;

import androidx.core.app.ActivityCompat;
import androidx.activity.result.ActivityResult;
import androidx.core.app.AlarmManagerCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.app.ShareCompat;
import androidx.core.content.FileProvider;

import com.blankj.utilcode.util.KeyboardUtils;
import com.blankj.utilcode.util.StringUtils;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import mobile.Mobile;

/**
 * JavaScript 接口.
 *
 * @author <a href="https://88250.b3log.org">Liang Ding</a>
 * @author <a href="https://github.com/Soltus">绛亽</a>
 * @version 1.6.0.9, Aug 28, 2026
 * @since 1.0.0
 */
public final class JSAndroid {
    private MainActivity activity;
    private final WordSelectionController wordSelection;
    private final Object exportFileLock = new Object();
    private PendingExportFile pendingExportFile;
    private String pendingGalleryAsset;

    private static final class PendingExportFile {
        private final String url;
        private final String requestID;
        private String suggestedName;
        private ExportFileLease lease;

        private PendingExportFile(final String url, final String requestID, final String suggestedName) {
            this.url = url;
            this.requestID = requestID;
            this.suggestedName = suggestedName;
        }
    }

    static final class ExportFileLease {
        private final String id;
        private final String path;
        private final String name;
        private final long size;

        ExportFileLease(final String id, final String path, final String name, final long size) {
            this.id = id;
            this.path = path;
            this.name = name;
            this.size = size;
        }
    }

    public JSAndroid(final MainActivity activity) {
        this.activity = activity;
        this.wordSelection = WordSelectionController.install(activity.webView);
    }

    @JavascriptInterface
    public void logInputEvent(final String details) {
        if (StringUtils.isEmpty(details)) {
            return;
        }
        Utils.logInfo("input", "DOM input event [" + details.substring(0, Math.min(details.length(), 2048)) + "]");
    }

    @JavascriptInterface
    public void cancelNotification(final int id) {
        final Intent intent = new Intent(this.activity, NotificationReceiver.class);
        final PendingIntent pendingIntent = PendingIntent.getBroadcast(this.activity, id, intent, PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
        if (pendingIntent != null) {
            final AlarmManager alarmManager = (AlarmManager) this.activity.getSystemService(Context.ALARM_SERVICE);
            alarmManager.cancel(pendingIntent);
            pendingIntent.cancel();
        }

        NotificationManagerCompat.from(this.activity).cancel(id);
    }

    @JavascriptInterface
    public int sendNotification(final String channel, final String title, final String body, final int delayInSeconds) {
        if (ActivityCompat.checkSelfPermission(this.activity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            Utils.showToast(this.activity, "请允许通知权限以接收通知 / Please allow notification permission to receive notifications");
            openNotificationSettings(this.activity);
            return -1;
        }

        if (!NotificationReceiver.createNotificationChannel(activity, channel)) {
            return -1;
        }

        final int ret = NotificationReceiver.getNextNotificationId();
        if (0 < delayInSeconds) {
            final AlarmManager alarmManager = (AlarmManager) this.activity.getSystemService(Context.ALARM_SERVICE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
                Utils.showToast(this.activity, "请允许精确闹钟权限以接收定时通知（同时需要允许自启动） / Please allow exact alarm permission to receive scheduled notifications (also need to allow auto-start)");
                final Intent intent = new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
                intent.setData(Uri.parse("package:" + this.activity.getPackageName()));
                this.activity.startActivity(intent);
                return -1;
            }

            final Intent intent = new Intent(this.activity, NotificationReceiver.class);
            intent.putExtra("channel", channel);
            intent.putExtra("id", ret);
            intent.putExtra("title", title);
            intent.putExtra("body", body);
            final long triggerTime = SystemClock.elapsedRealtime() + (delayInSeconds * 1000L);
            final PendingIntent pendingIntent = PendingIntent.getBroadcast(this.activity, ret, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            AlarmManagerCompat.setExactAndAllowWhileIdle((AlarmManager) this.activity.getSystemService(Context.ALARM_SERVICE), AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerTime, pendingIntent);
            return ret;
        }

        final PendingIntent resultPendingIntent = NotificationReceiver.createNotificationPendingIntent(this.activity);
        final NotificationCompat.Builder builder = new NotificationCompat.Builder(activity, channel).
                setVisibility(NotificationCompat.VISIBILITY_PRIVATE).
                setPriority(NotificationCompat.PRIORITY_HIGH).
                setSmallIcon(R.drawable.icon).
                setContentTitle(title).
                setContentText(body).
                setAutoCancel(true).
                setContentIntent(resultPendingIntent).
                setCategory(Notification.CATEGORY_REMINDER);
        NotificationManagerCompat.from(this.activity).notify(ret, builder.build());
        return ret;
    }

    static void openNotificationSettings(final Activity activity) {
        activity.runOnUiThread(() -> {
            final Intent intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            intent.putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName());
            try {
                activity.startActivity(intent);
            } catch (final ActivityNotFoundException | SecurityException e) {
                // 部分系统未提供通知设置入口，使用应用详情页供用户管理权限。
                final Intent fallback = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                fallback.setData(Uri.parse("package:" + activity.getPackageName()));
                try {
                    activity.startActivity(fallback);
                } catch (final ActivityNotFoundException | SecurityException fallbackError) {
                    Utils.logError("notification", "open notification settings failed", fallbackError);
                }
            }
        });
    }

    @JavascriptInterface
    public void exit() {
        this.activity.exit();
    }

    @JavascriptInterface
    public void openMarkdownEditor() {
        this.activity.runOnUiThread(() -> {
            Intent intent = new Intent(this.activity, MarkdownActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            this.activity.startActivity(intent);
        });
    }

    @JavascriptInterface
    public void hideKeyboard() {
        if (wordSelection != null) {
            wordSelection.cancel();
        }
        activity.runOnUiThread(() -> {
            final WebView webView = activity.findViewById(R.id.webView);
            Utils.hideKeyboardAndToolbar(activity, webView, false);
            KeyboardUtils.hideSoftInput(activity);
        });
    }

    @JavascriptInterface
    public void showKeyboard() {
        activity.runOnUiThread(() -> {
            final WebView webView = activity.findViewById(R.id.webView);
            Utils.showSoftKeyboard(activity, webView);
        });
    }

    @JavascriptInterface
    public void setWebViewFocusable(final boolean focusable) {
        if (wordSelection != null) {
            wordSelection.cancel();
        }
        activity.runOnUiThread(() -> {
            final WebView webView = activity.findViewById(R.id.webView);
            Utils.setWebViewFocusable(webView, focusable);
        });
    }

    @JavascriptInterface
    public String getWordSelection(final String text, final int start, final int end) {
        try {
            return WordSelection.expand(text, start, end);
        } catch (final RuntimeException e) {
            // 系统词典不可用时保留当前选区，不记录正文内容。
            return "";
        }
    }

    @JavascriptInterface
    public boolean prepareWordSelection(final String word, final int startAdjust, final int endAdjust) {
        return wordSelection != null && wordSelection.prepare(word, startAdjust, endAdjust);
    }

    @JavascriptInterface
    public String getBlockURL() {
        String blockURL = activity.getIntent().getStringExtra("blockURL");
        if (StringUtils.isEmpty(blockURL)) {
            blockURL = "";
        }
        return blockURL;
    }

    @JavascriptInterface
    public void setWebViewDebuggingEnabled(final boolean debuggable) {
        activity.runOnUiThread(() -> activity.setWebViewDebuggable(debuggable));
    }

    @JavascriptInterface
    public String readClipboard() {
        final ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        final ClipData clipData = clipboard.getPrimaryClip();
        if (null == clipData) {
            return "";
        }

        final ClipData.Item item = clipData.getItemAt(0);
        if (null != item.getUri()) {
            final Uri uri = item.getUri();
            final String url = uri.toString();
            if (url.startsWith("http://127.0.0.1:6806/assets/")) {
                final int idx = url.indexOf("assets/");
                final String asset = url.substring(idx);
                String name = asset.substring(asset.lastIndexOf("/") + 1);
                final int suffixIdx = name.lastIndexOf(".");
                if (0 < suffixIdx) {
                    name = name.substring(0, suffixIdx);
                }
                if (23 < StringUtils.length(name)) {
                    name = name.substring(0, name.length() - 23);
                }
                return "![" + name + "](" + asset + ")";
            }
        }

        final CharSequence text = item.getText();
        if (null == text) {
            return "";
        }
        return text.toString();
    }

    @JavascriptInterface
    public String readHTMLClipboard() {
        final ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        final ClipData clipData = clipboard.getPrimaryClip();
        if (null == clipData) {
            return "";
        }

        final ClipData.Item item = clipData.getItemAt(0);
        String ret = item.getHtmlText();
        if (null == ret) {
            ret = "";
        }
        return ret;
    }

    @JavascriptInterface
    public String readSiYuanHTMLClipboard() {
        final ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        final ClipData clipData = clipboard.getPrimaryClip();
        if (null == clipData) {
            return "";
        }

        if (clipData.getDescription().hasMimeType("text/siyuan") && 2 == clipData.getItemCount()) {
            final ClipData.Item item = clipData.getItemAt(1);
            final CharSequence text = item.getText();
            if (null != text) {
                return text.toString();
            }
        }
        return "";
    }

    @JavascriptInterface
    public void writeImageClipboard(final String uri) {
        HttpURLConnection connection = null;
        try {
            final InputStream inputStream;
            if (uri.startsWith("assets/")) {
                final File asset = WorkspaceAssetPath.findFile(new File(Mobile.getCurrentWorkspacePath()),
                        uri, Mobile::getAssetAbsPath);
                if (asset == null) {
                    return;
                }
                inputStream = new FileInputStream(asset);
            } else {
                final String imageURL = uri.startsWith("http://") || uri.startsWith("https://")
                        ? uri : "http://127.0.0.1:6806/" + uri.replaceFirst("^/", "");
                connection = (HttpURLConnection) new URL(imageURL).openConnection();
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(30000);
                connection.connect();
                inputStream = connection.getInputStream();
            }

            final File clipboardDir = new File(activity.getCacheDir(), "clipboard");
            if (!clipboardDir.exists() && !clipboardDir.mkdirs()) {
                throw new IllegalStateException("create clipboard directory failed");
            }
            final File imageFile = new File(clipboardDir, "image.png");
            try (final InputStream input = inputStream;
                 final FileOutputStream output = new FileOutputStream(imageFile)) {
                final Bitmap bitmap = BitmapFactory.decodeStream(input);
                if (null == bitmap) {
                    throw new IllegalArgumentException("decode clipboard image failed");
                }
                try {
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                        throw new IllegalStateException("encode clipboard image failed");
                    }
                } finally {
                    bitmap.recycle();
                }
            }

            final Uri contentUri = FileProvider.getUriForFile(activity, BuildConfig.APPLICATION_ID, imageFile);
            final ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            final ClipData clip = ClipData.newUri(activity.getContentResolver(), "Copied img from SiYuan", contentUri);
            clipboard.setPrimaryClip(clip);
            cleanupLegacyImageClipboard();
        } catch (final Exception e) {
            Utils.logError("JSAndroid", "write image clipboard failed", e);
        } finally {
            if (null != connection) {
                connection.disconnect();
            }
        }
    }

    private void cleanupLegacyImageClipboard() {
        final File externalFilesDir = activity.getExternalFilesDir(null);
        if (null == externalFilesDir) {
            return;
        }

        final File legacyClipboardDir = new File(externalFilesDir, "clipboard");
        final File[] entries = legacyClipboardDir.listFiles();
        if (null == entries) {
            return;
        }
        if (0 == entries.length) {
            if (!legacyClipboardDir.delete()) {
                Log.w("JSAndroid", "delete legacy clipboard directory failed");
            }
            return;
        }
        if (1 != entries.length || !entries[0].isFile() || !"image.png".equals(entries[0].getName())) {
            return;
        }
        if (!entries[0].delete()) {
            Log.w("JSAndroid", "delete legacy clipboard image failed");
            return;
        }
        if (!legacyClipboardDir.delete()) {
            Log.w("JSAndroid", "delete legacy clipboard directory failed");
        }
    }

    @JavascriptInterface
    public void writeClipboard(final String content) {
        final ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        final ClipData clip = ClipData.newPlainText("Copied text from SiYuan", content);
        clipboard.setPrimaryClip(clip);
    }

    @JavascriptInterface
    public void writeHTMLClipboard(final String text, final String html) {
        final ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        final ClipData clip = ClipData.newHtmlText("Copied html from SiYuan", text, html);
        clipboard.setPrimaryClip(clip);
    }

    @JavascriptInterface
    public void writeSiYuanHTMLClipboard(final String text, final String html, final String siyuanHTML) {
        final ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        final String[] mimeTypes = new String[]{ClipDescription.MIMETYPE_TEXT_PLAIN, ClipDescription.MIMETYPE_TEXT_HTML, "text/siyuan"};
        final ClipData.Item standardItem = new ClipData.Item(text, html, null, null);
        final ClipData.Item siyuanItem = new ClipData.Item(siyuanHTML);
        ClipData clipData = new ClipData("Copied html from SiYuan", mimeTypes, standardItem);
        clipData.addItem(siyuanItem);
        clipboard.setPrimaryClip(clipData);
    }

    @JavascriptInterface
    public void returnDesktop() {
        final Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_HOME);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity.startActivity(intent);
    }

    @JavascriptInterface
    public void exportByDefault(String url) {
        Utils.openByDefaultBrowser(url, activity);
    }

    @JavascriptInterface
    public void shareAsset(final String url) {
        if (url == null || !url.startsWith("assets/")) {
            Mobile.showMsg(Mobile.language(475), 5000);
            return;
        }
        new Thread(() -> {
            try {
                final String path = Mobile.getAssetSharePath(url);
                if (StringUtils.isEmpty(path)) {
                    Mobile.showMsg(Mobile.language(475), 5000);
                    return;
                }
                final Uri uri = FileProvider.getUriForFile(activity, BuildConfig.APPLICATION_ID, new File(path));
                final String type = Mobile.getMimeTypeByExt(path);
                final Intent intent = new Intent(Intent.ACTION_SEND)
                        .setTypeAndNormalize(StringUtils.isEmpty(type) ? "application/octet-stream" : type)
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                intent.setClipData(ClipData.newRawUri(null, uri));
                activity.runOnUiThread(() -> {
                    try {
                        activity.startActivity(Intent.createChooser(intent, null));
                    } catch (final Exception e) {
                        Utils.logError("JSAndroid", "share asset failed", e);
                        Mobile.showMsg(Mobile.language(475), 5000);
                    }
                });
            } catch (final Exception e) {
                Utils.logError("JSAndroid", "prepare asset for sharing failed", e);
                Mobile.showMsg(Mobile.language(475), 5000);
            }
        }).start();
    }

    @JavascriptInterface
    public void saveAssetToGallery(final String url) {
        if (url == null || !url.startsWith("assets/")) {
            Mobile.showMsg(Mobile.language(477), 5000);
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q || ActivityCompat.checkSelfPermission(
                activity, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) {
            saveGalleryAsset(url);
            return;
        }
        activity.runOnUiThread(() -> {
            if (null != pendingGalleryAsset) {
                return;
            }
            pendingGalleryAsset = url;
            try {
                activity.launchGalleryPermissionRequest();
            } catch (final Exception e) {
                Utils.logError("JSAndroid", "request gallery permission failed", e);
                onGalleryPermissionResult(false);
            }
        });
    }

    void onGalleryPermissionResult(final boolean granted) {
        final String url = pendingGalleryAsset;
        pendingGalleryAsset = null;
        if (null == url) {
            return;
        }
        if (granted) {
            saveGalleryAsset(url);
        } else {
            Mobile.showMsg(Mobile.language(477), 5000);
        }
    }

    private void saveGalleryAsset(final String url) {
        new Thread(() -> {
            ExportFileLease lease = null;
            try {
                lease = acquireExportFileLease(url, "");
                final int extensionIndex = lease.name.lastIndexOf('.');
                final String mappedType = extensionIndex < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                        lease.name.substring(extensionIndex + 1).toLowerCase(Locale.ROOT));
                final String mimeType = null == mappedType ? Mobile.getMimeTypeByExt(lease.path) : mappedType;
                final boolean isVideo = mimeType.startsWith("video/");
                if ((!isVideo && !mimeType.startsWith("image/")) || lease.size == 0) {
                    throw new IllegalStateException("Asset is not a nonempty image or video");
                }
                final String directory = isVideo ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_PICTURES;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    final Uri collection = isVideo ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                            : MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                    saveExportFileToMediaStore(activity.getContentResolver(), lease, mimeType, directory, collection);
                    Mobile.showMsg(Mobile.language(476), 5000);
                } else {
                    saveLegacyGalleryMedia(lease, mimeType, directory);
                }
            } catch (final Exception e) {
                Utils.logError("JSAndroid", "save gallery asset failed", e);
                Mobile.showMsg(Mobile.language(477), 5000);
            } finally {
                releaseExportFileLease(lease);
            }
        }).start();
    }

    static Uri saveExportFileToMediaStore(final ContentResolver resolver, final ExportFileLease lease,
                                         final String mimeType, final String directory, final Uri collection)
            throws Exception {
        final ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, lease.name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, directory);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        final Uri destination = resolver.insert(collection, values);
        if (null == destination) {
            throw new IllegalStateException("Cannot create media destination");
        }
        try {
            final java.io.OutputStream output = resolver.openOutputStream(destination, "w");
            if (null == output) {
                throw new IllegalStateException("Cannot open media destination");
            }
            copyExportFile(lease, output);
            final ContentValues published = new ContentValues();
            published.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (resolver.update(destination, published, null, null) < 1) {
                throw new IllegalStateException("Cannot publish media destination");
            }
            return destination;
        } catch (final Exception e) {
            try {
                resolver.delete(destination, null, null);
            } catch (final Exception cleanupError) {
                Utils.logError("JSAndroid", "remove incomplete media export failed", cleanupError);
            }
            throw e;
        }
    }

    private void saveLegacyGalleryMedia(final ExportFileLease lease, final String mimeType, final String directory)
            throws Exception {
        final File folder = Environment.getExternalStoragePublicDirectory(directory);
        if (!folder.mkdirs() && !folder.isDirectory()) {
            throw new IllegalStateException("Cannot create gallery directory");
        }
        final File destination = createUniqueExportFile(folder, lease.name);
        try {
            copyExportFile(lease, new FileOutputStream(destination));
            MediaScannerConnection.scanFile(activity, new String[]{destination.getAbsolutePath()},
                    new String[]{mimeType}, (path, uri) -> {
                        if (null == uri) {
                            destination.delete();
                        }
                        Mobile.showMsg(Mobile.language(null == uri ? 477 : 476), 5000);
                    });
        } catch (final Exception e) {
            destination.delete();
            throw e;
        }
    }

    @JavascriptInterface
    public void saveExportFile(final String url) {
        saveExportFileV2(url, "");
    }

    @JavascriptInterface
    public void saveExportFileV2(final String url, final String requestID) {
        if (StringUtils.isEmpty(url)) {
            notifyExportFileResult(requestID, "error", "");
            return;
        }

        String fileName = url.substring(url.lastIndexOf('/') + 1);
        final int queryIdx = fileName.indexOf('?');
        if (-1 != queryIdx) {
            fileName = fileName.substring(0, queryIdx);
        }
        try {
            fileName = URLDecoder.decode(fileName, "UTF-8");
        } catch (final Exception e) {
            Utils.logError("JSAndroid", "decode fileName failed", e);
        }
        if (StringUtils.isEmpty(fileName)) {
            fileName = "export";
        }

        final PendingExportFile request = new PendingExportFile(url, requestID, fileName);
        synchronized (exportFileLock) {
            if (null != pendingExportFile) {
                notifyExportFileResult(requestID, "error", "");
                Mobile.showMsg(Mobile.language(290), 5000);
                return;
            }
            pendingExportFile = request;
        }

        new Thread(() -> {
            try {
                request.lease = acquireExportFileLease(request.url, request.suggestedName);
                request.suggestedName = request.lease.name;
                activity.runOnUiThread(() -> {
                    try {
                        final Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                        intent.addCategory(Intent.CATEGORY_OPENABLE);
                        final String mimeType = Mobile.getMimeTypeByExt(request.suggestedName);
                        intent.setType(StringUtils.isEmpty(mimeType) ? "application/octet-stream" : mimeType);
                        intent.putExtra(Intent.EXTRA_TITLE, request.suggestedName);
                        activity.launchSaveExportFile(intent);
                    } catch (final ActivityNotFoundException e) {
                        clearPendingExportFile(request);
                        saveExportFileToDownloads(request);
                    } catch (final Exception e) {
                        clearPendingExportFile(request);
                        releaseExportFileLease(request);
                        Utils.logError("JSAndroid", "open export file picker failed", e);
                        notifyExportFileResult(request.requestID, "error", "");
                        Mobile.showMsg(Mobile.language(290), 5000);
                    }
                });
            } catch (final Exception e) {
                clearPendingExportFile(request);
                releaseExportFileLease(request);
                Utils.logError("JSAndroid", "prepare export file failed", e);
                notifyExportFileResult(request.requestID, "error", "");
                Mobile.showMsg(Mobile.language(290), 5000);
            }
        }).start();
    }

    void onSaveExportFileResult(final ActivityResult result) {
        final PendingExportFile request;
        synchronized (exportFileLock) {
            request = pendingExportFile;
            pendingExportFile = null;
        }
        if (null == request) {
            return;
        }
        if (Activity.RESULT_OK != result.getResultCode() || null == result.getData()
                || null == result.getData().getData()) {
            releaseExportFileLease(request);
            notifyExportFileResult(request.requestID, "canceled", "");
            return;
        }

        saveExportFileToURI(request, result.getData().getData());
    }

    private void clearPendingExportFile(final PendingExportFile request) {
        synchronized (exportFileLock) {
            if (pendingExportFile == request) {
                pendingExportFile = null;
            }
        }
    }

    private ExportFileLease acquireExportFileLease(final String url, final String suggestedName) throws Exception {
        final String leaseJSON = Mobile.acquireExportFile(url);
        if (StringUtils.isEmpty(leaseJSON)) {
            throw new IllegalStateException("Export file lease is unavailable");
        }
        final JSONObject lease = new JSONObject(leaseJSON);
        final String leaseID = lease.optString("leaseID");
        final String srcPath = lease.optString("path");
        String exportFileName = lease.optString("name", suggestedName);
        if (StringUtils.isEmpty(exportFileName)) {
            exportFileName = suggestedName;
        }
        final long expectedSize = lease.optLong("size", -1);
        if (StringUtils.isEmpty(srcPath) || StringUtils.isEmpty(leaseID) || expectedSize < 0) {
            if (!StringUtils.isEmpty(leaseID)) {
                Mobile.releaseExportFile(leaseID);
            }
            throw new IllegalStateException("Export file lease is invalid");
        }
        return new ExportFileLease(leaseID, srcPath, exportFileName, expectedSize);
    }

    private void releaseExportFileLease(final PendingExportFile request) {
        final ExportFileLease lease = request.lease;
        request.lease = null;
        releaseExportFileLease(lease);
    }

    private void releaseExportFileLease(final ExportFileLease lease) {
        if (null != lease) {
            try {
                Mobile.releaseExportFile(lease.id);
            } catch (final Exception e) {
                Utils.logError("JSAndroid", "release export file failed", e);
            }
        }
    }

    private static long copyExportFile(final ExportFileLease lease, final java.io.OutputStream outputStream) throws Exception {
        long writtenSize = 0;
        try (java.io.OutputStream destination = outputStream;
             java.io.FileInputStream inputStream = new java.io.FileInputStream(lease.path)) {
            final byte[] buffer = new byte[65536];
            int bytesRead;
            while ((bytesRead = inputStream.read(buffer)) != -1) {
                destination.write(buffer, 0, bytesRead);
                writtenSize += bytesRead;
            }
            destination.flush();
        }
        if (writtenSize != lease.size) {
            throw new IllegalStateException("Export file size does not match its lease");
        }
        return writtenSize;
    }

    private void saveExportFileToURI(final PendingExportFile request, final Uri destinationURI) {
        new Thread(() -> {
            boolean succeeded = false;
            String savedName = request.suggestedName;
            try {
                final ExportFileLease lease = request.lease;
                if (null == lease) {
                    throw new IllegalStateException("Export file lease is unavailable");
                }
                final java.io.OutputStream outputStream = activity.getContentResolver().openOutputStream(destinationURI, "w");
                if (null == outputStream) {
                    throw new IllegalStateException("Cannot open export destination");
                }
                copyExportFile(lease, outputStream);
                savedName = queryExportFileName(destinationURI, lease.name);
                succeeded = true;
            } catch (final Exception e) {
                Utils.logError("JSAndroid", "saveExportFile failed", e);
                try {
                    activity.getContentResolver().delete(destinationURI, null, null);
                } catch (final Exception ignored) {
                }
            } finally {
                releaseExportFileLease(request);
            }
            if (succeeded) {
                notifyExportFileResult(request.requestID, "success", savedName);
            } else {
                notifyExportFileResult(request.requestID, "error", "");
                Mobile.showMsg(Mobile.language(290), 5000);
            }
        }).start();
    }

    private void saveExportFileToDownloads(final PendingExportFile request) {
        new Thread(() -> {
            File destinationFile = null;
            boolean succeeded = false;
            String savedName = request.suggestedName;
            try {
                final ExportFileLease lease = request.lease;
                if (null == lease) {
                    throw new IllegalStateException("Export file lease is unavailable");
                }
                savedName = lease.name;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    final Uri destinationURI = saveExportFileToMediaStore(activity.getContentResolver(), lease,
                            Mobile.getMimeTypeByExt(lease.name), Environment.DIRECTORY_DOWNLOADS,
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI);
                    savedName = queryExportFileName(destinationURI, lease.name);
                } else {
                    final File downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                    if (!downloadsDir.exists() && !downloadsDir.mkdirs()) {
                        throw new IllegalStateException("Cannot create downloads directory");
                    }
                    destinationFile = createUniqueExportFile(downloadsDir, lease.name);
                    savedName = destinationFile.getName();
                    copyExportFile(lease, new java.io.FileOutputStream(destinationFile));
                }
                succeeded = true;
            } catch (final Exception e) {
                Utils.logError("JSAndroid", "saveExportFile fallback failed", e);
                try {
                    if (null != destinationFile) {
                        destinationFile.delete();
                    }
                } catch (final Exception ignored) {
                }
            } finally {
                releaseExportFileLease(request);
            }
            if (succeeded) {
                notifyExportFileResult(request.requestID, "success", savedName);
            } else {
                notifyExportFileResult(request.requestID, "error", "");
                Mobile.showMsg(Mobile.language(290), 5000);
            }
        }).start();
    }

    private File createUniqueExportFile(final File directory, final String requestedName) throws Exception {
        String safeName = new File(requestedName).getName();
        if (StringUtils.isEmpty(safeName)) {
            safeName = "export";
        }
        final int extensionIndex = safeName.lastIndexOf('.');
        final String baseName = extensionIndex > 0 ? safeName.substring(0, extensionIndex) : safeName;
        final String extension = extensionIndex > 0 ? safeName.substring(extensionIndex) : "";
        for (int index = 0; index < 10000; index++) {
            final String candidateName = 0 == index ? safeName : baseName + " (" + index + ")" + extension;
            final File candidate = new File(directory, candidateName);
            if (candidate.createNewFile()) {
                return candidate;
            }
        }
        throw new IllegalStateException("Cannot create a unique export destination");
    }

    private String queryExportFileName(final Uri uri, final String fallback) {
        try (Cursor cursor = activity.getContentResolver().query(
                uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (null != cursor && cursor.moveToFirst()) {
                final int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) {
                    final String name = cursor.getString(index);
                    if (!StringUtils.isEmpty(name)) {
                        return name;
                    }
                }
            }
        } catch (final Exception e) {
            Utils.logError("JSAndroid", "query export file name failed", e);
        }
        return fallback;
    }

    private void notifyExportFileResult(final String requestID, final String status, final String name) {
        if (StringUtils.isEmpty(requestID)) {
            return;
        }
        try {
            final JSONObject result = new JSONObject();
            result.put("status", status);
            if (!StringUtils.isEmpty(name)) {
                result.put("name", name);
            }
            final String script = "window.handleSaveExportFileResult && window.handleSaveExportFileResult("
                    + JSONObject.quote(requestID) + "," + JSONObject.quote(result.toString()) + ");";
            activity.runOnUiThread(() -> activity.webView.evaluateJavascript(script, null));
        } catch (final Exception e) {
            Utils.logError("JSAndroid", "notify export file result failed", e);
        }
    }

    @JavascriptInterface
    public void print(final String title, final String html) {
        final String filename = title + ".pdf";
        try {
            Utils.print(html, filename, activity);
        } catch (final Exception e) {
            Utils.logError("JSAndroid", "export PDF failed", e);
        }
    }

    @JavascriptInterface
    public int getScreenWidthPx() {
        return activity.getResources().getDisplayMetrics().widthPixels;
    }

    @JavascriptInterface
    public void openExternal(String url) {
        if (!url.startsWith("assets/")) {
            Utils.openByDefaultBrowser(url, activity);
            return;
        }

        // Support opening assets through other apps on the Android https://github.com/siyuan-note/siyuan/issues/10657
        try {
            final File asset = WorkspaceAssetPath.findFile(new File(Mobile.getCurrentWorkspacePath()),
                    url, Mobile::getAssetAbsPath);
            if (asset == null) {
                Utils.openByDefaultBrowser(ClipboardImagePolicy.ORIGIN + "/" + url, activity);
                return;
            }

            Log.d("js", asset.getAbsolutePath());
            final Uri uri = FileProvider.getUriForFile(activity.getApplicationContext(), BuildConfig.APPLICATION_ID, asset);
            final String type = Mobile.getMimeTypeByExt(asset.getAbsolutePath());
            Intent intent = new ShareCompat.IntentBuilder(activity.getApplicationContext())
                    .setStream(uri)
                    .setType(type)
                    .getIntent()
                    .setAction(Intent.ACTION_VIEW)
                    .setDataAndType(uri, type)
                    .addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            activity.startActivity(intent);
        } catch (Exception e) {
            Utils.logError("JSAndroid", "openExternal failed", e);
        }
    }

    @JavascriptInterface
    public void openAuthURL(final String url) {
        if (StringUtils.isEmpty(url) || url.startsWith("#")) {
            Utils.logError("JSAndroid", "openAuthURL failed: invalid url");
            return;
        }

        final Uri uri = Uri.parse(url);
        final String scheme = uri.getScheme();
        if ((!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            Utils.logError("JSAndroid", "openAuthURL failed: only support http/https protocol, not " + scheme);
            return;
        }

        Utils.tryOpenCustomTabs(uri, activity);
    }

    @JavascriptInterface
    public String getOIDCCallback() {
        final String callback = activity.getIntent().getStringExtra("oidcCallback");
        activity.getIntent().removeExtra("oidcCallback");
        return StringUtils.isEmpty(callback) ? "" : callback;
    }

    @JavascriptInterface
    public void changeStatusBarColor(final String color, final int appearanceMode) {
        activity.runOnUiThread(() -> {
            final int colorVal = parseColor(color);
            SystemBars.setAppearance(activity, appearanceMode == 0);
            // 窗口缩放和 WebView 重绘期间，各层背景均与页面主题保持一致。
            activity.getWindow().setBackgroundDrawable(new ColorDrawable(colorVal));
            activity.findViewById(android.R.id.content).setBackgroundColor(colorVal);
            ((View) activity.webView.getParent()).setBackgroundColor(colorVal);
            activity.webView.setBackgroundColor(colorVal);
            if (activity.keyboardWorkaround != null) activity.keyboardWorkaround.enableNavigationOverlay(activity.webView);
        });
    }

    private static final String LAN_PAIR_FILE = "youth-lan-pair.json";

    private File lanPairFile() {
        return new File(activity.getFilesDir(), LAN_PAIR_FILE);
    }

    @JavascriptInterface
    public String lanPairStatus() {
        final JSONObject result = new JSONObject();
        try {
            final File file = lanPairFile();
            final boolean isolated = Mobile.cloudBackupIsLANIsolated();
            result.put("ok", true);
            result.put("imported", file.isFile());
            if (isolated) {
                result.put("paused", true);
                result.put("isolated", true);
            }
            if (file.isFile()) {
                final JSONObject pair = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
                result.put("address", pair.optString("Address"));
            }
        } catch (final Exception e) {
            Utils.logError("lan-sync", "read pair status failed", e);
            try {
                result.put("ok", false);
                result.put("error", String.valueOf(e.getMessage()));
            } catch (final Exception ignored) {
            }
        }
        return result.toString();
    }

    @JavascriptInterface
    public String lanImportPair(final String content) {
        final JSONObject result = new JSONObject();
        try {
            final JSONObject pair = new JSONObject(content);
            if (pair.optString("Address").isEmpty() || pair.optString("Token").length() < 24 ||
                    !pair.has("Certificate") || !pair.has("Key")) {
                throw new IllegalArgumentException("配对文件无效");
            }
            final File file = lanPairFile();
            final File tmp = new File(activity.getFilesDir(), LAN_PAIR_FILE + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(content.getBytes(StandardCharsets.UTF_8));
            }
            if (file.exists() && !file.delete()) {
                throw new IllegalStateException("无法替换原配对文件");
            }
            if (!tmp.renameTo(file)) {
                throw new IllegalStateException("无法保存配对文件");
            }
            result.put("ok", true);
            result.put("address", pair.optString("Address"));
        } catch (final Exception e) {
            Utils.logError("lan-sync", "import pair failed", e);
            try {
                result.put("ok", false);
                result.put("error", String.valueOf(e.getMessage()));
            } catch (final Exception ignored) {
            }
        }
        return result.toString();
    }

    private final ExecutorService lanSyncExecutor = Executors.newSingleThreadExecutor();

    private void resolveLanSyncPromise(final String reqId, final String jsonResult) {
        final String safeId = JSONObject.quote(reqId == null ? "" : reqId);
        final String safePayload = JSONObject.quote(jsonResult == null ? "{\"Error\":\"局域网同步无响应\"}" : jsonResult);
        activity.runOnUiThread(() -> {
            if (activity.webView != null) {
                activity.webView.evaluateJavascript(
                        "window.__youthLanSyncResolve && window.__youthLanSyncResolve(" + safeId + "," + safePayload + ");",
                        null
                );
            }
        });
    }

    @JavascriptInterface
    public void lanSyncWorkspaceAsync(final String reqId, final String decisionsJson) {
        lanSyncExecutor.execute(() -> {
            try {
                final File pair = lanPairFile();
                if (!pair.isFile()) {
                    resolveLanSyncPromise(reqId, "{\"Error\":\"尚未导入配对文件\"}");
                    return;
                }
                final String resp = Mobile.lanSyncWorkspace(pair.getAbsolutePath(), decisionsJson == null ? "" : decisionsJson);
                resolveLanSyncPromise(reqId, resp);
            } catch (final Throwable e) {
                Utils.logError("lan-sync", "async sync workspace failed", e);
                resolveLanSyncPromise(reqId, "{\"Error\":\"局域网同步调用失败\"}");
            }
        });
    }

    @JavascriptInterface
    public String lanSyncWorkspace(final String decisionsJson) {
        try {
            final File pair = lanPairFile();
            if (!pair.isFile()) {
                return "{\"Error\":\"尚未导入配对文件\"}";
            }
            return Mobile.lanSyncWorkspace(pair.getAbsolutePath(), decisionsJson == null ? "" : decisionsJson);
        } catch (final Throwable e) {
            Utils.logError("lan-sync", "sync workspace failed", e);
            return "{\"Error\":\"局域网同步调用失败\"}";
        }
    }

    @JavascriptInterface
    public String lanReadRecovery(final String ticket) {
        try {
            return Mobile.lanReadRecovery(ticket == null ? "" : ticket);
        } catch (final Throwable e) {
            Utils.logError("lan-sync", "read conflict recovery failed", e);
            return "{\"Error\":\"读取冲突备份失败\"}";
        }
    }

    private final ExecutorService cloudBackupExecutor = Executors.newSingleThreadExecutor();
    private CloudBackupVaultStore cloudBackupVaultStore;

    private synchronized CloudBackupVaultStore cloudVault() {
        if (cloudBackupVaultStore == null) {
            cloudBackupVaultStore = new CloudBackupVaultStore(activity.getFilesDir());
        }
        return cloudBackupVaultStore;
    }

    private JSONObject buildMobileCloudRuntimeConfig(final CloudBackupVaultStore.StoredConfig cfg) throws Exception {
        final JSONObject obj = new JSONObject();
        obj.put("region", cfg.region);
        obj.put("endpoint", cfg.endpoint);
        obj.put("bucket", cfg.bucket);
        obj.put("accessKeyId", cfg.accessKeyId);
        obj.put("accessKeySecret", cfg.accessKeySecret);
        obj.put("keyPrefix", cfg.keyPrefix);
        obj.put("repoID", cfg.repoID);
        obj.put("masterKeyBase64", cfg.masterKeyBase64);
        obj.put("deviceName", Build.MANUFACTURER + " " + Build.MODEL);
        obj.put("deviceOS", "android");
        return obj;
    }

    private void resolveCloudBackupPromise(final String reqId, final String jsonResult) {
        final String safeId = JSONObject.quote(reqId == null ? "" : reqId);
        final String safePayload = JSONObject.quote(jsonResult == null ? "{\"ok\":false,\"error\":\"empty response\"}" : jsonResult);
        activity.runOnUiThread(() -> {
            if (activity.webView != null) {
                activity.webView.evaluateJavascript(
                        "window.__youthCloudBackupResolve && window.__youthCloudBackupResolve(" + safeId + "," + safePayload + ");",
                        null
                );
            }
        });
    }

    @JavascriptInterface
    public String cloudBackupStatus() {
        try {
            return Mobile.cloudBackupStatus(cloudVault().publicConfigJson());
        } catch (final Throwable e) {
            Utils.logError("cloud-backup", "status failed", e);
            return "{\"ok\":false,\"error\":\"读取云端备份状态失败\"}";
        }
    }

    @JavascriptInterface
    public void cloudBackupTestAsync(final String reqId, final String payloadJson) {
        cloudBackupExecutor.execute(() -> {
            try {
                final JSONObject input = new JSONObject(payloadJson == null || payloadJson.isEmpty() ? "{}" : payloadJson);
                final CloudBackupVaultStore.StoredConfig existing = cloudVault().load();
                final CloudBackupVaultStore.StoredConfig merged = CloudBackupVaultStore.merge(existing, input);
                final String resp = Mobile.cloudBackupTest(buildMobileCloudRuntimeConfig(merged).toString());
                resolveCloudBackupPromise(reqId, resp);
            } catch (final Throwable e) {
                Utils.logError("cloud-backup", "test connection failed", e);
                resolveCloudBackupPromise(reqId, "{\"ok\":false,\"error\":\"连接测试失败\"}");
            }
        });
    }

    @JavascriptInterface
    public void cloudBackupConfigureAsync(final String reqId, final String payloadJson) {
        cloudBackupExecutor.execute(() -> {
            try {
                final JSONObject input = new JSONObject(payloadJson == null || payloadJson.isEmpty() ? "{}" : payloadJson);
                final CloudBackupVaultStore.StoredConfig existing = cloudVault().load();
                final CloudBackupVaultStore.StoredConfig merged = CloudBackupVaultStore.merge(existing, input);
                final JSONObject req = buildMobileCloudRuntimeConfig(merged);
                final String previousID = existing == null ? "" : existing.repoID;
                req.put("previousRepoID", previousID);
                req.put("repoID", input.optString("repoID", merged.repoID).trim());
                if (existing != null && (!merged.bucket.equals(existing.bucket) || !merged.keyPrefix.equals(existing.keyPrefix))) {
                    req.remove("masterKeyBase64");
                }
                req.put("passphrase", input.optString("passphrase", ""));
                req.put("recoveryKey", input.optString("recoveryKey", ""));

                final String rawResp = Mobile.cloudBackupConfigure(req.toString());
                final JSONObject parsed = new JSONObject(rawResp);
                if (!parsed.optBoolean("ok", false)) {
                    resolveCloudBackupPromise(reqId, rawResp);
                    return;
                }
                merged.repoID = parsed.optString("repoID", merged.repoID);
                final String mk = parsed.optString("masterKeyBase64", "");
                if (!mk.isEmpty()) {
                    merged.masterKeyBase64 = mk;
                }
                cloudVault().save(merged);

                // 绝不将 masterKeyBase64 返回给 WebView，仅回传安全状态 JSON。
                final JSONObject safeStatus = new JSONObject(Mobile.cloudBackupStatus(cloudVault().publicConfigJson()));
                safeStatus.put("createdNewVault", parsed.optBoolean("createdNewVault", false));
                safeStatus.put("message", parsed.optString("message", "云端加密仓库配置已保存并解锁。"));
                resolveCloudBackupPromise(reqId, safeStatus.toString());
            } catch (final Throwable e) {
                Utils.logError("cloud-backup", "configure failed", e);
                resolveCloudBackupPromise(reqId, "{\"ok\":false,\"error\":\"保存云端备份配置失败\"}");
            }
        });
    }

    @JavascriptInterface
    public String cloudBackupStart(final String memo, final boolean fullCheck, final boolean force) {
        try {
            final CloudBackupVaultStore.StoredConfig cfg = cloudVault().load();
            if (cfg == null || !cfg.hasCredentials() || !cfg.vaultUnlocked()) {
                return "{\"ok\":false,\"error\":\"请先完成阿里云 OSS 配置并解锁云端备份仓库\"}";
            }
            return Mobile.cloudBackupStart(
                    buildMobileCloudRuntimeConfig(cfg).toString(),
                    memo == null ? "" : memo,
                    fullCheck,
                    force
            );
        } catch (final Throwable e) {
            Utils.logError("cloud-backup", "start failed", e);
            return "{\"ok\":false,\"error\":\"启动云端备份失败\"}";
        }
    }

    @JavascriptInterface
    public void cloudBackupSnapshotsAsync(final String reqId, final String deviceFilter) {
        cloudBackupExecutor.execute(() -> {
            try {
                final CloudBackupVaultStore.StoredConfig cfg = cloudVault().load();
                if (cfg == null || !cfg.hasCredentials() || !cfg.vaultUnlocked()) {
                    resolveCloudBackupPromise(reqId, "{\"ok\":false,\"error\":\"请先完成阿里云 OSS 配置并解锁云端备份仓库\"}");
                    return;
                }
                final String resp = Mobile.cloudBackupListSnapshots(
                        buildMobileCloudRuntimeConfig(cfg).toString(),
                        deviceFilter == null ? "all" : deviceFilter
                );
                resolveCloudBackupPromise(reqId, resp);
            } catch (final Throwable e) {
                Utils.logError("cloud-backup", "list snapshots failed", e);
                resolveCloudBackupPromise(reqId, "{\"ok\":false,\"error\":\"读取云端备份历史失败\"}");
            }
        });
    }

    @JavascriptInterface
    public String cloudBackupRestoreStart(final String deviceID, final String snapshotID, final String passphrase, final String recoveryKey) {
        try {
            final CloudBackupVaultStore.StoredConfig cfg = cloudVault().load();
            if (cfg == null || !cfg.hasCredentials() || cfg.repoID.isEmpty()) {
                return "{\"ok\":false,\"error\":\"请先完成阿里云 OSS 配置并解锁云端备份仓库\"}";
            }
            final File baseDir = activity.getExternalFilesDir(null);
            if (baseDir == null) {
                return "{\"ok\":false,\"error\":\"无法访问手机应用工作空间目录\"}";
            }
            final String safeSnap = (snapshotID == null ? "snapshot" : snapshotID).replaceAll("[^A-Za-z0-9._-]", "_");
            File targetDir = new File(baseDir, "restored-" + safeSnap);
            if (targetDir.exists()) {
                targetDir = new File(baseDir, "restored-" + safeSnap + "-" + System.currentTimeMillis());
            }
            return Mobile.cloudBackupRestoreStart(
                    buildMobileCloudRuntimeConfig(cfg).toString(),
                    deviceID == null ? "" : deviceID,
                    snapshotID == null ? "" : snapshotID,
                    targetDir.getAbsolutePath(),
                    passphrase == null ? "" : passphrase,
                    recoveryKey == null ? "" : recoveryKey
            );
        } catch (final Throwable e) {
            Utils.logError("cloud-backup", "restore start failed", e);
            return "{\"ok\":false,\"error\":\"启动云端恢复失败\"}";
        }
    }

    @JavascriptInterface
    public String cloudBackupClearIsolation(final boolean confirm) {
        try {
            return Mobile.cloudBackupClearLANIsolation(confirm);
        } catch (final Throwable e) {
            Utils.logError("cloud-backup", "clear isolation failed", e);
            return "{\"ok\":false,\"error\":\"解除局域网隔离失败\"}";
        }
    }

    @JavascriptInterface
    public String cloudBackupExportRecovery() {
        try {
            final CloudBackupVaultStore.StoredConfig cfg = cloudVault().load();
            if (cfg == null || !cfg.vaultUnlocked()) {
                return "{\"ok\":false,\"error\":\"云端备份仓库尚未解锁\"}";
            }
            final String keyText = Mobile.cloudBackupFormatRecoveryKey(cfg.repoID, cfg.masterKeyBase64);
            if (keyText == null || keyText.isEmpty()) {
                return "{\"ok\":false,\"error\":\"生成离线恢复密钥失败\"}";
            }
            final File docsDir = activity.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS);
            if (docsDir == null || (!docsDir.exists() && !docsDir.mkdirs())) {
                return "{\"ok\":false,\"error\":\"无法创建文档导出目录\"}";
            }
            final String fileName = "siyuan-backup-recovery-" + cfg.repoID + "-" + System.currentTimeMillis() + ".json";
            final File outFile = new File(docsDir, fileName);
            if (!outFile.createNewFile()) {
                return "{\"ok\":false,\"error\":\"目标恢复密钥文件已存在\"}";
            }
            try (FileOutputStream out = new FileOutputStream(outFile)) {
                out.write((keyText + "\n").getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            final JSONObject res = new JSONObject();
            res.put("ok", true);
            res.put("message", "离线恢复密钥已导出至 " + outFile.getAbsolutePath() + "，请转移到安全离线介质并删除手机副本。");
            return res.toString();
        } catch (final Throwable e) {
            Utils.logError("cloud-backup", "export recovery key failed", e);
            return "{\"ok\":false,\"error\":\"导出离线恢复密钥失败\"}";
        }
    }

    private final ExecutorService ossSyncExecutor = Executors.newSingleThreadExecutor();

    private boolean isOnWifiNetwork() {
        try {
            final ConnectivityManager cm = (ConnectivityManager) activity.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return false;
            }
            final Network active = cm.getActiveNetwork();
            if (active == null) {
                return false;
            }
            final NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            return caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
        } catch (final Throwable ignored) {
            return false;
        }
    }

    private void resolveOSSSyncPromise(final String reqId, final String jsonResult) {
        final String safeId = JSONObject.quote(reqId == null ? "" : reqId);
        final String safePayload = JSONObject.quote(jsonResult == null ? "{\"Error\":\"OSS 双向同步无响应\"}" : jsonResult);
        activity.runOnUiThread(() -> {
            if (activity.webView != null) {
                activity.webView.evaluateJavascript(
                        "window.__youthOSSSyncResolve && window.__youthOSSSyncResolve(" + safeId + "," + safePayload + ");",
                        null
                );
            }
        });
    }

    @JavascriptInterface
    public String ossSyncStatus() {
        try {
            final JSONObject st = new JSONObject(Mobile.ossSyncStatus(cloudVault().publicConfigJson()));
            st.put("onWifi", isOnWifiNetwork());
            return st.toString();
        } catch (final Throwable e) {
            Utils.logError("oss-sync", "status failed", e);
            return "{\"ok\":false,\"error\":\"读取 OSS 双向同步状态失败\"}";
        }
    }

    @JavascriptInterface
    public void ossSyncWorkspaceAsync(final String reqId, final String decisionsJson) {
        ossSyncExecutor.execute(() -> {
            try {
                final CloudBackupVaultStore.StoredConfig cfg = cloudVault().load();
                if (cfg == null || !cfg.hasCredentials() || !cfg.vaultUnlocked()) {
                    resolveOSSSyncPromise(reqId, "{\"Error\":\"请先完成阿里云 OSS 配置并解锁云端加密仓库\"}");
                    return;
                }
                final String resp = Mobile.ossSyncWorkspace(
                        buildMobileCloudRuntimeConfig(cfg).toString(),
                        decisionsJson == null ? "" : decisionsJson
                );
                resolveOSSSyncPromise(reqId, resp);
            } catch (final Throwable e) {
                Utils.logError("oss-sync", "async sync workspace failed", e);
                resolveOSSSyncPromise(reqId, "{\"Error\":\"阿里云 OSS 双向同步调用失败\"}");
            }
        });
    }

    @JavascriptInterface
    public String ossSyncReadRecovery(final String ticket) {
        try {
            return Mobile.ossSyncReadRecovery(ticket == null ? "" : ticket);
        } catch (final Throwable e) {
            Utils.logError("oss-sync", "read conflict recovery failed", e);
            return "{\"Error\":\"读取 OSS 同步冲突备份失败\"}";
        }
    }

    private int parseColor(String str) {
        try {
            str = str.trim();
            if (9 != str.length() || '#' != str.charAt(0)) {
                throw new IllegalArgumentException("invalid color format");
            }
            // 将 #RRGGBBAA 转换为 #AARRGGBB
            str = "#" + str.substring(7, 9) + str.substring(1, 7);
            return Color.parseColor(str);
        } catch (final Exception e) {
            Utils.logError("js", "parse color [" + str + "] failed", e);
            return Color.parseColor("#212224");
        }
    }
}
