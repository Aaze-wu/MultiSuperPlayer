package com.multisuperplayer.core.data.browser

import com.multisuperplayer.core.model.BrowserEntry
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 递归搜索的走查与匹配口径。
 *
 * 这个功能是典型的「错了也看不出来」：关键词没命中、路径没带上、隐藏文件漏进来，
 * 界面上的画面都只是「一列结果」或「一行没有找到」。所以这里刻意把两件事分开测：
 *
 * - **匹配口径**（[BrowserSearchRules]）用纯值对比，一条断言对一条规则；
 * - **走查过程**（[searchTree]）用一棵**假的**目录树，因为它要验证的是
 *   「谁被展开了、谁被跳过、什么时候发快照、什么时候算截断」——
 *   这些在真实目录树上要么造不出来（读不到的子树），要么造出来要上百个文件。
 *
 * 最后有一条用**真实临时目录树**跑的用例：假的 `DirectorySource` 不会骗人，
 * 但它也没验证过「真的 `FileSystemSource` 能不能这么用」，那是另一件事。
 */
class BrowserSearchTest {

    @get:Rule
    val folder = TemporaryFolder()

    // ---------------------------------------------------------------- 匹配口径

    @Test
    fun `查询词去首尾空格`() {
        assertEquals("电影", BrowserSearchRules.normalize("  电影 "))
        assertEquals("", BrowserSearchRules.normalize("   "))
    }

    @Test
    fun `空查询词不算命中`() {
        // 空查询词的含义是「还没开始搜」。当成「全部命中」的话，用户点开搜索还没打字
        // 就会被灌一屏结果，而他真正想要的是「先看到这里有什么」。
        assertFalse(BrowserSearchRules.matches(name = "电影.mp4", parentPath = "", needle = ""))
        assertFalse(BrowserSearchRules.matches(name = "", parentPath = "", needle = ""))
    }

    @Test
    fun `文件名不区分大小写命中`() {
        assertTrue(BrowserSearchRules.matches(name = "Interstellar.mkv", parentPath = "", needle = "interSTELLAR"))
    }

    @Test
    fun `上级文件夹名也能命中`() {
        assertTrue(BrowserSearchRules.matches(name = "01.mp4", parentPath = "Movies/Interstellar", needle = "interstellar"))
    }

    @Test
    fun `路径拼接不会出现开头的斜杠`() {
        assertEquals("Movies", BrowserSearchRules.childPath("", "Movies"))
        assertEquals("Movies/2024", BrowserSearchRules.childPath("Movies", "2024"))
    }

    @Test
    fun `同一层按名字排序且不区分大小写`() {
        val ordered = BrowserSearchRules.order(
            listOf(
                BrowserEntry(ref = "b", name = "b.mp4", isDirectory = false),
                BrowserEntry(ref = "A", name = "A.mp4", isDirectory = false),
                BrowserEntry(ref = "c", name = "C.mp4", isDirectory = false),
            ),
        ).map { it.name }

        assertEquals(listOf("A.mp4", "b.mp4", "C.mp4"), ordered)
    }

    // ---------------------------------------------------------------- 走查过程

    @Test
    fun `空关键词只发一份空快照且一个目录都不走`() = runBlocking {
        val source = FakeSource().apply { dir("root") }
        val results = searchTree(source, "root", "   ", showHidden = true).toList()

        // 一份就够了：界面上「还没开始搜」和「搜完了没结果」是两种状态，
        // 所以即便没搜也必须给出一个 finished 的快照。
        assertEquals(1, results.size)
        assertTrue(results.single().finished)
        assertTrue(results.single().hits.isEmpty())
        assertEquals(0, results.single().visitedDirectories)
        assertEquals(0, source.listCalls)
    }

    @Test
    fun `子目录里的文件带相对路径命中`() = runBlocking {
        val source = FakeSource()
        source.dir("root", dir("root", "Movies"))
        source.dir("root/Movies", dir("root/Movies", "2024"), file("root/Movies", "readme.txt"))
        source.dir("root/Movies/2024", file("root/Movies/2024", "01.mp4"))

        val final = searchTree(source, "root", "01", showHidden = true).toList().last()

        assertTrue(final.finished)
        assertEquals(listOf("Movies/2024"), final.hits.map { it.parentPath })
        assertEquals("01.mp4", final.hits.single().entry.name)
    }

