package com.fongmi.android.tv.utils;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertTrue;

/**
 * 备份范围（全局备份 / 仅备份收藏和播放记录进度）的接线契约。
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
    public void keepScopeNeverTouchesSettingsOrPlaybackPreferences() throws Exception {
        String bean = read(source("main", "java", "com", "fongmi", "android", "tv", "bean", "Backup.java"));
        // 局部备份只导出收藏与播放进度，不导出任何 pref；恢复也不写回 pref。
        String create = method(bean, "public static Backup create(BackupScope scope)", "public static Backup create(SyncOptions options)");
        assertTrue(create.contains("setKeep("));
        assertTrue(create.contains("setHistory("));
        assertTrue(!create.contains("setPrefers("));

        String restore = method(bean, "private void restoreKeepAndProgress()", "public void restore(boolean preserveMissingWebHomePrefs)");
        assertTrue(restore.contains(".config(false)"));
        assertTrue(restore.contains(".settings(false)"));
        assertTrue(restore.contains(".keep(true)"));
        assertTrue(restore.contains(".history(true)"));
        assertTrue(restore.contains("restore(options, false)"));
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
