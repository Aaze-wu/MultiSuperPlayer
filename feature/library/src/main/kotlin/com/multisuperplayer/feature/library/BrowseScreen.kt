package com.multisuperplayer.feature.library

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.multisuperplayer.core.common.log.MspLog
import com.multisuperplayer.core.data.browser.BrowserContent
import com.multisuperplayer.core.data.browser.BrowserRoot
import com.multisuperplayer.core.data.browser.BrowserRootIssue
import com.multisuperplayer.core.data.browser.BrowserSearchHit
import com.multisuperplayer.core.data.browser.BrowserSort
import com.multisuperplayer.core.data.browser.BrowserSourceKind
import com.multisuperplayer.core.data.settings.HintIds
import com.multisuperplayer.core.data.favorites.Favorite
import com.multisuperplayer.core.data.favorites.FavoriteRules
import com.multisuperplayer.core.data.subtitle.SubtitleSource
import com.multisuperplayer.core.data.subtitle.subtitleSourceOf
import com.multisuperplayer.core.model.BrowserEntry
import com.multisuperplayer.core.model.MediaEntry
import com.multisuperplayer.core.ui.text.string
import org.koin.androidx.compose.koinViewModel

private const val BROWSE_TAG = "BrowseRoute"

/**
 * 「浏览」标签页。
 *
 * 这一页有**两个形态**，但只有一个页面：来源清单（从哪开始看）和目录内容。
 * 做成两个导航目的地的话，返回键会直接跳出浏览页，而用户想要的明显是
 * **先回到上一层目录**。所以「在哪儿」这件事由 [BrowseViewModel] 持有，
 * 旋转屏幕或切后台回来都还在原地。
 *
 * 这一层（路由层）的全部职责是「把手伸到 Android 上、拿回一个结果」，
 * [BrowseScreen] 本身不知道系统选择器存在。三件事只有这里能做：
 *
 * 1. `OpenDocumentTree` 的授权结果 + `takePersistableUriPermission`；
 * 2. `ON_RESUME` 重新问一次权限状态——「所有文件访问」是个**系统设置项，
 *    没有回调**，用户去设置里开完再回来，除了重新问一次没有别的办法知道；
 * 3. 把 `startActivity` 交出去。这里**不**捕获 `ActivityNotFoundException`：
 *    `StorageAccess.preferredSettingsIntent()` 已经挑了一个能解析的 intent，
 *    再包一层只会把「两个都没有」这种不该发生的情况变成一个静默的空操作。
 *
 * @param onPlayRequest 点一个可播文件时，把**当前目录里所有可播条目**交给它，
 *   并指明从哪一项开始。与媒体库/最近/播放列表是同一条「队列 = 当前列表」规则。
 * @param onOpenSubtitle 点一个字幕文件时，把这条候选交给它。与 [onPlayRequest]
 *   分开是必要的：字幕**不是媒体**，它要去的地方（当前正在播的那条）完全不同，
 *   而把 `.srt` 混进播放队列只会得到一句「无法播放」。
 * @param onOpenNetwork 点来源清单里的「网络地址」时去哪里。页面本体不知道自己
 *   能被导航到哪儿（那一层的知识在 `MspApp` 的导航图里），所以只能由外面传进来。
 * @param pendingFavorite 从收藏页点了一个文件夹时的**一次性请求**：进到浏览页后
 *   直接打开这条目录。非 null 就会被消费一次，然后必须由 [onPendingFavoriteApplied]
 *   清掉——留在那儿的话，此后每次回到浏览标签都会强制跳回那个目录，用户进去的
 *   子目录会被上一次的请求顶掉。
 * @param viewModel 「在哪个目录、怎么排序、每个目录停在哪一行」的持有者。
 *   正常路径上应用根（`MspApp`）会把它**显式传进来**，而且传的是 Activity 作用域的
 *   那一份：底部标签切换会把非起始标签的 `NavBackStackEntry` 整个弹掉，
 *   （默认值拿到的）挂在 entry 上的这一份会一起被 `clear()`——表现就是
 *   切到别的标签再切回来，浏览页回到了来源清单、滚动位置也没了。
 *   默认值保留只是为了让这一页在缺少外部接线时也能单独构造。
 */
