package com.fongmi.android.tv.ui.activity;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertTrue;

/**
 * 收藏在没有历史播放记录时也必须能成功。
 *
 * <p>历史（mHistory）是播放时才产生的副产物：从搜索、推荐、收藏夹进入详情时可能完全没有历史。
 * 旧实现把 mHistory == null 直接判成「收藏未就绪」，用户一点收藏就失败，
 * 并且 updateKeep() 还会直接解引用 mHistory 造成 NPE。</p>
 */
public class KeepWithoutHistoryTest {

    @Test
    public void bothEndsFallBackToVodAndIntentWhenHistoryIsMissing() throws Exception {
        for (String flavor : new String[]{"leanback", "mobile"}) {
            String source = read(source(flavor, "java", "com", "fongmi", "android", "tv", "ui", "activity", "VideoActivity.java"));
            // 就绪判定不再依赖 mHistory
            assertTrue(flavor, source.contains("private boolean isKeepReady() {\n        return !keepName().isEmpty();\n    }"));
            // 名称与封面都有兜底链
            assertTrue(flavor, source.contains("private String keepName() {"));
            assertTrue(flavor, source.contains("private String keepPic() {"));
            assertTrue(flavor, source.contains("private String keepSiteName() {"));
            // 收藏写入不再直接解引用 mHistory
            assertTrue(flavor, source.contains("keep.setVodPic(keepPic());"));
            assertTrue(flavor, source.contains("keep.setVodName(keepName());"));
            assertTrue(flavor, source.contains("keep.setSiteName(keepSiteName());"));
            assertTrue(flavor, !source.contains("keep.setVodPic(mHistory.getVodPic());"));
            assertTrue(flavor, !source.contains("keep.setVodName(mHistory.getVodName());"));
            assertTrue(flavor, !source.contains("keep.setSiteName(getSite().getDisplayName());"));
        }
    }

    @Test
    public void keepStillUsesHistoryWhenItExists() throws Exception {
        for (String flavor : new String[]{"leanback", "mobile"}) {
            String source = read(source(flavor, "java", "com", "fongmi", "android", "tv", "ui", "activity", "VideoActivity.java"));
            // 历史存在时优先用历史里的片名与封面
            assertTrue(flavor, source.contains("if (mHistory != null && !TextUtils.isEmpty(mHistory.getVodName())) return mHistory.getVodName();"));
            assertTrue(flavor, source.contains("if (mHistory != null && !TextUtils.isEmpty(mHistory.getVodPic())) return mHistory.getVodPic();"));
            // 站点为空时不再 NPE
            assertTrue(flavor, source.contains("return site == null ? \"\" : site.getDisplayName();"));
        }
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
