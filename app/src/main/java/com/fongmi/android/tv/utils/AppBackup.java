package com.fongmi.android.tv.utils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.config.WallConfig;
import com.fongmi.android.tv.bean.Backup;
import com.fongmi.android.tv.bean.BackupScope;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.event.ConfigEvent;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.impl.Callback;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Path;
import com.google.gson.JsonObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public final class AppBackup {

    public static final String PREFIX = "bak-";
    public static final String SUFFIX = ".zip";
    public static final String PARTIAL_SUFFIX = "-partial";
    public static final String KEEP_SUFFIX = "-keep";

    private static final String LEGACY_PREFIX = "webhtv-backup-";

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm", Locale.ROOT);
    private static final String DATA = "backup.json";
    private static final String MANIFEST = "manifest.json";
    private static final String SHARED = "shared-files.zip";
    private static final String LOGIN = "login-state.zip";
    private static final String APP_FILES = "app-files/";
    private static final int BUFFER_SIZE = 128 * 1024;

    private AppBackup() {
    }

    public static String fileName() {
        return fileName(false);
    }

    public static String fileName(boolean partial) {
        return fileName(BackupScope.FULL, partial);
    }

    /**
     * 备份文件名。
     *
     * <p>全局备份沿用原命名（{@code bak-时间戳.zip}，带警告时追加 {@code -partial}）；
     * 「轻量备份」用 {@code -keep} 标记，方便在恢复列表里区分，
     * 也让清理策略把两类备份分开计数。
     */
    public static String fileName(BackupScope scope, boolean partial) {
        String suffix;
        if (scope != null && !scope.isFull()) suffix = KEEP_SUFFIX;
        else suffix = partial ? PARTIAL_SUFFIX : "";
        return PREFIX + LocalDateTime.now().format(STAMP) + suffix + SUFFIX;
    }

    public static boolean isBackup(File file) {
        if (file == null || !file.isFile()) return false;
        String name = file.getName();
        return isBackupZipName(name) || (name.endsWith(".bk.gz") && (name.startsWith("tv-") || name.startsWith("WebHomeTV-")));
    }

    public static boolean isBackupZipName(String name) {
        return hasBackupPrefix(name) && name.endsWith(SUFFIX);
    }

    public static boolean isPartialBackupName(String name) {
        return isBackupZipName(name) && name.endsWith(PARTIAL_SUFFIX + SUFFIX);
    }

    /** 「轻量备份」产生的备份文件名。 */
    public static boolean isKeepBackupName(String name) {
        return isBackupZipName(name) && name.endsWith(KEEP_SUFFIX + SUFFIX);
    }

    public static boolean isBackupManifestName(String name) {
        return hasBackupPrefix(name) && name.endsWith(".json");
    }

    public static String backupSortKey(String name) {
        if (!isBackupZipName(name)) return "";
        int prefixLength = name.startsWith(PREFIX) ? PREFIX.length() : LEGACY_PREFIX.length();
        String key = name.substring(prefixLength, name.length() - SUFFIX.length());
        if (key.endsWith(PARTIAL_SUFFIX)) key = key.substring(0, key.length() - PARTIAL_SUFFIX.length());
        if (key.endsWith(KEEP_SUFFIX)) key = key.substring(0, key.length() - KEEP_SUFFIX.length());
        return key;
    }

    public static int compareBackupNames(String left, String right) {
        int timestamp = backupSortKey(left).compareToIgnoreCase(backupSortKey(right));
        if (timestamp != 0) return timestamp;
        return Integer.compare(backupRank(left), backupRank(right));
    }

    /**
     * 同一时间戳下三种备份的先后：残缺备份 &lt; 局部备份 &lt; 完整备份。
     * 完整备份排最后，局部备份不会被完整备份「顶掉」在列表首屏。
     */
    private static int backupRank(String name) {
        if (isPartialBackupName(name)) return 0;
        if (isKeepBackupName(name)) return 1;
        return 2;
    }

    private static boolean hasBackupPrefix(String name) {
        return name != null && (name.startsWith(PREFIX) || name.startsWith(LEGACY_PREFIX));
    }

    public static File createTemp() throws IOException {
        return createTempResult(null).getFile();
    }

    public static File createTemp(Progress progress) throws IOException {
        return createTempResult(progress).getFile();
    }

    public static CreatedBackup createTempResult(Progress progress) throws IOException {
        File file = File.createTempFile(PREFIX, SUFFIX, Path.cache());
        return new CreatedBackup(file, create(file, progress));
    }

    public static CreateResult create(File target) throws IOException {
        return create(target, null);
    }

    public static CreateResult create(File target, Progress progress) throws IOException {
        return create(target, progress, BackupScope.FULL);
    }

    /**
     * 按备份范围生成备份包。
     *
     * <p>{@link BackupScope#FULL} 走原有流程：数据库 + 共享数据文件 + 登录态 + 应用文件；
     * {@link BackupScope#LIGHT} 在全局备份基础上去掉线路配置缓存、TV/TVBox/TVData 共享缓存与
     * 线路本地包、缓存类偏好、外观与语言设置及应用文件，仅保留站点注入、收藏、播放历史、
     * 剧集播放进度、其余设置与登录态；
     * {@link BackupScope#KEEP_AND_PROGRESS} 为旧版局部备份，仅兼容读取旧档案。
     */
    public static synchronized CreateResult create(File target, Progress progress, BackupScope scope) throws IOException {
        BackupScope effective = scope == null ? BackupScope.FULL : scope;
        boolean full = effective.isFull();
        boolean light = effective.isLight();
        boolean fullData = full || light;
        SyncFiles.Archive shared = null;
        LoginStateSync.Archive login = null;
        try {
            notifyProgress(progress, fullData ? "整理数据库和设置" : "整理收藏和播放进度", 5, 0, 0);
            StringBuilder warning = new StringBuilder();
            Backup backup = light ? Backup.createLight() : (full ? Backup.create(effective) : createKeepAndProgress(warning));
            if (fullData && backup.getConfig().isEmpty()) throw new IOException("没有可备份的接口配置");
            if (!fullData && isEmpty(backup.getKeep()) && isEmpty(backup.getHistory())
                    && isEmpty(backup.getTmdbSeasonProgress()) && backup.getPrefers().isEmpty()) {
                throw new IOException(warning.length() > 0 ? "收藏或播放记录读取失败，无法备份" : "没有可备份的收藏或播放记录");
            }
            int customCspSourceFiles = 0;
            int customCspFiles = 0;
            if (fullData) {
                notifyProgress(progress, "整理共享数据文件", 15, 0, 0);
                try {
                    customCspSourceFiles = SyncFiles.countFiles(SyncFiles.CUSTOM_CSP_PATH);
                    // 轻量备份只带站点注入（用户配置），去掉 TV/TVBox/TVData 共享缓存目录
                    shared = SyncFiles.createArchive(SyncFiles.getPaths(light ? SyncFiles.CUSTOM_CSP_PATH : SyncFiles.DEFAULT_PATHS));
                    customCspFiles = SyncFiles.countArchiveFiles(shared == null ? null : shared.getFile(), SyncFiles.CUSTOM_CSP_PATH);
                    if (customCspFiles < customCspSourceFiles) appendWarning(warning, "站点注入文件未完整写入备份");
                } catch (Throwable e) {
                    if (shared != null) shared.delete();
                    shared = null;
                    appendWarning(warning, "共享数据文件未写入备份");
                    SpiderDebug.log("backup", "shared archive warning error=%s", e.getMessage());
                    SpiderDebug.log("backup", e);
                }
                notifyProgress(progress, "整理登录态和云盘凭据", 30, shared == null ? 0 : shared.getZipSize(), 0);
                try {
                    login = LoginStateSync.createArchive();
                } catch (Throwable e) {
                    login = null;
                    appendWarning(warning, "登录态和云盘凭据未写入备份");
                    SpiderDebug.log("backup", "login archive warning error=%s", e.getMessage());
                }
            }
            String warningText = warning.toString();
            byte[] data = backup.toString().getBytes(StandardCharsets.UTF_8);
            byte[] manifest = manifest(effective, shared, login, customCspSourceFiles, customCspFiles, backup.getWebHomeExtensionPreferenceCount(), backup.getWebHomeExtensionSourceCount(), warningText).getBytes(StandardCharsets.UTF_8);
            long total = data.length + manifest.length;
            if (full && !light) total += appFilesSize(Path.files(), Path.files());
            if (shared != null) total += shared.getFile().length();
            if (login != null) total += login.getFile().length();
            Counter counter = new Counter(total, progress);
            try (ZipOutputStream output = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(Path.create(target)), BUFFER_SIZE))) {
                addBytes(output, DATA, data, counter);
                addBytes(output, MANIFEST, manifest, counter);
                if (shared != null) addFile(output, SHARED, shared.getFile(), counter);
                if (login != null) addFile(output, LOGIN, login.getFile(), counter);
                if (full && !light) addAppFiles(output, Path.files(), Path.files(), counter);
            }
            notifyProgress(progress, warningText.isEmpty() ? "备份完成" : "备份完成，但部分数据未写入", 100, target.length(), target.length());
            SpiderDebug.log("backup", "create complete file=%s size=%d scope=%s warning=%s", target.getAbsolutePath(), target.length(), effective.getKey(), warningText);
            return new CreateResult(warningText);
        } catch (Throwable e) {
            Path.clear(target);
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException(e);
        } finally {
            if (shared != null) shared.delete();
            if (login != null) login.delete();
        }
    }

    /**
     * 旧版局部备份（收藏、播放记录进度与设置参数）的数据采集，仅兼容读取旧档案。
     *
     * <p>任一数据源读取异常只降级为警告（备份继续，缺哪块在完成提示里说明），
     * 不再让整个备份直接失败；三个数据源都失败时由调用方按空数据拒绝备份。
     * 除了收藏与播放进度，这里还会带上设置界面的全部设置参数（排除设备/敏感键），
     * 让局部备份也能把用户偏好一起带走。
     */
    private static Backup createKeepAndProgress(StringBuilder warning) {
        Backup backup = new Backup();
        try {
            backup.setKeep(AppDatabase.get().getKeepDao().findAll());
        } catch (Throwable e) {
            backup.setKeep(new java.util.ArrayList<>());
            appendWarning(warning, "收藏数据未能读取");
            SpiderDebug.log("backup", "keep read warning error=%s", e.getMessage());
            SpiderDebug.log("backup", e);
        }
        try {
            backup.setHistory(AppDatabase.get().getHistoryDao().findAll());
        } catch (Throwable e) {
            backup.setHistory(new java.util.ArrayList<>());
            appendWarning(warning, "播放记录未能读取");
            SpiderDebug.log("backup", "history read warning error=%s", e.getMessage());
            SpiderDebug.log("backup", e);
        }
        try {
            backup.setTmdbSeasonProgress(AppDatabase.get().getTmdbSeasonProgressDao().findAll());
        } catch (Throwable e) {
            backup.setTmdbSeasonProgress(new java.util.ArrayList<>());
            appendWarning(warning, "剧集进度未能读取");
            SpiderDebug.log("backup", "tmdb progress read warning error=%s", e.getMessage());
            SpiderDebug.log("backup", e);
        }
        try {
            backup.setPrefers(Backup.appSettings());
        } catch (Throwable e) {
            backup.setPrefers(new java.util.HashMap<>());
            appendWarning(warning, "软件参数设置未能读取");
            SpiderDebug.log("backup", "settings read warning error=%s", e.getMessage());
            SpiderDebug.log("backup", e);
        }
        return backup;
    }

    private static boolean isEmpty(java.util.List<?> list) {
        return list == null || list.isEmpty();
    }

    public static RestoreResult restore(File source) throws IOException {
        return restore(source, null);
    }

    public static RestoreResult restore(File source, Progress progress) throws IOException {
        long sourceSize = source == null ? 0 : source.length();
        notifyProgress(progress, "读取备份文件", 5, sourceSize, sourceSize);
        if (!isZip(source)) return restoreLegacy(source, progress);
        File shared = null;
        File login = null;
        String json = "";
        String manifestJson = "";
        int appFiles = 0;
        byte[] buffer = new byte[BUFFER_SIZE];
        try {
            try (ZipInputStream input = new ZipInputStream(new BufferedInputStream(new FileInputStream(source), BUFFER_SIZE))) {
                ZipEntry entry;
                while ((entry = input.getNextEntry()) != null) {
                    String name = safe(entry.getName());
                    if (name.isEmpty() || entry.isDirectory()) {
                        input.closeEntry();
                        continue;
                    }
                    if (DATA.equals(name)) {
                        json = new String(readEntry(input, buffer), StandardCharsets.UTF_8);
                    } else if (MANIFEST.equals(name)) {
                        manifestJson = new String(readEntry(input, buffer), StandardCharsets.UTF_8);
                    } else if (SHARED.equals(name)) {
                        shared = extractTemp(input, "webhtv-shared-restore-", buffer);
                    } else if (LOGIN.equals(name)) {
                        login = extractTemp(input, "webhtv-login-restore-", buffer);
                    } else if (name.startsWith(APP_FILES)) {
                        String relative = safe(name.substring(APP_FILES.length()));
                        if (!relative.isEmpty()) {
                            File target = new File(Path.files(), relative).getCanonicalFile();
                            if (inside(Path.files().getCanonicalFile(), target)) {
                                copyEntry(input, target, buffer);
                                appFiles++;
                            }
                        }
                    }
                    input.closeEntry();
                }
            }
            notifyProgress(progress, "校验备份内容", 45, sourceSize, sourceSize);
        } catch (Throwable e) {
            Path.clear(shared);
            Path.clear(login);
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException(e);
        }
        Backup backup = Backup.objectFrom(json);
        try {
            BackupScope scope = readScope(manifestJson);
            boolean full = scope.isFull();
            if (full && backup.getConfig().isEmpty()) throw new IOException("备份缺少接口配置数据");
            if (!full && backup.getKeep().isEmpty() && backup.getHistory().isEmpty()
                    && backup.getTmdbSeasonProgress().isEmpty() && backup.getPrefers().isEmpty()) {
                throw new IOException("备份缺少收藏和播放记录数据");
            }
            StringBuilder restoreWarning = new StringBuilder(full ? validateManifest(manifestJson, shared, backup) : "");
            int sharedFiles = 0;
            int loginFiles = 0;
            if (full) {
                notifyProgress(progress, "恢复共享数据文件", 55, sourceSize, sourceSize);
                try {
                    sharedFiles = shared == null ? 0 : SyncFiles.restoreArchive(shared);
                } catch (Throwable e) {
                    appendWarning(restoreWarning, "共享数据文件未能完整恢复");
                    SpiderDebug.log("backup", "shared restore warning error=%s", e.getMessage());
                }
                notifyProgress(progress, "恢复登录态和云盘凭据", 70, sourceSize, sourceSize);
                try {
                    loginFiles = login == null ? 0 : LoginStateSync.restoreArchive(login);
                } catch (Throwable e) {
                    appendWarning(restoreWarning, "登录态和云盘凭据未能完整恢复");
                    SpiderDebug.log("backup", "login restore warning error=%s", e.getMessage());
                }
            }
            notifyProgress(progress, "恢复数据库和设置", 85, sourceSize, sourceSize);
            backup.restore(scope);
            // 局部备份不动接口配置，重新加载配置只会把用户当前的选择重置一遍。
            if (full) reload();
            if (restoreWarning.length() > 0) restoreWarning.append("，其余可用数据已恢复");
            String warningText = restoreWarning.toString();
            notifyProgress(progress, warningText.isEmpty() ? "恢复完成" : "恢复完成，但部分数据缺失", 100, sourceSize, sourceSize);
            SpiderDebug.log("backup", "restore complete shared=%d login=%d app=%d scope=%s warning=%s", sharedFiles, loginFiles, appFiles, scope.getKey(), warningText);
            return new RestoreResult(sharedFiles, loginFiles, appFiles, false, warningText);
        } finally {
            Path.clear(shared);
            Path.clear(login);
        }
    }

    /**
     * 读取备份清单里的范围字段。
     *
     * <p>旧备份没有该字段，一律按 {@link BackupScope#FULL} 处理，
     * 避免老文件被当成局部备份而只恢复一半数据。
     */
    private static BackupScope readScope(String manifestJson) {
        if (manifestJson == null || manifestJson.isEmpty()) return BackupScope.FULL;
        try {
            JsonObject object = App.gson().fromJson(manifestJson, JsonObject.class);
            return object == null ? BackupScope.FULL : BackupScope.fromKey(string(object, "scope"));
        } catch (Throwable e) {
            SpiderDebug.log("backup", "manifest scope parse warning error=%s", e.getMessage());
            return BackupScope.FULL;
        }
    }

    private static RestoreResult restoreLegacy(File source, Progress progress) throws IOException {
        File restore = Path.cache("restore-legacy");
        try {
            FileUtil.gzipDecompress(source, restore);
            Backup backup = Backup.objectFrom(Path.read(restore));
            if (backup.getConfig().isEmpty()) throw new IOException("旧备份文件无有效配置数据");
            notifyProgress(progress, "恢复旧版数据库和设置", 75, source.length(), source.length());
            backup.restore();
            reload();
            notifyProgress(progress, "恢复完成", 100, source.length(), source.length());
            return new RestoreResult(0, 0, 0, true, "");
        } finally {
            Path.clear(restore);
        }
    }

    private static void reload() {
        VodConfig.get().clear("app-backup").init().load(new Callback());
        LiveConfig.get().clear().init().load();
        WallConfig.get().initPreservingSelection().load();
        ConfigEvent.common();
        RefreshEvent.keep();
        RefreshEvent.history();
        RefreshEvent.home();
        Backup.refreshWebHomeExtensions();
    }

    private static String manifest(BackupScope scope, SyncFiles.Archive shared, LoginStateSync.Archive login, int customCspSourceFiles, int customCspFiles, int webHomeExtensionPrefs, int webHomeExtensionSources, String warning) {
        JsonObject object = new JsonObject();
        object.addProperty("app", "WebHTV");
        object.addProperty("version", 3);
        object.addProperty("scope", (scope == null ? BackupScope.FULL : scope).getKey());
        object.addProperty("createdAt", System.currentTimeMillis());
        object.addProperty("sharedFiles", shared == null ? 0 : shared.getCount());
        object.addProperty("loginStateFiles", login == null ? 0 : login.getCount());
        object.addProperty("customCspSourceFiles", customCspSourceFiles);
        object.addProperty("customCspFiles", customCspFiles);
        object.addProperty("webHomeExtensionPrefs", webHomeExtensionPrefs);
        object.addProperty("webHomeExtensionSources", webHomeExtensionSources);
        object.addProperty("warning", warning == null ? "" : warning);
        return App.gson().toJson(object);
    }

    private static String validateManifest(String text, File shared, Backup backup) {
        if (text == null || text.isEmpty()) return "";
        JsonObject object;
        try {
            object = App.gson().fromJson(text, JsonObject.class);
        } catch (Throwable e) {
            SpiderDebug.log("backup", "manifest parse warning error=%s", e.getMessage());
            return "备份清单损坏";
        }
        if (object == null || integer(object, "version") < 3) return "";
        StringBuilder warning = new StringBuilder(string(object, "warning"));
        int expectedCustomCsp = Math.max(integer(object, "customCspSourceFiles"), integer(object, "customCspFiles"));
        try {
            int actualCustomCsp = SyncFiles.countArchiveFiles(shared, SyncFiles.CUSTOM_CSP_PATH);
            if (actualCustomCsp < expectedCustomCsp) appendWarning(warning, "站点注入文件不完整");
        } catch (Throwable e) {
            appendWarning(warning, "站点注入文件无法校验");
        }
        int expectedWebHomePrefs = integer(object, "webHomeExtensionPrefs");
        if (backup.getWebHomeExtensionPreferenceCount() < expectedWebHomePrefs) appendWarning(warning, "WebHome 扩展配置不完整");
        int expectedWebHomeSources = integer(object, "webHomeExtensionSources");
        if (backup.getWebHomeExtensionSourceCount() < expectedWebHomeSources) appendWarning(warning, "WebHome 扩展源不完整");
        if (warning.length() > 0) SpiderDebug.log("backup", "restore manifest warning=%s", warning);
        return warning.toString();
    }

    private static void appendWarning(StringBuilder builder, String message) {
        if (builder.length() > 0) builder.append("、");
        builder.append(message);
    }

    private static int integer(JsonObject object, String key) {
        try {
            return object.has(key) ? Math.max(0, object.get(key).getAsInt()) : 0;
        } catch (Throwable e) {
            return 0;
        }
    }

    private static String string(JsonObject object, String key) {
        try {
            return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsString() : "";
        } catch (Throwable e) {
            return "";
        }
    }

    private static void addAppFiles(ZipOutputStream output, File root, File file, Counter counter) throws IOException {
        if (file == null || !file.exists() || skipAppFile(root, file)) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) addAppFiles(output, root, child, counter);
            return;
        }
        if (!file.isFile()) return;
        String relative = root.toPath().relativize(file.toPath()).toString().replace(File.separatorChar, '/');
        addFile(output, APP_FILES + relative, file, counter);
    }

    private static long appFilesSize(File root, File file) {
        if (file == null || !file.exists() || skipAppFile(root, file)) return 0;
        if (file.isFile()) return file.length();
        long size = 0;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) size += appFilesSize(root, child);
        return size;
    }

    private static boolean skipAppFile(File root, File file) {
        String relative = root.toPath().relativize(file.toPath()).toString().replace(File.separatorChar, '/');
        if (relative.isEmpty()) return false;
        String first = relative.contains("/") ? relative.substring(0, relative.indexOf('/')) : relative;
        if ("mpv".equals(first)) return "mpv/subfont.ttf".equalsIgnoreCase(relative);
        if (first.startsWith("wallpaper_") && !"wallpaper_cache".equals(first)) return false;
        return true;
    }

    private static void addBytes(ZipOutputStream output, String name, byte[] data, Counter counter) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(System.currentTimeMillis());
        output.putNextEntry(entry);
        output.write(data);
        output.closeEntry();
        counter.add(data.length);
    }

    private static void addFile(ZipOutputStream output, String name, File file, Counter counter) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(file.lastModified());
        output.putNextEntry(entry);
        byte[] buffer = new byte[BUFFER_SIZE];
        try (FileInputStream input = new FileInputStream(file)) {
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
                counter.add(read);
            }
        }
        output.closeEntry();
    }

    private static byte[] readEntry(ZipInputStream input, byte[] buffer) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        int read;
        while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
        return output.toByteArray();
    }

    private static File extractTemp(ZipInputStream input, String prefix, byte[] buffer) throws IOException {
        File file = File.createTempFile(prefix, ".zip", Path.cache());
        try (FileOutputStream output = new FileOutputStream(file)) {
            int read;
            while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
        }
        return file;
    }

    private static void copyEntry(ZipInputStream input, File target, byte[] buffer) throws IOException {
        try (BufferedOutputStream output = new BufferedOutputStream(new FileOutputStream(Path.create(target)), BUFFER_SIZE)) {
            int read;
            while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
        }
    }

    private static boolean isZip(File file) throws IOException {
        if (file == null || !file.isFile() || file.length() < 4) return false;
        try (FileInputStream input = new FileInputStream(file)) {
            return input.read() == 'P' && input.read() == 'K';
        }
    }

    private static String safe(String path) {
        if (path == null) return "";
        String value = path.replace('\\', '/');
        while (value.startsWith("/")) value = value.substring(1);
        if (value.isEmpty() || value.equals("..") || value.contains("../") || value.contains("/..")) return "";
        return value;
    }

    private static boolean inside(File root, File file) throws IOException {
        String base = root.getCanonicalPath();
        String path = file.getCanonicalPath();
        return path.equals(base) || path.startsWith(base + File.separator);
    }

    private static void notifyProgress(Progress progress, String stage, int percent, long bytes, long total) {
        if (progress != null) progress.onProgress(stage, percent, bytes, total);
    }

    public interface Progress {

        void onProgress(String stage, int percent, long bytes, long total);
    }

    public static final class CreatedBackup {

        private final File file;
        private final CreateResult result;

        CreatedBackup(File file, CreateResult result) {
            this.file = file;
            this.result = result;
        }

        public File getFile() {
            return file;
        }

        public CreateResult getResult() {
            return result;
        }

        public boolean hasWarning() {
            return result != null && result.hasWarning();
        }
    }


    public static final class CreateResult {

        public final String warning;

        CreateResult(String warning) {
            this.warning = warning == null ? "" : warning;
        }

        public boolean hasWarning() {
            return !warning.isEmpty();
        }
    }

    private static final class Counter {

        private final long total;
        private final Progress progress;
        private long written;

        private Counter(long total, Progress progress) {
            this.total = total;
            this.progress = progress;
        }

        private void add(long size) {
            written += size;
            int percent = total <= 0 ? 40 : 40 + (int) Math.min(55, written * 55 / total);
            notifyProgress(progress, "写入完整备份", percent, written, total);
        }
    }

    public static final class RestoreResult {

        public final int sharedFiles;
        public final int loginFiles;
        public final int appFiles;
        public final boolean legacy;
        public final String warning;

        private RestoreResult(int sharedFiles, int loginFiles, int appFiles, boolean legacy, String warning) {
            this.sharedFiles = sharedFiles;
            this.loginFiles = loginFiles;
            this.appFiles = appFiles;
            this.legacy = legacy;
            this.warning = warning == null ? "" : warning;
        }

        public int fileCount() {
            return sharedFiles + loginFiles + appFiles;
        }

        public boolean hasWarning() {
            return !warning.isEmpty();
        }
    }
}