    @Test
    fun `命中深层文件时带上从起点到它上级的每一级目录`() = runBlocking {
        val source = FakeSource()
        source.dir("root", dir("root", "Movies"))
        source.dir("root/Movies", dir("root/Movies", "2024"), dir("root/Movies", "Extra"))
        source.dir("root/Movies/2024", file("root/Movies/2024", "Interstellar.mp4"))
        source.dir("root/Movies/Extra")

        val final = searchTree(source, "root", "interstellar", showHidden = true).toList().last()

        // 点搜索结果要能跳过去，而 SAF 的 document ref 与显示名之间没有可逆关系，
        // 光靠 `parentPath` 那串文字反推不出任何一级的 ref。所以每一级都得在
        // 走目录树时顺手记下来——零成本，也不可能出现「跳不过去」的情况。
        assertEquals(
            listOf("root/Movies", "root/Movies/2024"),
            final.hits.single().ancestors.map { it.ref },
        )
    }

    @Test
    fun `起点自己那一层的命中没有上级目录`() = runBlocking {
        val source = FakeSource()
        source.dir("root", file("root", "Interstellar.mp4"))

        val final = searchTree(source, "root", "interstellar", showHidden = true).toList().last()

        // 空列表表示「就在起点这一层」：跳过去只需要列出起点，不要凭空多一级。
        assertTrue(final.hits.single().ancestors.isEmpty())
    }

    @Test
    fun `命中文件夹本身时相对路径是它的上级`() = runBlocking {
        val source = FakeSource()
        source.add("root", dir("root", "Movies"))
        source.dir("root/Movies")

        val final = searchTree(source, "root", "Movies", showHidden = true).toList().last()

        // 起点自己那一层是空串——显示成 `/` 或 `root/` 都会让用户以为
        // 那是一个叫 root 的文件夹。
        assertEquals(listOf(""), final.hits.map { it.parentPath })
        assertEquals("Movies", final.hits.single().entry.name)
    }

    @Test
    fun `命中文件夹名时它里面的文件也会命中`() = runBlocking {
        val source = FakeSource()
        source.add("root", dir("root", "Interstellar"))
        source.dir("root/Interstellar", file("root/Interstellar", "a.mp4"))

        val final = searchTree(source, "root", "interstellar", showHidden = true).toList().last()

        // 「搜 Interstellar 却拉不到片子」比「多拉了两行」难受得多，
        // 所以上级文件夹名命中时，它里面的条目也算命中。这条口径故意钉住。
        assertEquals(
            setOf("Interstellar" to "", "a.mp4" to "Interstellar"),
            final.hits.map { it.entry.name to it.parentPath }.toSet(),
        )
    }

    @Test
    fun `读不到的子树跳过但不中断整次搜索`() = runBlocking {
        val source = FakeSource()
        // 「Broken」不在 map 里 ⇒ FakeSource 回 Unreadable。
        source.dir("root", dir("root", "Broken"), dir("root", "Good"))
        source.dir("root/Good", file("root/Good", "target.mp4"))

        val final = searchTree(source, "root", "target", showHidden = true).toList().last()

        assertTrue(final.finished)
        assertEquals(1, final.hits.size)
        // 没走到的子树不算「截断」：那是权限/删除之类的正常情况，
        // 说成「结果被截断」会让用户以为再多等等就能看到更多。
        assertFalse(final.truncated)
    }

    @Test
    fun `隐藏项默认跳过打开后命中`() = runBlocking {
        val source = FakeSource()
        source.dir("root", file("root", ".hidden.mp4"))

        val skipped = searchTree(source, "root", "hidden", showHidden = false).toList().last()
        val included = searchTree(source, "root", "hidden", showHidden = true).toList().last()

        assertTrue(skipped.hits.isEmpty())
        assertEquals(1, included.hits.size)
    }

    @Test
    fun `同一个 ref 被两条路径指到时只展开一次`() = runBlocking {
        val source = FakeSource()
        // 两个不同名字的条目指向同一个 ref：SAF provider 允许这样挂，
        // 不走 visitedRefs 的话这棵树会在这里无限展开（或者重复走一遍整棵子树）。
        source.dir(
            "root",
            BrowserEntry(ref = "shared", name = "A", isDirectory = true),
            BrowserEntry(ref = "shared", name = "B", isDirectory = true),
        )
        source.dir("shared", file("shared", "inner.txt"))

        val final = searchTree(source, "root", "zzz", showHidden = true).toList().last()

        assertTrue(final.finished)
        // root + shared 两个，而不是 root + A + B 三个。
        assertEquals(2, final.visitedDirectories)
    }

