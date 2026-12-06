package com.multisuperplayer.feature.library

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.multisuperplayer.core.model.text.MspText
import com.multisuperplayer.core.data.browser.BrowserContent
import com.multisuperplayer.core.data.browser.BrowserRepository
import com.multisuperplayer.core.data.browser.BrowserRoot
import com.multisuperplayer.core.data.browser.BrowserSearchHit
import com.multisuperplayer.core.data.browser.BrowserSearchResult
import com.multisuperplayer.core.data.browser.BrowserSort
import com.multisuperplayer.core.data.browser.BrowserSourceKind
import com.multisuperplayer.core.data.browser.BrowserTrail
import com.multisuperplayer.core.data.browser.StorageAccess
import com.multisuperplayer.core.data.favorites.Favorite
import com.multisuperplayer.core.data.favorites.FavoriteRules
import com.multisuperplayer.core.data.favorites.FavoriteStore
import com.multisuperplayer.core.data.library.MediaLibraryRepository
import com.multisuperplayer.core.data.playlist.PlaylistStore
import com.multisuperplayer.core.data.settings.HintSettingsRepository
import com.multisuperplayer.core.model.BrowserEntry
import com.multisuperplayer.core.model.MediaEntry
import com.multisuperplayer.core.model.Playlist
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * 「浏览」这一页的界面状态。
 *
 * 一个页面两个形态（**不是两个页面**）：
 *
 * - [trail] 为 null：**来源清单**。列出「内部存储 / 存储卡」和已授权的 SAF 目录。
 * - [trail] 非 null：**目录内容**。逐级进入，面包屑就是 [trail] 自己。
 *
 * 合成一个状态、而不是做成两个导航目的地，是因为「返回」必须是**逐级**的：
 * 在 `Download/电影/` 里按返回要回到 `Download`，而不是直接跳回来源清单。
 * 若把目录内容做成独立路由，返回键就属于导航图，会一路弹回来源清单，
 * 用户在深层目录里想退一层就只能点面包屑。
 *
 * 于是导航栈由 ViewModel 持有（而不是 `remember`）：旋转屏幕、切到别的应用
 * 再回来，位置都不该丢——那正是 ViewModel 活得比组合函数久的意义。
 */
data class BrowseUiState(
    /** 来源清单；null 表示还没读到（和「一个来源都没有」区分开）。 */
    val roots: List<BrowserRoot>? = null,
    /** 当前浏览位置；null 表示停在来源清单。 */
    val trail: BrowserTrail? = null,
    val content: BrowserContent = BrowserContent.Idle,
    val sort: BrowserSort = BrowserSort.NAME_ASC,
    val showHidden: Boolean = false,
    /**
     * 子文件夹的直接子项数量，键是 `BrowserEntry.ref`。
     *
     * 缺键 = 还没数出来 / 数不出来，界面按「不显示数量」处理。
     * 它和 [content] 不是同时到达的：目录列表先画出来，数字随后逐个补。
     */
    val folderCounts: Map<String, Int> = emptyMap(),
    /** 用户关掉过的说明类提示 id。见 `HintIds`。 */
    val dismissedHints: Set<String> = emptySet(),
) {
    val loading: Boolean get() = roots == null

    /** 正在浏览某个目录（而不是停在来源清单）。 */
    val browsing: Boolean get() = trail != null

    /** 还能往上一层。false 时「上一层」的动作等于退出浏览，见 [BrowseViewModel.goBack]。 */
    val canGoUp: Boolean get() = trail?.canGoUp == true
}

/**
 * 浏览页的**搜索**状态。
 *
 * ## 为什么不并进 [BrowseUiState]
 *
 * 它变化的速度和 [BrowseUiState] 完全不是一个量级：那边一次目录操作变化一次，
 * 这边每敲一个字变一次、而且搜索途中每看过几个文件夹就要跟着发一次进度。
 * 并进同一个 `combine` 有两个代价：搜索期间整棵目录状态跟着重新拼一遍，
 * 以及 `combine` 从五元组变成六元组——`Kotlin` 没有六元组，只能让每一步都去
 * 手工配对，类型全丢。项目里 [BrowseViewModel.message]、`playlists` 已经是
 * 独立的 flow，这里跟着它们走。
 *
 * ## 三个字段撑起全部四种画面
 *
 * - `active == false` → 目录列表（搜索那一套完全不参与）。
 * - `active == true && query` 为空 → 「输入关键词开始搜索」。
 * - `active == true && result == null` → 防抖窗口内（用户还在打字）。
 * - `active == true && result != null` → 看 [result] 自己：`finished` 决定
 *   「还在搜」还是「搜完了」。
 */
