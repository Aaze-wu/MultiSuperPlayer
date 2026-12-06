package com.multisuperplayer.core.data.browser

import com.multisuperplayer.core.model.BrowserEntry
import com.multisuperplayer.core.model.text.MspText
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * 一次递归搜索命中的一项。
 *
 * [parentPath] 是**相对于搜索起点**的上级路径（`"Movies/2024"` 这种，不含文件名，
 * 起点自己那一层是空串）。它必须跟着命中项一起交出去，因为搜索结果是**压平**的：
 * 屏幕上会出现三个都叫 `01.mp4` 的行，没有路径就分不清谁是谁，
 * 而且用户点进去之后也没有线索说明「这是哪个文件夹里的那个」。
 *
 * 拼路径用的是我们自己走过的名字，不是 `ref`——`ref` 对 SAF 来说是
 * `content://…/document/…`，显示出来是一串编码，用户读不出任何东西。
 *
 * ## 为什么还要一份 [ancestors]
 *
 * [parentPath] 只能用来**显示**。要让「点一下结果就跳到那个文件所在的位置」
 * 成立，导航需要的是每一层的 `ref`，而 `ref` 从路径字符串里算不出来：
 * SAF 的 document ref 与它的显示名之间没有可逆关系，连「父目录是谁」都要靠
 * 逐级 `list` 才走得通（见 `BrowserTrail` 的说明）。搜索**本来就走过了每一层**，
 * 顺手把走过的每一段记下来是零成本的；反过来在点击时才照着路径重新走下去，
 * 那就等于把一棵可能是云盘的树再爬一遍，还可能爬不到（中途改名、权限变化）。
 *
 * 段的顺序与 `BrowserTrail.crumbs` 一致，且**不含搜索起点自己**——起点由调用方
 * 从当前 trail 的第一段补上（搜索的起点就是那个来源的根）。
 */
data class BrowserSearchHit(
    val entry: BrowserEntry,
    val parentPath: String,
    /** 从搜索起点往下、到这一项的**父目录**为止的各段；起点那一层是空的。 */
    val ancestors: List<BrowserCrumb> = emptyList(),
)

/**
 * 递归搜索的一次快照。
 *
 * ## 为什么是一份「快照」而不是只回结果
 *
 * 搜一棵真实的目录树（内部存储根目录动辄几千个文件夹）**不是瞬间完成的**，
 * 而界面上必须能说出「还在搜」和「搜完了，就这些」这两件完全不同的事：
 * 前者用户会等，后者用户会改关键词。只回一个 `List` 的话，
 * 「空列表」既可能是「一个都没找到」，也可能是「还没搜到」，
 * 界面只能二选一地猜（猜错就是「明明有却说不存在」）。
 *
 * 所以每次发出去的是「到目前为止命中 N 条（[hits]）、看过 [visitedDirectories] 个文件夹、
 * 结束了吗（[finished]）」。[finished] 为 false 的快照**不是最终答案**，
 * 界面据此画进度；为 true 的那一份才是。
 *
 * [truncated] 的意思是「这次搜索没走到头」——命中了上限、或者目录实在太深。
 * 它和 [finished] 不冲突：搜索是正常结束的，只是范围被截断了，
 * 界面要说明这一点，否则用户会以为「没有更多了」。
 */
data class BrowserSearchResult(
    val hits: List<BrowserSearchHit>,
    val visitedDirectories: Int,
    val finished: Boolean,
    val truncated: Boolean = false,
)

/**
 * 命中上限。
 *
 * 搜索是**在 UI 背后的 IO 线程上一直跑**的，不是一次性查询，所以必须有一个
 * 停下来的条件。500 这个数量级的考虑：翻 500 行已经远超「在结果里找一项」
 * 的耐心（那时的正确做法是继续打字缩小范围），而每条结果都要占一个列表项 +
 * 一次 `selectableMedia` 的换算，再多就是白花内存。
 *
 * 到顶之后**不中断已经找到的结果**，只是标 [BrowserSearchResult.truncated]。
 */
internal const val MAX_SEARCH_RESULTS = 500

