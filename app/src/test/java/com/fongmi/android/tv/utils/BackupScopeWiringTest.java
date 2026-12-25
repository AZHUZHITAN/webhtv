package com.fongmi.android.tv.utils;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertTrue;

/**
 * 备份范围（全局备份 / 轻量备份）的接线契约。
 *
 * <p>点击「备份」必须能走到范围选择，选完的 scope 必须一路带到打包与恢复，
 * 中途任何一段漏掉都会退化成「永远只有全局备份」。
 */
public class BackupScopeWiringTest {

    @Test
    public void clickOnBackupOpensTheScopeDialog() throws Exception {
        String leanback = read(source("leanback", "java", "com", "fongmi", "android", "tv", "ui", "activity", "SettingActivity.java"));
        assertTrue(leanback.contains("mBinding.backup.setOnClickListener(this::onBackup)"));
        assertTrue(leanback.contains("private void showBackupScope()"));
        assertTrue(leanback.contains("BackupScopeDialog.show(this, this::runBackup)"));

        String mobile = read(source("mobile", "java", "com", "fongmi", "android", "tv", "ui", "fragment", "SettingFragment.java"));
        assertTrue(mobile.contains("mBinding.backup.setOnClickListener(this::onBackup)"));
        assertTrue(mobile.contains("private void showBackupScope()"));
        assertTrue(mobile.contains("BackupScopeDialog.show(requireActivity(), this::runBackup)"));
    }

    @Test
    public void theChosenScopeReachesTheBackupCall() throws Exception {
        String leanback = read(source("leanback", "java", "com", "fongmi", "android", "tv", "ui", "activity", "SettingActivity.java"));
        assertTrue(leanback.contains("}, progress::update, scope);"));

        String mobile = read(source("mobile", "java", "com", "fongmi", "android", "tv", "ui", "fragment", "SettingFragment.java"));
        assertTrue(mobile.contains("}, progress::update, scope);"));
    }

    @Test
    public void scopeTravelsIntoTheArchiveAndDrivesTheRestore() throws Exception {
        String backup = read(source("main", "java", "com", "fongmi", "android", "tv", "utils", "AppBackup.java"));
        assertTrue(backup.contains("create(File target, Progress progress, BackupScope scope)"));
        assertTrue(backup.contains("object.addProperty(\"scope\""));
        assertTrue(backup.contains("BackupScope scope = readScope(manifestJson)"));
        assertTrue(backup.contains("backup.restore(scope)"));

        String database = read(source("main", "java", "com", "fongmi", "android", "tv", "db", "AppDatabase.java"));
        assertTrue(database.contains("AppBackup.create(temporary, progress, effective)"));
        assertTrue(database.contains("AppBackup.fileName(effective, result.hasWarning())"));
        assertTrue(database.contains("isKeepBackupName"));
    }

    @Test
    public void keepScopeCarriesAppSettingsButNotDeviceConfig() throws Exception {
        String bean = read(source("main", "java", "com", "fongmi", "android", "tv", "bean", "Backup.java"));
        // 局部备份导出收藏、播放进度与软件参数设置；仍不导出接口配置、站点与登录态。
        String create = method(bean, "public static Backup create(BackupScope scope)", "public static Backup create(SyncOptions options)");
        assertTrue(create.contains("setKeep("));
        assertTrue(create.contains("setHistory("));
        assertTrue(create.contains("setPrefers("));
        assertTrue(create.contains("appSettings("));
        assertTrue(!create.contains("setSite("));
        assertTrue(!create.contains("setConfig("));

        String restore = method(bean, "private void restoreKeepAndProgress()", "public void restore(boolean preserveMissingWebHomePrefs)");
        assertTrue(restore.contains(".config(false)"));
        assertTrue(restore.contains(".keep(true)"));
        assertTrue(restore.contains(".history(true)"));
        assertTrue(restore.contains("restore(options, false)"));
        // 设置走窄通道写回，不通过 SyncOptions 的 settings 开关（那会把站点名与云端账号一起带回来）。
        assertTrue(restore.contains("appSettingsOnly("));
    }

    @Test
    public void appSettingsSnapshotCoversAllSettingsExceptDeviceData() throws Exception {
        String bean = read(source("main", "java", "com", "fongmi", "android", "tv", "bean", "Backup.java"));
        String settings = method(bean, "public static Map<String, Object> appSettings()", "static boolean isAppSetting(String key)");
        assertTrue(settings.contains("isAppSetting("));
        assertTrue(!settings.contains("site_names"));
        String predicate = method(bean, "static boolean isAppSetting(String key)", "public static Backup create(SyncOptions options)");
        // 设置界面全部参数默认纳入，仅排除站点配置、云端账号、登录态与配对凭据等。
        assertTrue(predicate.contains("return true;"));
        assertTrue(predicate.contains("NON_APP_SETTING_KEYS.contains(key)"));
        assertTrue(predicate.contains("login_state_"));
        assertTrue(predicate.contains("remote_trust_"));
        assertTrue(predicate.contains("isWebHomeExtensionPref(key)"));
        String zh = read(source("main", "res", "values-zh-rCN", "strings.xml"));
        assertTrue(zh.contains("<string name=\"backup_scope_keep\">轻量备份</string>"));
    }