data class BrowseSearchUiState(
    /** 搜索框是否打开。打开后顶栏换成输入框，列表换成结果。 */
    val active: Boolean = false,
    val query: String = "",
    /**
     * 最新一次快照；null = 还没有可显示的结果（查询词为空，或正在等用户停手）。
     *
     * **不能把它当成「没有命中」**：那要看 `result?.finished == true && hits.isEmpty()`。
     */
    val result: BrowserSearchResult? = null,
) {
    /** 正在搜，结果还会变。界面据此画进度、并且不把空列表说成「没找到」。 */
    val searching: Boolean get() = result?.finished == false

    /** 搜完了，一条都没有。 */
    val empty: Boolean get() = result?.finished == true && result.hits.isEmpty()
}

/**
 * 导航相关的三个输入。
 *
 * 单独包一层是为了能用一次 `combine` 把「当前位置 / 排序 / 隐藏开关」搬成单个对象，
 * 而不是让 `uiState` 去啃五元组（Kotlin 没有五元组，硬写的后果是每个位置都靠
 * `map[key]` 取，类型全丢）。
 */
private data class BrowseNav(
    val trail: BrowserTrail?,
    val sort: BrowserSort,
    val showHidden: Boolean,
)

/**
 * 「当前在哪个位置」+「这个位置列出来是什么」。
 *
 * 两件事必须绑在一起：子文件夹计数要知道 `ref` 该交给哪种来源（文件系统 / SAF），
 * 而那个答案在 `trail.kind` 上。分开成两条 flow 再 `combine` 的话，切目录的瞬间
 * 会短暂出现「新的 trail + 旧的目录内容」这种并不存在的组合。
 */
private data class BrowseSnapshot(
    val trail: BrowserTrail?,
    val content: BrowserContent,
)

/**
 * 一次搜索的全部输入。
 *
 * 它是**去重后的判据**：只包含真的会让结果变化的四样东西，所以「打了一个字又删掉」
 * 这类操作不会触发一次新的全树走查（`flatMapLatest` 只在值真的变了才重订阅）。
 * 尤其不能把整个 [BrowseNav] 塞进来——排序变了那次搜索的结果一个字都不会变。
 */
private data class BrowseSearchTarget(
    val kind: BrowserSourceKind,
    val rootRef: String,
    val query: String,
    val showHidden: Boolean,
)

/** 见 `BrowseViewModel.cachedSearch`。 */
private data class CachedSearch(
    val target: BrowseSearchTarget,
    val result: BrowserSearchResult,
)

/**
 * 「从搜索结果跳过来时，把这一条指给用户看」的**一次性**指令。
 *
 * 单独一个类型、而不是并进 [BrowseUiState]，是因为它的寿命完全不同：
 * 界面定位完、闪完就要把它消掉（[BrowseViewModel.consumeReveal]），
 * 而 `trail` / `content` 是一直留着的。混进同一个数据类的话，「跳转」这件事
 * 会跟着每次目录刷新一起重新发一遍，于是回到那个目录时它又要闪一次。
 *
 * 也不做成「一个布尔值 + 一个 ref」两个字段：那样两者会各自被更新，
 * 出现「ref 是新的、标志位已经被上一次消费掉了」这种组合。
 */
data class BrowseReveal(
    /** 要在列表里指出来的那一项，值是 `BrowserEntry.ref`。 */
    val ref: String,
    /**
     * 每次跳转都换一个新号。
     *
     * 不能只看「有没有值」：连着点同一个文件两次（中间没换目录）时，
     * 布尔值两次都是 `true`，界面那个带 key 的 `LaunchedEffect` 不会重跑，
     * 第二次点击就什么都不发生——用户会以为跳转坏了。号变了才算「这是新的一次」。
     */
    val nonce: Long,
)

