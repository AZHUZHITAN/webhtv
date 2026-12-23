package com.fongmi.android.tv.ui.dialog;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertTrue;

/**
 * 电视版快搜弹窗契约。
 *
 * <p>用户实测：机顶盒上「剧集播放列表详情」点搜索搜不到东西，长标题尤其搜不出，短标题可以；
 * 手机上同一个站源同样的片名却能搜到。用户要求电视端补上手机版的输入框，
 * 允许在弹窗里改关键词重搜。
 *
 * <p>根因有两层：
 * <ol>
 *   <li>过滤过严 —— 详情页/播放页用 {@code name.contains(keyword)} 严格比较，
 *       站源返回的剧名常插空格、加括号后缀，长标题因此被整批误杀；</li>
 *   <li>电视版弹窗只有 status/loading/recycler，没有输入框，用户没法自己改词重搜，
 *       两版 API 也不对称（TV 版缺 title/keyword/searchListener/clear）。</li>
 * </ol>
 *
 * <p>这里钉住两件事：电视版弹窗必须具备与手机版同名同签名的 API（main 源集靠反射调用），
 * 以及输入框必须真实存在于布局里（否则方法在、界面没有，用户依旧无法改词）。
 */
public class TvQuickSearchDialogContractTest {

    private static final String DIALOG = "app/src/leanback/java/com/fongmi/android/tv/ui/dialog/QuickSearchDialog.java";
    private static final String LAYOUT = "app/src/leanback/res/layout/dialog_quick_search.xml";

    @Test
    public void tvQuickSearchDialogKeepsMobileCompatibleApi() throws Exception {
        String source = read(DIALOG);

        assertTrue("TV QuickSearchDialog must keep title(String) for inline search reflection",
                source.contains("public QuickSearchDialog title(String title)"));
        assertTrue("TV QuickSearchDialog must keep keyword(String) for inline search reflection",
                source.contains("public QuickSearchDialog keyword(String keyword)"));
        assertTrue("TV QuickSearchDialog must keep searchListener(OnSearchListener) for inline search reflection",
                source.contains("public QuickSearchDialog searchListener(OnSearchListener listener)"));
        assertTrue("TV QuickSearchDialog must expose the nested OnSearchListener callback type",
                source.contains("public interface OnSearchListener"));
        assertTrue("TV QuickSearchDialog must keep clear() so a new keyword can re-search in place",
                source.contains("public void clear()"));
        assertTrue("TV QuickSearchDialog must keep create() for inline search reflection",
                source.contains("public static QuickSearchDialog create()"));
        assertTrue("TV QuickSearchDialog must keep listener(QuickAdapter.OnClickListener) for inline search reflection",
                source.contains("public QuickSearchDialog listener(QuickAdapter.OnClickListener listener)"));
        assertTrue("TV QuickSearchDialog must keep items(List<Vod>) for inline search reflection",
                source.contains("public QuickSearchDialog items(List<Vod> items)"));
        assertTrue("TV QuickSearchDialog must keep addAll(List<Vod>) for incremental inline search results",
                source.contains("public void addAll(List<Vod> items)"));
        assertTrue("TV QuickSearchDialog must keep show(FragmentActivity) for inline search reflection",
                source.contains("public void show(FragmentActivity activity)"));
    }

    @Test
    public void tvQuickSearchDialogWiresKeywordSubmit() throws Exception {
        String source = read(DIALOG);

        assertTrue("TV QuickSearchDialog must bind the search button",
                source.contains("binding.search.setOnClickListener(view -> submitSearch())"));
        assertTrue("TV QuickSearchDialog must handle the keyboard search action",
                source.contains("EditorInfo.IME_ACTION_SEARCH"));
        assertTrue("TV QuickSearchDialog must notify the listener with the edited keyword",
                source.contains("searchListener.onSearch(value)"));
    }

    @Test
    public void tvQuickSearchLayoutHasEditableKeywordInput() throws Exception {
        String layout = read(LAYOUT);

        assertTrue("TV quick search layout must expose an editable keyword field",
                layout.contains("android:id=\"@+id/keyword\"")
                        && layout.contains("android:inputType=\"text\""));
        assertTrue("TV quick search layout must expose a title showing the current keyword",
                layout.contains("android:id=\"@+id/title\""));
        assertTrue("TV quick search layout must expose a search button",
                layout.contains("android:id=\"@+id/search\""));
    }

    @Test
    public void tvVideoActivityUsesGlobalSimilarityForQuickSearchResults() throws Exception {
        String source = read("app/src/leanback/java/com/fongmi/android/tv/ui/activity/VideoActivity.java");

        assertTrue("TV quick search must reuse the global search-page similarity instead of strict contains",
                source.contains("SearchResultFilter.matchesLoose(keyword, item.getName(), Setting.getSearchSimilarity())"));
        assertTrue("TV quick search dialog must let the user edit the keyword",
                source.contains(".searchListener(this::onQuickSearchKeyword)"));
        assertTrue("TV quick search dialog must be seeded with the current keyword",
                source.contains(".keyword(keyword)"));
    }

    private String read(String path) throws Exception {
        Path file = Path.of(path);
        if (!Files.isRegularFile(file)) file = Path.of("..").resolve(path);
        return Files.readString(file, StandardCharsets.UTF_8);
    }
}