    @Test
    public void bothScopesCarryFavoritesHistoryAndEpisodeProgress() throws Exception {
        String bean = read(source("main", "java", "com", "fongmi", "android", "tv", "bean", "Backup.java"));
        String full = method(bean, "public static Backup create()", "public static Backup create(BackupScope scope)");
        assertTrue(full.contains("setKeep("));
        assertTrue(full.contains("setHistory("));
        assertTrue(full.contains("setTmdbSeasonProgress("));
        String light = method(bean, "public static Backup createLight()", "static boolean isLightExcludedPref(String key)");
        assertTrue(light.contains("Backup backup = create();"));
        assertTrue(light.contains("setJson(null)"));
        assertTrue(light.contains("isLightExcludedPref("));
        assertTrue(!light.contains("setKeep(null)"));
        assertTrue(!light.contains("setHistory(null)"));
        String restore = method(bean, "public void restore(boolean preserveMissingWebHomePrefs)", "public void restore(SyncOptions options, boolean force)");
        assertTrue(restore.contains("getKeepDao().insertOrUpdate(getKeep())"));
        assertTrue(restore.contains("getHistoryDao().insertOrUpdate(getHistory())"));
        assertTrue(restore.contains("restoreTmdbSeasonProgress("));
    }

    @Test
    public void lightBackupDropsCachesLocalPackagesAndAppearanceLanguage() throws Exception {
        String dialog = read(source("main", "java", "com", "fongmi", "android", "tv", "ui", "dialog", "BackupScopeDialog.java"));
        assertTrue(dialog.contains("BackupScope.LIGHT"));
        String bean = read(source("main", "java", "com", "fongmi", "android", "tv", "bean", "Backup.java"));
        String excluded = method(bean, "static boolean isLightExcludedPref(String key)", "public static Backup create(SyncOptions options)");
        assertTrue(excluded.contains("isCachePref(key)"));
        assertTrue(excluded.contains("isAppearancePref(key)"));
        String appearance = method(bean, "private static final Set<String> APPEARANCE_PREFS = Set.of(", ");");
        assertTrue(appearance.contains("\"language\""));
        assertTrue(appearance.contains("\"ui_scale\""));
        assertTrue(appearance.contains("\"theme_mode\""));
        assertTrue(appearance.contains("\"wall\""));
        String appBackup = read(source("main", "java", "com", "fongmi", "android", "tv", "utils", "AppBackup.java"));
        assertTrue(appBackup.contains("Backup.createLight()"));
        assertTrue(appBackup.contains("if (full && !light) addAppFiles("));
        assertTrue(appBackup.contains("light ? SyncFiles.CUSTOM_CSP_PATH : SyncFiles.DEFAULT_PATHS"));
    }

    @Test
    public void partialBackupAcceptsSettingsOnlyPayloads() throws Exception {
        String backup = read(source("main", "java", "com", "fongmi", "android", "tv", "utils", "AppBackup.java"));
        // 局部备份的可用性判定必须把设置算进去：只有设置、没有收藏时也要能备份与恢复。
        assertTrue(backup.contains("backup.getPrefers().isEmpty()"));
        String collect = method(backup, "private static Backup createKeepAndProgress(StringBuilder warning)", "private static boolean isEmpty(");
        assertTrue(collect.contains("backup.setPrefers(Backup.appSettings())"));
    }

    @Test
    public void bothSettingScreensShowTheScopeHint() throws Exception {
        assertTrue(read(source("leanback", "res", "layout", "activity_setting.xml")).contains("@string/setting_backup_hint"));
        assertTrue(read(source("mobile", "res", "layout", "fragment_setting.xml")).contains("@string/setting_backup_hint"));
    }

    private static String method(String source, String start, String end) {
        int from = source.indexOf(start);
        int to = source.indexOf(end, from);
        assertTrue("Missing method: " + start, from >= 0);
        assertTrue("Missing method boundary: " + end, to > from);
        return source.substring(from, to);
    }

    private static String read(Path path) throws Exception {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    private static Path source(String... parts) {
        Path path = Path.of("src");
        for (String part : parts) path = path.resolve(part);
        if (Files.exists(path)) return path;
        path = Path.of("app", "src");
        for (String part : parts) path = path.resolve(part);
        return path;
    }
}