/**
 * 看过的文件夹数量上限。
 *
 * 命中上限挡不住「一个词都没命中」的情况——那种搜索要把整棵树走完才敢说
 * 「没有」。内部存储根目录下有上万个文件夹时，走完要几十秒，
 * 期间用户看到的只有进度条。这个上限让「没有找到」在合理时间内给出结论，
 * 代价是结论可能是「没搜完」，所以一样标 truncated。
 */
internal const val MAX_SEARCH_DIRECTORIES = 4_000

/**
 * 递归深度上限。
 *
 * 防的是**环**：SAF provider 返回的 `ref` 不保证是树（有些第三方 provider
 * 会把同一个 document 挂到多个父目录下），纯靠 `visitedRefs` 去重能在
 * 同一个 ref 上兜住，但换一个 ref 指回同一个目录就兜不住了。
 * 深度上限是最后一道闸，同时也能防住病态的深层嵌套。
 *
 * 16 层：正常的影片库结构（`媒体/电影/年份/系列`）都在 5 层以内。
 */
internal const val MAX_SEARCH_DEPTH = 16

/** 每看过这么多个文件夹发一次进度快照。太小会刷屏（每次都 alloc 一份结果列表）。 */
internal const val SEARCH_PROGRESS_EVERY = 8

/**
 * 搜索的**纯规则**。
 *
 * 单独抽出来是因为匹配口径是这个功能里唯一「错了也看不出来」的部分：
 * 大小写、首尾空格、要不要匹配上级文件夹名——每一条都能让「明明有这个文件」
 * 变成「没有找到」，而界面上两种情况的画面一模一样。
 *
 * 口径（用户定的）：文件**名**（含后缀）不区分大小写；以及**上级文件夹名**
 * （也就是相对路径）。不匹配拼音——拼音要维护一张表，且同音字会让结果里
 * 混进一堆不相干的东西。
 */
internal object BrowserSearchRules {

    /** 查询词归一化：去首尾空格。大小写不在这里统一转小写，交给 `contains(ignoreCase)`。 */
    fun normalize(query: String): String = query.trim()

    /**
     * [name] 或 [parentPath] 是否命中 [needle]（已 normalize）。
     *
     * **空查询词返回 false 而不是 true**：搜索模式下空查询词的含义是
     * 「还没开始搜」，把它当成「全部命中」会让用户刚点开搜索就看到
     * 几百条结果，而他一个字都还没打。
     */
    fun matches(name: String, parentPath: String, needle: String): Boolean {
        if (needle.isEmpty()) return false
        return name.contains(needle, ignoreCase = true) ||
            parentPath.contains(needle, ignoreCase = true)
    }

    /** 子项的相对路径。起点那一层是空串，所以不会出现开头的 `/`。 */
    fun childPath(parentPath: String, name: String): String =
        if (parentPath.isEmpty()) name else "$parentPath/$name"

    /**
     * 同一层里的遍历顺序固定成「按名字」。
     *
     * 递归搜索的结果是压平的，顺序决定用户**先看到什么**。用目录自己的自然
     * 顺序（`listFiles()` 的返回序）在不同设备上不一样，同一个词搜两次可能
     * 得到两种排列；按名字排至少是可复现的。
     */
    fun order(entries: List<BrowserEntry>): List<BrowserEntry> =
        entries.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
}

/** 广度优先队列里的一格：一个待展开的文件夹，以及它相对起点的路径。 */
private class SearchNode(
    val ref: String,
    val parentPath: String,
    val depth: Int,
    /**
     * 走到这个文件夹为止经过的各段（不含搜索起点自己）。
     *
     * 它和 [parentPath] 是同一件事的两种表示：一个给界面显示，一个给导航用
     * （见 `BrowserSearchHit.ancestors`）。**两者必须一起往下传**——只记字符串
     * 的话命中项就没有回程票了；只记段的话界面上会出现一串 `content://…/document/…`。
     *
     * 每个节点各持一份而不是共享一个可变列表：广度优先是逐层展开的，
     * 兄弟节点之间没有任何关系，共享一个会被改坏的列表就是「点了 A 跳到 B」。
     * 深度的上限是 [MAX_SEARCH_DEPTH]（16），单份拷贝最多 16 个引用。
     */
    val ancestors: List<BrowserCrumb>,
)

