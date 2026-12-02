package com.multisuperplayer.feature.library

import com.multisuperplayer.core.data.browser.BrowserContent
import com.multisuperplayer.core.data.browser.BrowserSourceKind
import com.multisuperplayer.core.data.browser.BrowserTrail
import com.multisuperplayer.core.model.BrowserEntry
import com.multisuperplayer.core.model.text.MspText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「这批内容是不是当前位置的」的判据。
 *
 * 组合层测不了（本模块没有 `compose-ui-test`），所以这条判据连同「错配时用什么顶上」
 * 一起搬到了 [BrowseContentRules]。这里逐条钉住的是**错配必须被认出来**——
 * 一旦认不出来，`DirectoryList` 就会拿旧目录的条目数去夹新目录的滚动位置，
 * 把记忆改坏，而那一步在界面上看起来完全正常（只是「偶尔忘」）。
 */
class BrowseContentRulesTest {

    private val storage = BrowserTrail.root(BrowserSourceKind.FILE_SYSTEM, MspText.Plain("内部存储"), "/sdcard")

    private val movieDir = storage.enter(MspText.Plain("电影"), "/sdcard/Movies")

    private val movieSubDir = movieDir.enter(MspText.Plain("2024"), "/sdcard/Movies/2024")

    private fun ready(vararg refs: String): BrowserContent.Ready = BrowserContent.Ready(
        entries = refs.map { BrowserEntry(ref = it, name = it.substringAfterLast('/'), isDirectory = false) },
        truncated = false,
        hiddenCount = 0,
    )

    // ---- 同时到达的那些帧 ----

    @Test
    fun `位置和内容是同一个目录时照常显示`() {
        val content = ready("/sdcard/Movies/a.mkv")

        assertTrue(BrowseContentRules.mayShow(movieDir, movieDir))
        assertSame(content, BrowseContentRules.contentFor(movieDir, movieDir, content))
    }

    @Test
    fun `停在来源清单时两边都没有目录，照常显示`() {
        // 来源清单那一档 `trail` 就是 null，内容和位置必须同样为 null 才算匹配。
        assertTrue(BrowseContentRules.mayShow(null, null))
        assertSame(BrowserContent.Idle, BrowseContentRules.contentFor(null, null, BrowserContent.Idle))
    }

    // ---- 切目录那一帧（错配） ----

    @Test
    fun `刚点进子目录那一帧不能显示父目录的条目`() {
        // `nav` 已经变成「父/子」，`snapshot` 还是父目录那一份（flatMapLatest 还没跑完）。
        assertFalse(BrowseContentRules.mayShow(movieSubDir, movieDir))
    }

    @Test
    fun `刚从子目录返回那一帧不能显示子目录的条目`() {
        // 反方向同样要拦住：这两帧都会被 `DirectoryList` 当成真事写回滚动位置。
        assertFalse(BrowseContentRules.mayShow(movieDir, movieSubDir))
    }

    @Test
    fun `从来源清单进入第一层时，清单那一档的内容不能顶上去`() {
        assertFalse(BrowseContentRules.mayShow(storage, null))
        assertFalse(BrowseContentRules.mayShow(null, storage))
    }

    @Test
    fun `错配时换成转圈，而不是把旧内容兜出去`() {
        val stale = ready("/sdcard/a.mkv", "/sdcard/b.mkv")

        // 关键：返回的是 `Loading` 这个占位**本身**，不是「就地凑一个能看的」。
        // 旧内容一旦被显示，界面就会把旧条目数当成这个目录的真实规模。
        assertSame(BrowserContent.Loading, BrowseContentRules.contentFor(movieSubDir, movieDir, stale))
        assertNotEquals(stale, BrowseContentRules.contentFor(movieSubDir, movieDir, stale))
    }

    // ---- 判定用的到底是什么 ----

    @Test
    fun `同一个目录从不同层级走到时算同一份内容`() {
        // 「Download/电影」与从收藏夹直达「电影」：面包屑不同，内容相同。
        val direct = BrowserTrail.root(BrowserSourceKind.FILE_SYSTEM, MspText.Plain("电影"), "/sdcard/Movies")

        // 先确认这两个 trail 真的不相等，否则这个用例什么都没证明。
        assertNotEquals(movieDir, direct)
        assertTrue(BrowseContentRules.mayShow(movieDir, direct))
    }

    @Test
    fun `目录名改了不影响判定，只认 ref`() {
        // 卷名（`1234-5678`）与目录名都是可变的展示文本；拿 label 当判据会导致
        // 「改个名字（或换个翻译）之后滚动位置就失效」。同一层、同一 ref，只是 label 不同。
        val renamed = movieDir.copy(
            crumbs = listOf(movieDir.current.copy(label = MspText.Plain("电影（新）"))),
        )

        assertNotEquals(movieDir, renamed)
        assertTrue(BrowseContentRules.mayShow(movieDir, renamed))
    }

    @Test
    fun `只差一层也必须重新加载`() {
        // `Download` 与 `Download/电影` 是两个不同的目录；宽松比较（比如比前缀）
        // 会把父目录的内容当成子目录的，等于没修。
        assertFalse(BrowseContentRules.mayShow(movieSubDir, movieDir))
        assertFalse(BrowseContentRules.mayShow(movieDir, storage))
    }

    // ---- 与滚动记忆的接缝 ----

    @Test
    fun `错配的那一帧不会让父目录的滚动位置被子目录的条目数夹掉`() {
        // 复现用户报的那条路径：父目录停在 30 行、子目录 8 项。
        val memory = BrowserScrollMemory()
        memory.remember("/sdcard/Movies", BrowseScrollPosition(index = 30, offset = 0))

        // 修复前：界面把「/sdcard/Movies + 子目录的 8 项」交给列表并把夹取结果写回去，
        // 父目录的记录就被永久改成 5。修复后这一帧是 Loading，根本走不到列表。
        val childEntries = ready(*Array(8) { "/sdcard/Movies/2024/$it.mkv" })
        assertFalse(BrowseContentRules.mayShow(movieDir, movieSubDir))
        assertSame(BrowserContent.Loading, BrowseContentRules.contentFor(movieDir, movieSubDir, childEntries))

        // 记录还是原来的 30，回来时能正常恢复。
        assertEquals(BrowseScrollPosition(30, 0), memory.recall("/sdcard/Movies"))
    }
}