    @Test
    fun `超过命中上限时标记截断但保留已找到的结果`() = runBlocking {
        val source = FakeSource()
        val many = (1..(MAX_SEARCH_RESULTS + 100)).map { file("root", "hit$it.mp4") }
        source.dir("root", *many.toTypedArray())

        val final = searchTree(source, "root", "hit", showHidden = true).toList().last()

        assertEquals(MAX_SEARCH_RESULTS, final.hits.size)
        assertTrue(final.truncated)
        // 截断的搜索结果仍然是「已完成」：它不会再变多了，界面不能一直转圈。
        assertTrue(final.finished)
    }

    @Test
    fun `目录层数到顶时标记截断`() = runBlocking {
        val source = FakeSource()
        // root → d1 → … → d{MAX_SEARCH_DEPTH + 1}：第 MAX_SEARCH_DEPTH + 1 层
        // 的子目录不再被展开（那正是深度上限要防的病态嵌套/环）。
        var parent = "root"
        for (level in 1..(MAX_SEARCH_DEPTH + 1)) {
            val name = "d$level"
            source.add(parent, dir(parent, name))
            parent = "$parent/$name"
        }
        source.add(parent, file(parent, "deep.mp4"))

        val final = searchTree(source, "root", "deep", showHidden = true).toList().last()

        // 那个文件就在没被展开的那一层，所以既没命中、也要标截断：
        // 不标的话界面上就是「没有找到」，而实际上只是没走完。
        assertTrue(final.hits.isEmpty())
        assertTrue(final.truncated)
    }

    @Test
    fun `搜索途中会发出未完成的进度快照`() = runBlocking {
        val source = FakeSource()
        val children = (1..SEARCH_PROGRESS_EVERY).map { dir("root", "d$it") }
        source.dir("root", *children.toTypedArray())
        children.forEach { source.dir(it.ref) }

        val results = searchTree(source, "root", "zzz", showHidden = true).toList()

        // 界面靠 finished=false 的那几份画「已搜索 N 个文件夹…」。
        // 一份都不发的话，整棵树走完之前屏幕上是一片空白。
        assertTrue(results.size >= 2)
        assertFalse(results.first().finished)
        assertTrue(results.last().finished)
        assertTrue(results.last().visitedDirectories >= SEARCH_PROGRESS_EVERY)
    }

    // ---------------------------------------------------------------- 真实目录树

    @Test
    fun `真实目录树上跨文件夹搜到同名文件`() = runBlocking {
        val root = folder.newFolder("lib")
        File(root, "Movies/2024").mkdirs()
        File(root, "Movies/2024/Interstellar.mkv").writeText("x")
        File(root, "Music").mkdirs()
        File(root, "Music/interstellar-theme.flac").writeText("x")

        val results = searchTree(
            source = FileSystemSource { true },
            rootRef = root.absolutePath,
            query = "interstellar",
            showHidden = true,
        ).toList()

        val final = results.last()
        assertTrue(final.finished)
        // 两个不同文件夹里的同名主题：路径必须跟上来，否则结果里两行看起来一模一样。
        assertEquals(
            setOf("Movies/2024", "Music"),
            final.hits.map { it.parentPath }.toSet(),
        )
    }

    // ---------------------------------------------------------------- 假数据

    /**
     * 一棵手搭的目录树。
     *
     * 不在 map 里的 ref 一律回 [BrowserListing.Unreadable]——「读不到」是递归搜索里
     * 必然会遇到的情况，让它在假数据里也是默认行为，比每个用例都显式列一遍更接近真实。
     */
    private class FakeSource : DirectorySource {

        override val kind: BrowserSourceKind = BrowserSourceKind.FILE_SYSTEM

        val tree = HashMap<String, BrowserListing>()

        var listCalls = 0

        override suspend fun list(ref: String): BrowserListing {
            listCalls++
            return tree[ref] ?: BrowserListing.Unreadable
        }

        fun dir(ref: String, vararg children: BrowserEntry) {
            tree[ref] = BrowserListing.Ready(children.toList())
        }

        /** 往一层里**追加**子项（`dir` 是覆盖，链式造树时两者都需要）。 */
        fun add(ref: String, vararg children: BrowserEntry) {
            val existing = (tree[ref] as? BrowserListing.Ready)?.entries.orEmpty()
            tree[ref] = BrowserListing.Ready(existing + children)
        }
    }

    private fun dir(parentRef: String, name: String) = BrowserEntry(
        ref = if (parentRef.isEmpty()) name else "$parentRef/$name",
        name = name,
        isDirectory = true,
    )

    private fun file(parentRef: String, name: String) = BrowserEntry(
        ref = if (parentRef.isEmpty()) name else "$parentRef/$name",
        name = name,
        isDirectory = false,
        sizeBytes = 1,
    )
}