/**
 * 浏览页的 ViewModel。
 *
 * ## 它只是「状态」，不是「数据源」
 *
 * 排序、是否显示隐藏项、当前在哪个目录，全部由这里持有并作为参数传给
 * `BrowserRepository`。仓库本身是无状态的（见它的 KDoc）：同一个目录在两种排序下
 * 是两次独立的查询，仓库不该替调用方记住「上一次用的是哪种」。
 *
 * ## 为什么有个手动的「重读来源」
 *
 * 「所有文件访问」是个**系统设置项**，不是一个运行时权限：用户在系统设置页里打开它
 * 再回到应用，进程一直活着，我们**收不到任何回调**。于是「内部存储」那一行会保持
 * 灰色的旧状态，看起来像点了没反应。
 *
 * 所以 [reloadSources] 用一个自增计数当触发器，由界面在 `ON_RESUME` 时调一次；
 * 它会把 `roots()` 整条链重新订阅一遍（`StateFlow` 不发射相同的值，
 * 而订阅重放会真的再问一次系统）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BrowseViewModel(
    private val library: MediaLibraryRepository,
    private val browser: BrowserRepository,
    private val storage: StorageAccess,
    private val hints: HintSettingsRepository,
    playlistStore: PlaylistStore,
    favoriteStore: FavoriteStore,
) : ViewModel() {

    private val playlistEditing = PlaylistEditing(playlistStore)

    private val favoriteEditing = FavoriteEditing(favoriteStore)

    private val trail = MutableStateFlow<BrowserTrail?>(null)
    private val sort = MutableStateFlow(BrowserSort.NAME_ASC)
    private val showHidden = MutableStateFlow(false)

    /**
     * 每个目录的列表滚到哪儿了（键是目录的 `ref`）。
     *
     * 放在 ViewModel 而不是 `remember`，理由是**活不过切目录**：
     * `browser.listing` 每次换目录都先发一个 `Loading`（见它的注释），
     * 这一来目录列表整棵离开组合，`remember` 的列表状态跟着一起没了——
     * 于是「从子目录返回父目录」永远回到顶部。这里的寿命和导航栈（[trail]）
     * 一样：旋转屏幕、切出去再回来都还在。
     *
     * 它**不是** [BrowseUiState] 的字段：位置变化不该引起重组，
     * 界面是「要恢复时来问一句」的用法（见 `DirectoryList`）。
     */
    private val browseScroll = BrowserScrollMemory()

    /** 见类 KDoc：这不是数据，是「请重新问一次系统」的触发器。 */
    private val reloadToken = MutableStateFlow(0)

    private val sources: StateFlow<List<BrowserRoot>?> = reloadToken
        .flatMapLatest { browser.roots() }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = null,
        )

    private val nav: StateFlow<BrowseNav> = combine(trail, sort, showHidden, ::BrowseNav)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = BrowseNav(trail = null, sort = BrowserSort.NAME_ASC, showHidden = false),
        )

    /**
     * 目录内容。`shareIn` 是必须的：它同时被 [uiState] 和 [folderCounts] 订阅，
     * 冷 flow 被收两次就会**把同一个目录列两遍**（云盘上这一下就是好几秒）。
     */
    private val snapshot: Flow<BrowseSnapshot> = nav.flatMapLatest { current ->
        val target = current.trail
        if (target == null) {
            // 停在来源清单：这里不是「空目录」，而是「还没有选目录」。
            // 混成 `Ready(emptyList())` 会让界面显示一个空目录的空状态文案。
            flowOf(BrowseSnapshot(trail = null, content = BrowserContent.Idle))
        } else {
            browser.listing(target, current.sort, current.showHidden)
                .map { BrowseSnapshot(trail = target, content = it) }
        }
    }.shareIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        replay = 1,
    )

    /**
     * 子文件夹的条目数，逐个到就逐个发。
     *
     * 用 `scan` 累积成一张表而不是让 flow 每来一个数就复制一整张：一个目录里
     * 有几百个子文件夹时，每个都 `map +` 一次是 O(n²) 次拷贝。表只增不减——
     * 键是**绝对 ref**，换到别的目录之后旧键根本不会被界面查到，留着不影响显示。
     */
    private val folderCounts: Flow<Map<String, Int>> = snapshot
        .flatMapLatest(::countsOf)
        .scan(emptyMap<String, Int>()) { known, (ref, count) -> known + (ref to count) }

    val uiState: StateFlow<BrowseUiState> =
        combine(sources, nav, snapshot, folderCounts, hints.dismissed) { roots, current, shown, counts, dismissed ->
            BrowseUiState(
                roots = roots,
                trail = current.trail,
                // 不能直接写 `shown.content`：`nav`（用户点一下就变）和 `snapshot`
                // （要跑完 flatMapLatest 才变）**不是同时到达的**，切目录那一帧会
                // 出现「新目录的 trail + 旧目录的条目」。那不只是闪一下旧文件：
                // `DirectoryList` 会拿旧条目数去夹新目录的滚动位置并写回去，
                // 把记录改坏。判据与理由见 `BrowseContentRules`。
                content = BrowseContentRules.contentFor(current.trail, shown.trail, shown.content),
                sort = current.sort,
                showHidden = current.showHidden,
                folderCounts = counts,
                dismissedHints = dismissed,
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = BrowseUiState(),
        )

    private val searchActive = MutableStateFlow(false)
    private val searchQuery = MutableStateFlow("")

    /** 见 [BrowseReveal]。 */
    private val reveal = MutableStateFlow<BrowseReveal?>(null)

    /** 自增号，见 [BrowseReveal.nonce]。 */
    private val revealNonce = AtomicLong()

    /**
     * 界面要指出来的那一行（从搜索结果跳过来时）。用掉之后调 [consumeReveal]。
     *
     * 和 [BrowseUiState] 分开的理由写在 [BrowseReveal] 上。界面按它滚列表、闪一下。
     */
    val revealTarget: StateFlow<BrowseReveal?> = reveal.asStateFlow()

    /**
     * 上一次**已经搜完**的那份结果，连同产生它的那份输入。
     *
     * 存在的理由只有一个：**关掉搜索框再打开，查询词是留着的**（见 [closeSearch]），
     * 于是每一次重开都会拿到完全相同的 `searchTarget`。若不做缓存，那一瞬间
     * 就会重新走一遍整棵树——内部存储上这是几秒，云盘上是几十秒——而结果
     * 一个字都不会变。用户按搜索图标的意图是「接着看刚才那份结果」。
     *
     * 只缓存 `finished = true` 的那一份：中途的结果是半成品，留着它下次
     * 打开会看到一份「搜完了」的假象（界面靠 `finished` 判断要不要显示「还在搜」）。
     */
    private val cachedSearch = MutableStateFlow<CachedSearch?>(null)

    /**
     * 这一次搜索要搜哪儿、搜什么。null = 不该搜（没打开搜索框 / 还在来源清单 / 查询词是空的）。
     */
    private val searchTarget: Flow<BrowseSearchTarget?> =
        combine(searchActive, searchQuery, nav) { active, query, current ->
            val trail = current.trail
            when {
                !active || trail == null || query.isBlank() -> null
                // 搜的是**这个来源的整棵树**，所以起点取第一段面包屑的 ref，
                // 而不是当前目录：用户要的是「在整个内部存储里找」，不是「在这个文件夹里找」。
                else -> BrowseSearchTarget(
                    kind = trail.kind,
                    rootRef = trail.crumbs.first().ref,
                    query = query.trim(),
                    showHidden = current.showHidden,
                )
            }
        }

    /**
     * 递归搜索的结果流。没有可搜的目标时发 null（界面据此区分「还没搜」和「搜完了」）。
     *
     * 前面那个 `delay` 是**防抖**：搜索要真的走一棵树，每敲一个键都走一遍的话，
     * 打到第三个字时前两轮还在跑（云盘 provider 上一次 `list` 就几百毫秒），
     * 结果就是输入框越打越卡、而且中间那些轮的进度会轮着闪。
     * 停下 300ms 才开始搜，中途改词则由 `flatMapLatest` 取消上一轮。
     */
    private val searchResult: Flow<BrowserSearchResult?> = searchTarget.flatMapLatest { target ->
        if (target == null) {
            flowOf(null)
        } else {
            flow {
                val cached = cachedSearch.value?.takeIf { it.target == target }
                if (cached != null) {
                    // 同一份输入上次已经搜完：直接把那份结果摆回去，不再走树。
                    // 连防抖一起跳过——用户按下搜索图标的那一刻就该看到结果，
                    // 让他再等 300ms 看着上一次的结果不变，只会被当成没反应过来。
                    emit(cached.result)
                    return@flow
                }
                delay(SEARCH_DEBOUNCE_MS)
                emitAll(
                    browser.search(
                        kind = target.kind,
                        rootRef = target.rootRef,
                        query = target.query,
                        showHidden = target.showHidden,
                    ).onEach { result ->
                        // 只记「搜完了」的那一份，理由见 [cachedSearch]。
                        if (result.finished) cachedSearch.value = CachedSearch(target, result)
                    },
                )
            }
        }
    }

    /** 搜索状态，见 [BrowseSearchUiState]。界面单独收它，理由写在那个类上。 */
    val search: StateFlow<BrowseSearchUiState> =
        combine(searchActive, searchQuery, searchResult) { active, query, result ->
            // 关掉搜索框之后一律当成「没有结果」：留着上一轮的结果会让下一次
            // 打开搜索框时先闪一屏过期内容，而输入框是空的。
            BrowseSearchUiState(active = active, query = query, result = result.takeIf { active })
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = BrowseSearchUiState(),
        )

    /** 打开搜索框（顶栏的搜索图标）。本身不发起搜索——查询词还是空的。 */
    fun openSearch() {
        searchActive.value = true
    }

    fun setSearchQuery(value: String) {
        searchQuery.value = value
    }

    /**
     * 关掉搜索框，回到目录列表。
     *
     * **保留查询词**。用户关掉搜索框通常只是「先不看了」——他刚在这棵树上找过
     * 一批东西，接着还要再找几个，或者想回到刚才那份结果里点下一项。
     * 清空的话，每一次都要把关键词重打一遍，而输入法的候选词不会记得它。
     *
     * 真要丢掉关键词有明确的出口：[setSearchQuery] 传空串（空状态里的「清除」按钮），
     * 那之后 [searchTarget] 变成 null，重开搜索框就是一个干净的空输入框。
     */
    fun closeSearch() {
        searchActive.value = false
    }

    /**
     * 只要搜索还开着就收起来。用在所有「位置变了」的入口上。
     *
     * 不这么做的后果：从搜索结果点进一个文件夹、或者跳到别处之后，搜索框还挂着旧词，
     * 而底下已经换了内容——用户会以为面前这份结果属于新位置。
     * 加判据是为了不白白写一次 StateFlow（关着的时候什么都不用做）。
     */
    private fun dropSearch() {
        if (searchActive.value) closeSearch()
    }

    /**
     * 点了搜索结果里的一项：**跳到它所在的位置**，并把它指出来。
     *
     * 这是搜索结果的默认动作。结果列表是**压平**的（一棵树上的所有命中项并排排），
     * 所以「点一下就播放」其实是越过了用户最想要的那一步——他想先知道这个东西
     * 在哪个文件夹里、周围还有哪些同名文件，再决定放哪个。跳转给了他这一步，
     * 而播放仍然是一次点击（跳过去之后目标行已经被闪示指出，再点就是播）。
     *
     * 目录与文件的目标位置不同：
     *
     * - 命中的是**目录**：直接进那个目录。目录本身就是位置，没有「指出来」可言。
     * - 命中的是**文件**（含字幕）：停在它所在的目录，并用 [BrowseReveal] 让界面
     *   滚到它、闪一下。否则用户面对的是个几百行的列表，还得自己找一遍。
     */
    fun revealSearchHit(hit: BrowserSearchHit) {
        val current = trail.value ?: return
        // 组装位置 = 搜索起点 + 命中项走过的各段。
        //
        // 起点取 `crumbs.first()` 而不是整条 `current`：搜索是从**这个来源的根**
        // 开始的（见 [searchTarget]），用户点搜索图标之前停在哪个子目录与结果无关。
        // 用整条 `current` 的话，面包屑上会凭空多出几层他没走过的目录，
        // 而且「上一层」会退到一个跟结果毫无关系的地方。
        val base = BrowserTrail(
            kind = current.kind,
            crumbs = listOf(current.crumbs.first()) + hit.ancestors,
        )
        // 必须先收起搜索再换位置：`searchTarget` 的起点是当前 trail 的第一段，
        // 换完再收也没错，但中间那一帧会出现「新目录的内容 + 还挂着的旧结果」，
        // 而旧结果的 `parentPath` 是按老起点拼的，界面上会显示错的路径。
        dropSearch()
        trail.value = if (hit.entry.isDirectory) base.enter(hit.entry) else base
        if (!hit.entry.isDirectory) {
            reveal.value = BrowseReveal(hit.entry.ref, revealNonce.incrementAndGet())
        }
    }

    /**
     * 界面已经把 [BrowseReveal] 用掉了（滚到目标行、闪完）。
     *
     * 必须消掉，否则那份指令会一直挂在状态里，而它是跟着 `revealTarget` 走的：
     * 以后每次重建那个目录的列表（切标签、旋转屏幕）都会再闪一次，
     * 用户会以为有个未读的东西在那儿。
     *
     * 只消掉 [nonce] 对得上的那一条：闪示是异步的（要几百毫秒），期间用户完全可能
     * 已经点了另一个文件，那次跳转的新指令不能被这次的收尾动作抹掉。
     */
    fun consumeReveal(nonce: Long) {
        reveal.update { current -> if (current?.nonce == nonce) null else current }
    }

    /**
     * 当前目录里每个子文件夹的条目数，一次问一个。
     *
     * `content` 不是 Ready（加载中 / 读不到 / 停在来源清单）时什么都不用数。
     * 数不出来（null）的目录直接跳过：界面上少一个数字，好过写一个「0 项」
     * 骗用户这个文件夹是空的。
     */
    private fun countsOf(current: BrowseSnapshot): Flow<Pair<String, Int>> {
        val trail = current.trail ?: return emptyFlow()
        val ready = current.content as? BrowserContent.Ready ?: return emptyFlow()
        val folders = ready.entries.filter { it.isDirectory }
        if (folders.isEmpty()) return emptyFlow()

        return flow {
            for (folder in folders) {
                val count = browser.count(trail.kind, folder.ref) ?: continue
                emit(folder.ref to count)
            }
        }
    }

    /** 从来源清单里的一行开始浏览。 */
    fun enterSource(root: BrowserRoot) {
        dropSearch()
        trail.value = BrowserTrail.root(root)
    }

    /** 进入当前目录下的一个子目录（点列表里的目录行）。 */
    fun enterDirectory(entry: BrowserEntry) {
        // 判据放在这里而不是只靠界面：列表行与点击目标在滚动时可能错位，
        // 而「进了个文件」在界面上只表现为一列空白，很难回头找原因。
        if (!entry.isDirectory) return
        // 从搜索结果点进一个文件夹 = 用户已经不打算继续用这份结果了。
        // 收起搜索框，否则他会进到一个新目录里却还看着「搜索命中的文件清单」。
        dropSearch()
        trail.value = trail.value?.enter(entry)
    }

    /**
     * 返回上一层；已经在来源那一层时回到来源清单。
     *
     * 两种情况合成一个动作，是因为**用户按的是同一个返回键**：
     * 在 `Download/电影/` 里按返回要回 `Download`，在 `Download` 里按返回
     * 要回来源清单。若在这里就退出浏览、把「上一层」交给系统导航，
     * 用户在深层目录里想退一层就只能点面包屑（而且系统返回会直接退出应用）。
     */
    fun goBack() {
        val current = trail.value ?: return
        trail.value = if (current.canGoUp) current.up() else null
    }

    /** 无条件回到来源清单（面包屑最左端那个按钮）。 */
    fun leaveSource() {
        dropSearch()
        trail.value = null
    }

    /** 跳到面包屑的第 [index] 段。 */
    fun openCrumb(index: Int) {
        trail.value = trail.value?.jumpTo(index)
    }

    /** 目录列表滚动时把「停在哪儿」记下来（[ref] 是目录的 `ref`）。 */
    fun rememberBrowseScroll(ref: String, position: BrowseScrollPosition) {
        browseScroll.remember(ref, position)
    }

    /** 目录列表重建时问：这个目录上次停在哪儿；没去过就是 null（按顶格处理）。 */
    fun browseScrollOf(ref: String): BrowseScrollPosition? = browseScroll.recall(ref)

    fun selectSort(value: BrowserSort) {
        sort.value = value
    }

    fun setShowHidden(value: Boolean) {
        showHidden.value = value
    }

    /** 用户在系统设置页里改过「所有文件访问」之后回到应用时调（`ON_RESUME`）。 */
    fun reloadSources() {
        reloadToken.update { it + 1 }
    }

    /** 关掉一条说明类提示（警告类不在 `HintIds` 里，这里也写不进去）。 */
    fun dismissHint(id: String) {
        viewModelScope.launch { hints.dismiss(id) }
    }

    fun addTree(uri: String) = library.addTree(uri)

    fun removeTree(uri: String) = library.removeTree(uri)

    /**
     * 「加入播放列表」要选的列表清单。
     *
     * 只在多选的操作条按下去的时候才会用到，所以照样是 `WhileSubscribed`：
     * 用户没进多选时不该常驻一个 DataStore 观察者。
     */
    val playlists: StateFlow<List<Playlist>> = playlistEditing.playlists.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = emptyList(),
    )

    private val _message = MutableStateFlow<UiMessage?>(null)

    /** 一次性提示（「已加入 N 项」/「新建失败」）。用 [UiMessage.nonce] 当 key 显示。 */
    val message: StateFlow<UiMessage?> = _message.asStateFlow()

    private val messageNonce = AtomicLong()

    /**
     * 当前收藏。界面用它判断顶栏那颗星是实心还是空心（当前目录已收藏）。
     */
    val favorites: StateFlow<List<Favorite>> = favoriteEditing.favorites.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = emptyList(),
    )

    /**
     * 把多选中的条目追加到某个已有播放列表。
     *
     * 这里传的是 [MediaEntry]（渲染时由 `BrowserEntry.toMediaEntry()` 得到）而不是
     * 浏览条目本身：写进列表的就是它们，而它们带着 `file:` 前缀的 id、
     * 以及**按 ref 推导出来的来源**（本地路径 ⇒ `FILE_SYSTEM`，SAF document uri ⇒
     * `SAF_TREE`）——回放时靠这两个字段才能还原成「该去哪儿找同目录的字幕」
     * （见 `PlaylistItem.sourceOf` 与 `BrowserEntry.sourceOfRef`）。
     */
    fun addToPlaylist(playlistId: String, entries: List<MediaEntry>) {
        if (entries.isEmpty()) return
        viewModelScope.launch {
            val added = playlistEditing.addTo(playlistId, entries)
            publish(addedToPlaylistText(added, entries.size))
        }
    }

    /** 新建一个播放列表并把多选中的条目放进去。 */
    fun createPlaylistWith(name: String, entries: List<MediaEntry>) {
        viewModelScope.launch {
            val added = playlistEditing.createWith(name, entries)
            if (added == null) {
                publish(MspText.Res(R.string.msp_library_playlist_create_failed))
                return@launch
            }
            publish(addedToPlaylistText(added, entries.size))
        }
    }

    private fun publish(text: MspText) {
        _message.value = UiMessage(text = text, nonce = messageNonce.incrementAndGet())
    }

    /**
     * 多选「加入播放队列」之后的反馈。
     *
     * 这个动作**不经过数据层**（它只是往播放器队列后面排），所以没有「读回来
     * 到底加进去了几条」这回事——界面上的数字就是移交给播放器的那个数字。
     * 之所以仍要走这一条 [publish]：用户点完图标如果不给反馈，就只能靠去播放页
     * 翻队列才能确认生效；而这个 ViewModel 恰好已经有现成的一次性提示通道
     * （含 [UiMessageRules] 那套「显示完才清」的处理）。
     *
     * 界面那一侧已经挡掉了空选择，这里再判一次是为了**不显示「已加入队列 0 项」**
     * ——那是一条比不给反馈更让人困惑的提示。
     */
    fun reportAddedToQueue(count: Int) {
        if (count <= 0) return
        publish(MspText.Res(R.string.msp_library_added_to_queue, count))
    }

    /**
     * 消费掉一条已经显示过的提示（界面在 `showSnackbar` 返回后调用，正常结束和被取消
     * 都要调）。
     *
     * 本 ViewModel 是 **Activity 作用域**的，会活过浏览页的销毁重建，所以提示不清就会
     * 在每次切回浏览标签时被重放（见 [UiMessageRules]）。
     *
     * @param shownNonce 刚显示完的那条的序号；传 null 表示「无条件清空」（页面销毁兜底）。
     */
    fun dismissMessage(shownNonce: Long? = null) {
        if (shownNonce == null) {
            _message.value = null
            return
        }
        // 只在「还是同一条」时清：显示期间可能已经来了新提示，无条件清会把它吃掉。
        if (UiMessageRules.shouldClear(_message.value, shownNonce)) _message.value = null
    }

    /**
     * 收藏 / 取消收藏多选中的文件。
     *
     * 多选里只有**可播的文件**（见 `selectableMedia`）：目录不是文件，收藏它走的是
     * 顶栏那颗星（[toggleFolderFavorite]）——两种对象、两个入口，不会搞混。
     */
    fun toggleFavorite(entries: List<MediaEntry>) {
        if (entries.isEmpty()) return
        viewModelScope.launch {
            favoriteEditing.toggleFiles(entries)?.let(::publish)
        }
    }

    /** 收藏 / 取消收藏当前所在的目录。停在来源清单时什么都不做。 */
    fun toggleFolderFavorite() {
        val current = trail.value ?: return
        viewModelScope.launch {
            favoriteEditing.toggleFolder(current)?.let(::publish)
        }
    }

    /**
     * 从收藏里直接打开一个目录（收藏页点文件夹）。
     *
     * trail 整条换掉（而不是从空开始逐层 enter）：收藏存的就是**整条面包屑**
     * （见 `Favorite.Folder`），所以目标位置是确定的，不需要重新走一遍。
     *
     * 换完之后**再单独问一次**能不能打开。这一步不能省：收藏可能是几天前存的，
     * 期间 SAF 授权被撤销、SD 卡被拔掉、目录被改名——而界面上的表现会是
     * 一个「空目录」，用户看到的是「我的文件没了」。实际上这里只是**打不开**。
     * 用的是同一个 `browser.listing`，所以界面最终拿到的仍是同一份查询结果
     * （多这一次查询的代价是一次目录列表，远小于让用户以为文件丢了）。
     *
     * 注意这里取的是**第一个非 [BrowserContent.Loading] 的结论**，而不是 `.first()`：
     * `browser.listing` 的第一项永远是「正在读」，拿它做判断只会永远落到 `else`
     * 分支——界面照样显示「读不到这个文件夹」，但那句一次性的提示就再也不会出现，
     * 而它正是用户从收藏页点过来时唯一能看到的「为什么进去是空的」。
     */
    fun openFavoriteFolder(favorite: Favorite.Folder) {
        // 位置整条换掉，旧搜索的基准（起点 ref）已经不成立了。
        dropSearch()
        val target = favorite.toTrail()
        trail.value = target
        viewModelScope.launch {
            val listing = browser.listing(target, sort.value, showHidden.value)
                .first { it !is BrowserContent.Loading }
            when (listing) {
                is BrowserContent.Unreadable, is BrowserContent.NotADirectory ->
                    publish(MspText.Res(R.string.msp_favorites_folder_missing))
                else -> Unit
            }
        }
    }

    /**
     * 「所有文件访问」的授权入口。
     *
     * 这个权限**没有**运行时对话框可弹，只能把用户送到系统设置页——所以它必须
     * 在界面上有一个看得见的入口，否则用户只会看到一行写着「未开启」的灰条目
     * 却不知道去哪里开。
     */
    fun allFilesAccessIntent(): Intent = storage.preferredSettingsIntent()

    private companion object {
        /**
         * 比导航切换的间隔长一点就够了：这只影响「离开页面后多久释放订阅」，
         * 太短会在频繁切页时反复重读 DataStore 和卷列表。
         */
        const val STOP_TIMEOUT_MS = 5_000L

        /**
         * 输入停下多久才开始真的搜。
         *
         * 比一个熟练手的连打间隔（150~250ms）长一点：太短等于没防抖，太长会让
         * 「打完最后一个字」到「出结果」之间有一段明显的空等。
         */
        const val SEARCH_DEBOUNCE_MS = 300L
    }
}
