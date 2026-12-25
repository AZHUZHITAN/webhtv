package com.fongmi.android.tv.update;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertTrue;

/**
 * 电视端安装完成后应退出到电视桌面，而不是回到软件主页。
 *
 * <p>电视端走 ACTION_VIEW 拉起系统安装器（与上游 Silent1566/webhtv 一致），
 * 装完点确定后系统会杀掉被替换的进程并把任务栈拉回来；
 * 这里用「安装前版本号 → 安装后版本号」判断更新是否真的装上，装上就退回后台。</p>
 */
public class UpdateStateTest {

    @Test
    public void installMarksTheCurrentVersionBeforeHandingOverToTheInstaller() throws Exception {
        String installer = read(source("main", "java", "com", "fongmi", "android", "tv", "update", "ApkInstaller.java"));
        assertTrue(installer.contains("UpdateState.markPending(context);"));
        // 成功后退出到桌面，且不弹额外提示
        assertTrue(installer.contains("UpdateState.exitToDesktop(App.activity());"));
        assertTrue(!installer.contains("update_install_success"));
    }

    @Test
    public void tvInstallLeavesTheAppInBackgroundSoTheInstallerClosesOntoTheDesktop() throws Exception {
        String installer = read(source("main", "java", "com", "fongmi", "android", "tv", "update", "ApkInstaller.java"));
        // 电视端拉起系统安装器后立刻退到后台：装完点确定落在桌面，而不是软件主页。
        assertTrue(installer.contains("FileUtil.openFile(file);"));
        assertTrue(installer.contains("UpdateState.exitToDesktop(App.activity())"));
    }

    @Test
    public void foregroundCallbackExitsToDesktopOnBothEnds() throws Exception {
        String state = read(source("main", "java", "com", "fongmi", "android", "tv", "update", "UpdateState.java"));
        assertTrue(state.contains("exitToDesktop(activity);"));
        // 退出到桌面：优先把任务移到后台，失败再拉起 HOME
        assertTrue(state.contains("activity.moveTaskToBack(true);"));
        assertTrue(state.contains("Intent.CATEGORY_HOME"));

        String app = read(source("main", "java", "com", "fongmi", "android", "tv", "App.java"));
        assertTrue(app.contains("UpdateState.onAppForeground(this, activity);"));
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