@Composable
fun BrowseRoute(
    onPlayRequest: (List<MediaEntry>, Int) -> Unit = { _, _ -> },
    /**
     * 把多选中的条目**追加到播放队列尾部**（不打断正在播的那一条）。
     *
     * 和 [onPlayRequest] 刻意分开：那个是「换一条队列、从这一条开始放」，
     * 这个是「排到后面」。两者的界面反馈也不一样（前者立刻跳去播放页，
     * 后者只弹一条提示，本页不动），合并成一个参数就总要传一个“模式”进来。
     */
    onAddToQueue: (List<MediaEntry>) -> Unit = {},
    onOpenSubtitle: (SubtitleSource) -> Unit = {},
    onOpenNetwork: () -> Unit = {},
    pendingFavorite: Favorite.Folder? = null,
    onPendingFavoriteApplied: () -> Unit = {},
    modifier: Modifier = Modifier,
    viewModel: BrowseViewModel = koinViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val favorites by viewModel.favorites.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val search by viewModel.search.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // 从收藏页点了某个文件夹：直接在浏览页里打开它。
    // 导航图里跨标签页传递一个对象没有别的路（路由参数是字符串，而这里要带着
    // 整条面包屑和来源类型），所以跟「外部打开字幕」一样：发起方把意图存进状态，
    // 目标页消费之后立刻叫发起方清掉——不清的话再次点浏览标签会莫名地又跳一次。
    LaunchedEffect(pendingFavorite) {
        val target = pendingFavorite ?: return@LaunchedEffect
        viewModel.openFavoriteFolder(target)
        onPendingFavoriteApplied()
    }

    // 选择集是**界面瞬态**（和媒体库页一样，不进 ViewModel、不落盘），
    // 而且**有顺序**：用户先点哪条、后点哪条，就是加入播放列表/开始播放的顺序。
    var selectedIds by rememberSaveable(stateSaver = MEDIA_SELECTION_SAVER) {
        mutableStateOf(emptyList<String>())
    }
    var pickerOpen by rememberSaveable { mutableStateOf(false) }

    val browsed = (state.content as? BrowserContent.Ready)?.entries.orEmpty()
    // 「可播清单」必须跟着**当前屏上那张清单**走，而不是永远是当前目录。
    // 搜索时屏上是命中项（可能来自几十个不同目录），若仍然拿目录清单来算：
    // 勾选框点了不亮（那个 id 不在 `selectable` 里）、「播放」也会播到屏外的东西。
    val visible = if (search.active) {
        search.result?.hits?.map { it.entry }.orEmpty()
    } else {
        browsed
    }
    val selectable = remember(visible) { selectableMedia(visible) }

    // 选择集必须先剪掉「已经不在这个目录里的 id」。
    // 不剪的话：进了另一个目录、换了排序、文件被删之后，操作条会显示一个
    // 含不可见条目的数字（「已选 5 项」但屏上只有 2 行勾上），而且「播放」
    // 会播到看不见的东西。key 用这份**可播清单**而不是它的长度：
    // 两个目录行数一样是常事，而长度相同时 effect 根本不会重启。
    LaunchedEffect(selectable) {
        val pruned = pruneSelection(selectedIds, selectable)
        // 没变就**不要**写回：`pruneSelection` 没变时返回同一个实例，
        // 不判断的话每次进目录都会白写一次状态、白重组一次。
        if (pruned !== selectedIds) selectedIds = pruned
    }

    val selectedEntries = LibrarySelectionRules.resolve(selectable, selectedIds)

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(message?.nonce) {
        val current = message ?: return@LaunchedEffect
        // nonce 而不是 text 做 key：连续两次「已加入 3 项」是完全相等的对象，
        // 只按文本判断的话第二条不会显示，用户会以为第二次点击没生效。
        //
        // 显示完必须**消费掉**：这个 ViewModel 是 Activity 作用域的（见 MspApp 里
        // `browseViewModel` 的注释），活过本页的销毁；不清的话每次切回浏览标签都会把
        // 最后那条提示再放一遍。`finally` 而不是顺序执行：切标签会把本 effect 取消，
        // 取消路径上同样要清（否则中途离开照样会重放）。
        // 解析文案用 `resolve(context.resources)` 而不是 Compose 的 `string()`：
        // 后者是 `@Composable`，而 `LaunchedEffect` 的块不是组合作用域，
        // 把它包进 `try / finally` 会被编译器直接拒掉（"Try catch is not supported
        // around composable function invocations"）。
        try {
            snackbarHostState.showSnackbar(current.text.resolve(context.resources))
        } finally {
            viewModel.dismissMessage(current.nonce)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.reloadSources()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        // 用户点了取消不是错误，什么都不做。不能把 null 当成「授权失败」提示一遍，
        // 那样每次误触都会弹一个吓人的提示。
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val taken = runCatching {
                context.contentResolver.takePersistableUriPermission(uri, flags)
            }
            if (taken.isFailure) {
                // 拿不到持久授权的话，这条目录**这一次能用、下次启动就变成「授权被收回」**。
                // 不记日志的现场是一个「用一会儿就坏」的谜，没有任何线索指向这里。
                MspLog.w(BROWSE_TAG) { "takePersistableUriPermission 失败：$uri（${taken.exceptionOrNull()?.message}）" }
            }
            viewModel.addTree(uri.toString())
        }
    }

    // 只在「已经进到某个来源里」时接管返回键。停在来源清单时让系统处理
    // （那才是「离开这个标签页 / 退出应用」的正常语义）。
    BackHandler(enabled = state.browsing) { viewModel.goBack() }

    // 多选时返回键的语义变成「退出多选」，而不是「回上一层目录」——
    // 用户刚勾了几项，按返回的直觉是取消这个状态。
    //
    // 必须写在上一句**后面**：`OnBackPressedDispatcher` 是后注册者优先
    // （它用倒序遍历回调查表），两个都启用时最后注册的那个才会被调用。
    BackHandler(enabled = selectedIds.isNotEmpty()) { selectedIds = emptyList() }

    // 搜索态下返回键的语义是「退出搜索」，而且它比另外两个都**靠内**：
    // 搜索框就摆在顶栏上、离用户最近；退回目录列表却不退掉搜索，
    // 会得到一个「目录列表顶上挂着一个搜索框」的半歧义界面。
    // 同样必须最后注册。
    //
    // 但「多选中」这个条件必须让位：搜索结果也支持长按多选（[BrowserSelection]），
    // 用户刚勾了几项就按返回，直觉是取消勾选。这里若不让位，因为它最后注册、
    // 优先级最高，一次返回会**直接把搜索连同选中一起丢掉**——搜索结果没了、
    // 关键词没了，只能重新输一遍，比目录列表里同样的操作代价大得多。
    // `&& selectedIds.isEmpty()` 关掉自己，就轮到上面那个多选回调处理，
    // 于是两级退出在两种界面里是同一条语义：先取消多选，再退出当前层。
    BackHandler(enabled = search.active && selectedIds.isEmpty()) { viewModel.closeSearch() }

    // 动作条、行的勾选框、两个动作（播放 / 加入播放列表）都从这里往下传，
    // 界面层不再各自判断「现在是多选还是平常」。
    val selection = BrowserSelection(
        ids = selectedIds,
        count = selectedEntries.size,
        allSelected = LibrarySelectionRules.allSelected(selectedIds, selectable),
        onToggle = { id -> selectedIds = toggleSelection(selectedIds, selectable, id) },
        onExit = { selectedIds = emptyList() },
        onSelectAll = { selectedIds = LibrarySelectionRules.addAll(selectedIds, selectable) },
        onClear = { selectedIds = LibrarySelectionRules.removeAll(selectedIds, selectable) },
        onAddToPlaylist = { pickerOpen = true },
        onFavorite = { viewModel.toggleFavorite(selectedEntries) },
        favoriteAll = FavoriteRules.allFavorited(favorites, selectedEntries),
        onPlay = { if (selectedEntries.isNotEmpty()) onPlayRequest(selectedEntries, 0) },
        onAddToQueue = {
            if (selectedEntries.isNotEmpty()) {
                onAddToQueue(selectedEntries)
                // 提示在这里发而不是交给调用方：文案里的条数必须就是**真的移交给
                // 播放器的那个清单**的长度，两处分头算的话，任何一边以后加一条
                // “剃掉不可播项”的逻辑，界面上就会出现一个跟实际不符的数字。
                viewModel.reportAddedToQueue(selectedEntries.size)
            }
        },
    )

    // 当前目录是否已收藏。目录页的星标要跟着收藏列表实时变（收藏页/别处取消之后回来也是对的）。
    val trail = state.trail
    val folderFavorited = trail != null && FavoriteRules.containsFolder(
        current = favorites,
        kind = trail.kind,
        ref = trail.current.ref,
    )

    // 跳转指令（「滚到这一行、闪一下」）。必须和 `search` 一起观察：跳转恰好会
    // 把搜索关掉，两条状态在同一次重组里变，分两次读会出现「列表已经换回目录了，
    // 但指令还没到」的中间帧。
    val reveal by viewModel.revealTarget.collectAsStateWithLifecycle()

    BrowseScreen(
        state = state,
        modifier = modifier,
        selection = selection,
        snackbarHostState = snackbarHostState,
        search = search,
        folderFavorited = folderFavorited,
        onToggleFolderFavorite = viewModel::toggleFolderFavorite,
        onSearchOpen = viewModel::openSearch,
        onSearchQueryChange = viewModel::setSearchQuery,
        onSearchClose = viewModel::closeSearch,
        onRevealHit = viewModel::revealSearchHit,
        reveal = reveal,
        onRevealConsumed = viewModel::consumeReveal,
        onEnterSource = viewModel::enterSource,
        onEnterDirectory = viewModel::enterDirectory,
        onOpenCrumb = viewModel::openCrumb,
        scrollPositionOf = viewModel::browseScrollOf,
        onScrollPositionChanged = viewModel::rememberBrowseScroll,
        onBack = viewModel::goBack,
        onSortChange = viewModel::selectSort,
        onShowHiddenChange = viewModel::setShowHidden,
        onAddTree = { picker.launch(null) },
        onRemoveTree = { uri ->
            // 主动移除时把系统那边的持久授权也还回去。不还的话它会一直挂在
            // 本应用的授权列表里——占系统配额，而且用户在设置里看不出是谁占的。
            runCatching {
                context.contentResolver.releasePersistableUriPermission(
                    Uri.parse(uri),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            viewModel.removeTree(uri)
        },
        onOpenAllFilesAccess = { context.startActivity(viewModel.allFilesAccessIntent()) },
        onOpenFile = { entry ->
            // 队列 = 当前这份目录清单里**可播的**条目（保持用户当前看到的排序），
            // 被点的那一项为起点。子目录和不可播的文件由 `toMediaEntry()` 自然剔掉。
            // 与多选的「播放」用**同一份**清单（`selectable`），
            // 两条路径各算一次迟早会有一天算出不同的东西。
            //
            // 这里**不**把条目写进媒体库：用户的意思是「翻到哪儿放一下」，
            // 不是「把整个 Download 目录收进库」。写库会让媒体库标签页突然
            // 多出几百个条目，而用户从没同意过这件事。
            //
            // 按 id 找回索引，而不是先筛一遍再数位置：两者一旦因为
            // 「某个文件构造不出 MediaEntry」而错位，就会放到别的文件上。
            // 目标 id 为 null（不可播）时永远匹配不上，就是「点了没反应」。
            val index = selectable.indexOfFirst { it.id == entry.mediaId }
            if (index >= 0) onPlayRequest(selectable, index)
        },
        onOpenSubtitle = { entry ->
            // 转换放在路由层，`BrowseScreen` 只报「用户点了这一行」。
            // 「文件名怎么解析出语言 / forced / 双语」是数据层的知识，
            // 页面本体不该为了这件事也去依赖 `SubtitleFileNaming`。
            onOpenSubtitle(subtitleSourceOf(entry.ref, entry.name, entry.sizeBytes))
        },
        onOpenNetwork = onOpenNetwork,
        onDismissHint = viewModel::dismissHint,
    )

    if (pickerOpen) {
        PlaylistPickerDialog(
            playlists = playlists,
            onDismiss = { pickerOpen = false },
            // 选完就退出多选：动作已经落地，接着还勾着一批东西会让用户
            // 以为「刚才那一批还没加进去」。消息由 ViewModel 发，
            // 「加了几个 / 跳过几个」只有它（存储层）知道。
            onPick = { playlistId ->
                viewModel.addToPlaylist(playlistId, selectedEntries)
                pickerOpen = false
                selectedIds = emptyList()
            },
            onCreate = { name ->
                viewModel.createPlaylistWith(name, selectedEntries)
                pickerOpen = false
                selectedIds = emptyList()
            },
        )
    }
}

/**
 * 浏览页本体（无状态）。
 *
 * 停在来源清单还是已经进了目录，只看 `state.trail` 是不是 null——
 * 不另设一个「当前是哪个形态」的字段，两个字段迟早会互相矛盾。
 *
 * `internal`：模块对外的入口是 [BrowseRoute]；这一层的参数里有模块内的多选接线
 * （[BrowserSelection]），把它公开等于公开一个界面的内部结构。
 */
@Composable
internal fun BrowseScreen(
    state: BrowseUiState,
    modifier: Modifier = Modifier,
    selection: BrowserSelection = BrowserSelection(),
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    /** 搜索态（是否在搜、关键词是什么、当前结果）。默认不搜，见 [DirectoryBrowser]。 */
    search: BrowseSearchUiState = BrowseSearchUiState(),
    folderFavorited: Boolean = false,
    onToggleFolderFavorite: () -> Unit = {},
    onSearchOpen: () -> Unit = {},
    onSearchQueryChange: (String) -> Unit = {},
    onSearchClose: () -> Unit = {},
    /** 点了搜索结果里的一项：跳到它在的地方（不直接播）。 */
    onRevealHit: (BrowserSearchHit) -> Unit = {},
    /** 界面要指出来的那一行（见 `BrowseReveal`）。 */
    reveal: BrowseReveal? = null,
    /** 那一行已经滚到可见、闪完了。 */
    onRevealConsumed: (Long) -> Unit = {},
    onEnterSource: (BrowserRoot) -> Unit = {},
    onEnterDirectory: (BrowserEntry) -> Unit = {},
    onOpenCrumb: (Int) -> Unit = {},
    onBack: () -> Unit = {},
    onSortChange: (BrowserSort) -> Unit = {},
    onShowHiddenChange: (Boolean) -> Unit = {},
    onAddTree: () -> Unit = {},
    onRemoveTree: (String) -> Unit = {},
    onOpenAllFilesAccess: () -> Unit = {},
    onOpenFile: (BrowserEntry) -> Unit = {},
    onOpenSubtitle: (BrowserEntry) -> Unit = {},
    onOpenNetwork: () -> Unit = {},
    onDismissHint: (String) -> Unit = {},
    /** 目录列表上次停在哪（键是目录的 `ref`）。默认不记，见 `DirectoryList`。 */
    scrollPositionOf: (String) -> BrowseScrollPosition? = { null },
    onScrollPositionChanged: (String, BrowseScrollPosition) -> Unit = { _, _ -> },
) {
    val trail = state.trail
    if (trail == null) {
        SourceList(
            state = state,
            modifier = modifier,
            onEnterSource = onEnterSource,
            onAddTree = onAddTree,
            onRemoveTree = onRemoveTree,
            onOpenAllFilesAccess = onOpenAllFilesAccess,
            onOpenNetwork = onOpenNetwork,
            onDismissHint = onDismissHint,
        )
    } else {
        DirectoryBrowser(
            trail = trail,
            content = state.content,
            sort = state.sort,
            showHidden = state.showHidden,
            folderCounts = state.folderCounts,
            modifier = modifier,
            selection = selection,
            snackbarHostState = snackbarHostState,
            search = search,
            folderFavorited = folderFavorited,
            onToggleFolderFavorite = onToggleFolderFavorite,
            onSearchOpen = onSearchOpen,
            onSearchQueryChange = onSearchQueryChange,
            onSearchClose = onSearchClose,
            onRevealHit = onRevealHit,
            reveal = reveal,
            onRevealConsumed = onRevealConsumed,
            onUp = onBack,
            onEnterDirectory = onEnterDirectory,
            onOpenCrumb = onOpenCrumb,
            onSortChange = onSortChange,
            onShowHiddenChange = onShowHiddenChange,
            onOpenFile = onOpenFile,
            onOpenSubtitle = onOpenSubtitle,
            scrollPositionOf = scrollPositionOf,
            onScrollPositionChanged = onScrollPositionChanged,
        )
    }
}

/**
 * 来源清单。
 *
 * 不可用的条目**也显示出来**：藏起来的话，用户既不知道有这个来源，
 * 也不知道去哪儿开权限——这正是旧版「系统选择器不给授权」的那个抱怨。
 * 显示出来 + 说清原因 + 给一个按钮，才是能自己走出去的状态。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SourceList(
    state: BrowseUiState,
    modifier: Modifier,
    onEnterSource: (BrowserRoot) -> Unit,
    onAddTree: () -> Unit,
    onRemoveTree: (String) -> Unit,
    onOpenAllFilesAccess: () -> Unit,
    onOpenNetwork: () -> Unit,
    onDismissHint: (String) -> Unit,
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.msp_browse_title)) },
                actions = {
                    IconButton(onClick = onAddTree) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = stringResource(R.string.msp_browse_add),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            // 说明类提示：可以关，关掉之后由 HintSettingsRepository 记住。
            // 它不是警告（没有「哪里不对」），每次进来都占掉两行只是噪音。
            if (HintIds.BROWSE_SOURCES !in state.dismissedHints) {
                Banner(
                    icon = Icons.Outlined.Info,
                    text = stringResource(R.string.msp_browse_hint),
                    container = MaterialTheme.colorScheme.surfaceVariant,
                    content = MaterialTheme.colorScheme.onSurfaceVariant,
                    onDismiss = { onDismissHint(HintIds.BROWSE_SOURCES) },
                )
            }
            // 「网络地址」固定在提示条下面，**不在** `roots` 那一支里：
            // 一个文件夹都没授权时它也得在。看网络地址本来就不需要存储权限，
            // 把它藏进「有授权才显示」的清单里，等于让只想看网络片子的人无从下手。
            NetworkSourceRow(onEnter = onOpenNetwork)
            val roots = state.roots
            when {
                roots == null -> Centered { CircularProgressIndicator() }
                roots.isEmpty() -> EmptyState(
                    icon = Icons.Outlined.FolderOpen,
                    title = stringResource(R.string.msp_browse_empty_title),
                    description = stringResource(R.string.msp_browse_empty_desc),
                    actionLabel = stringResource(R.string.msp_browse_add),
                    onAction = onAddTree,
                )
                else -> LazyColumn(modifier = Modifier.fillMaxSize()) {
                    // key 用「类型 + ref」：同一棵树不可能同时以两种类型出现，
                    // 但换来源类型时 ref 可能撞上（同一个路径被两种方式授权）。
                    items(items = roots, key = { "${it.kind.name}:${it.ref}" }) { root ->
                        SourceRow(
                            root = root,
                            onEnter = { onEnterSource(root) },
                            onRemove = if (root.kind == BrowserSourceKind.SAF) {
                                { onRemoveTree(root.ref) }
                            } else {
                                null
                            },
                            onOpenAccess = onOpenAllFilesAccess,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 来源清单里的「网络地址」这一行。
 *
 * ## 为什么它是一个动作行，而不是一个 [BrowserRoot]
 *
 * [BrowserRoot] 描述的是「一个能逐层浏览的位置」：它有 `ref`、能进到目录里、
 * 由 `DirectorySource` 列出内容。网络地址这三件都没有——它是一串用户手输的地址，
 * 没有一个「当前目录」可列。硬塞进去的代价是给 [BrowserSourceKind] 加一个新成员，
 * 再让 `BrowserRoots`、`BrowserRepository.sourceOf`、`BrowserTrail` 都跟着处理
 * 一个**永远列不出东西**的来源；而 `BrowserTrail` 要求至少一节面包屑、那一节还
 * 必须有一个真实的 `ref`，为它编一个假 ref 只会让「返回上一层」变成一句空话。
 * 所以这里就是一个跳转动作：点了去另一页，那一页自己管输入与历史。
 *
 * ## 为什么它的位置不跟着 `roots` 走
 *
 * 一个文件夹都没授权的时候这一行也得在：用网络地址看片子本来就不需要任何存储权限，
 * 而把它放进「有授权才显示」的那个清单里，等于让只想看网络片子的人无从下手。
 */
@Composable
private fun NetworkSourceRow(onEnter: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onEnter),
        leadingContent = {
            Icon(
                imageVector = Icons.Outlined.Public,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        headlineContent = {
            Text(
                text = stringResource(R.string.msp_network_title),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        // 允许两行：这句说明要同时讲「可以直接放一个链接」和「局域网里的 NAS 也行」，
        // 挤成一行必然被截成「直接播放一个 http / https 链接，也能放局域网里…」，
        // 而截掉的那半句恰好是很多人真正想找的功能。
        supportingContent = {
            Text(
                text = stringResource(R.string.msp_network_source_desc),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

@Composable
private fun SourceRow(
    root: BrowserRoot,
    onEnter: () -> Unit,
    onRemove: (() -> Unit)?,
    onOpenAccess: () -> Unit,
) {
    val issue = root.issue
    val detail = root.detail

    val supporting: (@Composable () -> Unit)? = when {
        issue != null -> { { Text(unavailableText(issue), color = MaterialTheme.colorScheme.error) } }
        detail != null -> { { Text(detail, maxLines = 1, overflow = TextOverflow.Ellipsis) } }
        else -> null
    }

    // 顺序有讲究：SAF 来源永远要能删掉（哪怕它已经失效，那条记录也得能清理），
    // 所以「删除」优先于「去开启」。
    val trailing: (@Composable () -> Unit)? = when {
        onRemove != null -> {
            {
                IconButton(onClick = onRemove) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.msp_browse_remove),
                    )
                }
            }
        }
        issue == BrowserRootIssue.ACCESS_OFF -> {
            {
                TextButton(onClick = onOpenAccess) {
                    Text(stringResource(R.string.msp_browser_access_open))
                }
            }
        }
        else -> null
    }

    ListItem(
        modifier = Modifier.clickable(enabled = root.available, onClick = onEnter),
        leadingContent = {
            Icon(
                // 文件系统来源画「存储」、SAF 来源画「文件夹」：两者都能是内部存储，
                // 靠图标区分「这是怎么进来的」比靠文字短。
                imageVector = if (root.kind == BrowserSourceKind.FILE_SYSTEM) {
                    Icons.Outlined.Memory
                } else {
                    Icons.Outlined.FolderOpen
                },
                contentDescription = null,
                tint = if (root.available) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        },
        headlineContent = {
            // 这一页里**只有来源清单**留着普通 `Text`：它的标题全部来自固定资源
            // （「媒体库」/「文件选择器」）或上面那一行的固定名字，长度不受用户控制，
            // 而真正会被用户起名的东西（文件名）在 `BrowserPane` 里走滚动。
            // 给这几行也套上滚动组件只是多一层包装，反而会让「这一页有滚动」
            // 这种判断在 grep 时变模糊。
            Text(
                text = root.label.string(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (root.available) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        },
        supportingContent = supporting,
        trailingContent = trailing,
    )
}

/**
 * 来源不可用时的说明。
 *
 * 三种原因必须是三句话：`NOT_SUPPORTED` 的用户去设置里**找不到**这一项，
 * 给他一句「去开启」等于让他白找一趟。
 */
@Composable
private fun unavailableText(issue: BrowserRootIssue): String = stringResource(
    when (issue) {
        BrowserRootIssue.NOT_SUPPORTED -> R.string.msp_browser_access_unsupported
        BrowserRootIssue.ACCESS_OFF -> R.string.msp_browser_access_off
        BrowserRootIssue.GRANT_REVOKED -> R.string.msp_browse_tree_inaccessible
    },
)

/** 居中的单元素容器。加载指示器在五处地方用，版式只有这一种。 */
@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}