/**
 * 从 [rootRef] 开始，广度优先走完整棵树，边搜边发快照。
 *
 * ## 为什么在 `DirectorySource` 上做，而不是在 `BrowserRepository` 里
 *
 * `FileSystemSource` 是三个来源里唯一能在 JVM 里真跑的（见它的测试），
 * 所以走查逻辑只要能拿到一个 `DirectorySource` 就能用真实的临时目录树验证。
 * 写死成「从 `BrowserRepository` 里调」的话，这个功能在测试里连一行都跑不到——
 * 而它恰恰是「看不出来对不对」的那一类（见 `BrowserSearchRules` 的说明）。
 *
 * ## 读不到的子树直接跳过，不中断
 *
 * 递归搜索必然遇到读不到的文件夹：授权被收回的子目录、provider 报错的节点、
 * 走着走着被删掉的目录。它们是**正常现象**，不该让整次搜索失败（那样用户
 * 只能看到「搜索失败」，而他明明能搜到别的）。所以 `Unreadable` /
 * `NotADirectory` 一律当作「这一层没有内容」跳过，继续下一个。
 *
 * ## 取消
 *
 * 通过 `emit` 挂在收集方的取消上：界面在搜索途中关掉搜索框、换关键词、
 * 或者离开页面，协程被取消，`emit` 里抛出 `CancellationException`,
 * 整个走查立刻停下。不需要额外的取消标志位。
 */
internal fun searchTree(
    source: DirectorySource,
    rootRef: String,
    query: String,
    showHidden: Boolean,
): Flow<BrowserSearchResult> = flow {
    val needle = BrowserSearchRules.normalize(query)
    if (needle.isEmpty()) {
        emit(BrowserSearchResult(hits = emptyList(), visitedDirectories = 0, finished = true))
        return@flow
    }

    val hits = mutableListOf<BrowserSearchHit>()
    val visitedRefs = HashSet<String>()
    val queue = ArrayDeque<SearchNode>()
    queue.addLast(SearchNode(ref = rootRef, parentPath = "", depth = 0, ancestors = emptyList()))

    var visited = 0
    var truncated = false

    while (queue.isNotEmpty() && hits.size < MAX_SEARCH_RESULTS && visited < MAX_SEARCH_DIRECTORIES) {
        val node = queue.removeFirst()
        // 同一个 ref 被两条路径指到时只走一次：SAF provider 允许这样挂。
        if (!visitedRefs.add(node.ref)) continue

        val listing = source.list(node.ref)
        visited++
        if (listing is BrowserListing.Ready) {
            for (entry in BrowserSearchRules.order(listing.entries)) {
                if (hits.size >= MAX_SEARCH_RESULTS) {
                    truncated = true
                    break
                }
                if (!showHidden && entry.hidden) continue
                if (BrowserSearchRules.matches(entry.name, node.parentPath, needle)) {
                    hits += BrowserSearchHit(
                        entry = entry,
                        parentPath = node.parentPath,
                        ancestors = node.ancestors,
                    )
                }
                if (entry.isDirectory) {
                    if (node.depth + 1 >= MAX_SEARCH_DEPTH) {
                        // 这一层的子目录没有被展开，结果不完整。
                        truncated = true
                    } else {
                        queue.addLast(
                            SearchNode(
                                ref = entry.ref,
                                parentPath = BrowserSearchRules.childPath(node.parentPath, entry.name),
                                depth = node.depth + 1,
                                // 子目录的来路 = 父亲的来路 + 父亲自己。
                                ancestors = node.ancestors + BrowserCrumb(
                                    label = MspText.Plain(entry.name),
                                    ref = entry.ref,
                                ),
                            ),
                        )
                    }
                }
            }
        }

        if (visited % SEARCH_PROGRESS_EVERY == 0) {
            emit(
                BrowserSearchResult(
                    hits = hits.toList(),
                    visitedDirectories = visited,
                    finished = false,
                    truncated = truncated,
                ),
            )
        }
    }

    if (visited >= MAX_SEARCH_DIRECTORIES && queue.isNotEmpty()) truncated = true

    emit(
        BrowserSearchResult(
            hits = hits.toList(),
            visitedDirectories = visited,
            finished = true,
            truncated = truncated,
        ),
    )
}
