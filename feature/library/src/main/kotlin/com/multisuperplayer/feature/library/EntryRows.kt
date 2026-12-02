package com.multisuperplayer.feature.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Deselect
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.multisuperplayer.core.common.format.TimeFormat
import com.multisuperplayer.core.model.ArtworkSourceRules
import com.multisuperplayer.core.model.MediaEntry
import com.multisuperplayer.core.model.MediaKind
import com.multisuperplayer.core.ui.artwork.ArtworkImage
import com.multisuperplayer.core.ui.text.ScrollingTitleText
import com.multisuperplayer.core.ui.text.TitleScrollPage
import com.multisuperplayer.core.ui.text.displayTitle
import com.multisuperplayer.core.ui.text.string

/**
 * 三个页面共用的条目行。
 *
 * 原本它是 `LibraryScreen.kt` 里的私有函数。搬到公共文件里，是因为「最近播放」
 * 和「播放列表」要画**同一行**——标题、类型图标、时长、选中态的配色全都一样，
 * 只有副标题的来源不同。复制一份的代价不是多几十行代码，而是以后改配色时
 * 只改到其中一份，页面上出现两种深浅不同的「已选中」。
 *
 * [supporting] 留成 `String?` 而不是 `MspText`：调用方传进来的已经是拼好的整句
 * （「播放到 12:34 · 2026-02-14 09:31」），里面既有用户数据又有本地化文案，
 * 再往上抽象一层只会让每个调用点多写一个 `MspText.join`。
 *
 * [containerColor] 与 [onLongClick] 都是为播放列表详情的拖动排序开的两个口子：
 * 那一页要用底色标出「松手会落在这里」（而底色是画在这一行的 `Surface` 上的，
 * 外面再包一层背景会被它盖住），并且要求长按**不再**触发点击手势——
 * `combinedClickable` 的长按会一直吞事件到手指抬起，拖拽的那套手势收不到移动，
 * 表现就是「长按之后列表纹丝不动」。两者都给默认值，其余页面照旧。
 *
 * 标题用 [ScrollingTitleText] 而不是裸 `Text`：放不下的长文件名会横向滚动。
 * 「滚不滚」「谁滚」全在那个组件内部决定（开关在设置里、当前播哪一条在
 * `LocalTitleScrollState` 里）。但「这一行是哪一页的行」它猜不出来 ——
 * 同一个组件被四个页面用，所以 [page] 必须由调用方传下来，
 * 否则「在媒体库把这一页点名成全部滚动」对一个从播放列表冒出来的行也会生效。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MediaEntryRow(
    entry: MediaEntry,
    page: TitleScrollPage,
    selected: Boolean = false,
    selectionMode: Boolean = false,
    supporting: String? = null,
    containerColor: Color? = null,
    onClick: () -> Unit = {},
    onLongClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Surface(
        color = containerColor ?: if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surface
        },
        modifier = Modifier.fillMaxWidth().then(
            // 默认（不传长按）用普通 clickable：`combinedClickable` 即使长按回调是
            // 空的也会装一个长按检测，而那东西和「长按拖动」是同一个手势，
            // 谁先认领谁就吃掉另一个。两种手势只能装一种。
            if (onLongClick == null) {
                Modifier.clickable(onClick = onClick)
            } else {
                Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
            },
        ),
    ) {
        ListItem(
            headlineContent = {
                ScrollingTitleText(
                    text = entry.displayTitle().string(),
                    entryId = entry.id,
                    page = page,
                    // 多选时勾上的那些也算「用户在看的这一条」：它们的标题当场变成
                    // 他要确认的对象，结果只剩一个省略号就只能点进去看。
                    selected = selected,
                )
            },
            supportingContent = {
                Text(
                    // 库里读不到艺术家/专辑时退回类型名（「音频」/「视频」）：
                    // 空白副标题会让整行看起来像加载失败。
                    text = supporting ?: entry.subtitle.ifBlank { entry.kind.label() },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leadingContent = {
                if (selectionMode) {
                    // onCheckedChange = null：点勾选框和点整行必须是同一个动作，
                    // 否则会出现「点空白处进多选、点勾选框没反应」这种不一致。
                    Checkbox(checked = selected, onCheckedChange = null)
                } else {
                    // 封面槽位。取不到封面（内嵌封面、损坏的文件、非本地来源）时
                    // 它自己会退回到下面这个类型图标，所以这一行不用管「有没有图」——
                    // 这也是 [ArtworkImage] 把图标垫在底层的原因：
                    // 列表滚动时一行会经历「无图 → 有图」，垫着的图标让这个过渡
                    // 只表现为图片淡入，而不是先闪一块空白。
                    ArtworkImage(
                        request = ArtworkSourceRules.requestFor(entry),
                        fallbackIcon = entry.kind.icon,
                        contentDescription = entry.kind.label(),
                        modifier = Modifier.size(ArtworkSizes.LIST),
                        shape = ArtworkSizes.LIST_SHAPE,
                        fallbackIconSize = ArtworkSizes.LIST_ICON,
                    )
                }
            },
            trailingContent = trailing ?: { EntryDuration(entry) },
        )
    }
}

/**
 * 时长。时长未知时**不显示** `00:00`：那会被读成「这条是空文件」，
 * 而时长缺失其实是常态（有些容器不在 MediaStore 里存时长）。
 */
@Composable
internal fun EntryDuration(entry: MediaEntry) {
    if (entry.durationMs <= 0L) return
    Text(
        text = TimeFormat.clock(entry.durationMs),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * 空状态。
 *
 * 三种页面（没有媒体、没有播放列表、没有最近播放）共用一份版式：
 * 图标 + 标题 + 说明 + 可选的行动按钮。**行动按钮必须可选**——
 * 「最近播放是空的」这件事没有任何按钮能让它变得非空，
 * 硬塞一个「去媒体库」的按钮其实是在解决另一个页面的问题。
 */
@Composable
internal fun EmptyState(
    icon: ImageVector,
    title: String,
    description: String,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 16.dp),
        )
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (actionLabel != null) {
            Button(onClick = onAction, modifier = Modifier.padding(top = 24.dp)) {
                Text(actionLabel)
            }
        }
    }
}

/** 一行里两个元素并排时的间距。放在这里是为了三个页面用同一个值。 */
internal val EntryRowTrailingSpacing = 4.dp

/**
 * 多选集合存成一个 list 才能进 `rememberSaveable`（`Set` 不是可保存类型）。
 *
 * 存在这里而不是某个页面里：媒体库页和浏览页的选中集合是同一个东西，
 * 两个页面各写一份 saver，迟早会有一边忘了处理空集（restore 出一个 `null`）。
 */
internal val MEDIA_SELECTION_SAVER = listSaver<List<String>, String>(
    save = { it },
    restore = { it },
)

/**
 * 多选时的操作条。
 *
 * 标题位置放「已选 N 项」，返回图标当「退出多选」——
 * 用户按下返回键的直觉就是「取消当前这个状态」，没必要为它单独发明一个按钮。
 *
 * 媒体库页、最近播放页和浏览页共用这一条：三个页面上的手势、图标、文案完全一样，
 * 而复制一份的代价是以后加一个动作时会漏掉其中一边。
 *
 * [favoriteAll] 只说「选中项是不是全都已收藏」，用来决定星标是实心还是空心：
 * 空心的意思是「点下去会收藏」，实心的意思是「点下去会取消」。同一个按钮做两件事
 * 必须先在视觉上说出来，否则用户以为自己在收藏，实际取消了。
 *
 * [onAddToQueue] 只有浏览页真的接了（那儿有“正在听一首、同时整理目录”的场景）。
 * 媒体库页与最近播放页不传，默认空动作——但按钮**照样不画第二个**：这三个页面
 * 共用同一个图标排布，多一个少一个会让“同样的动作在不同页位置不同”。所以它是
 * 可选参数而不是按页面分支。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SelectionTopBar(
    count: Int,
    allSelected: Boolean,
    onExit: () -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onFavorite: () -> Unit,
    onPlay: () -> Unit,
    favoriteAll: Boolean = false,
    /** 传 null = 这个页面不提供“加入队列”（操作条上不画它）。 */
    onAddToQueue: (() -> Unit)? = null,
) {
    TopAppBar(
        title = { Text(stringResource(R.string.msp_library_selection_count, count)) },
        navigationIcon = {
            IconButton(onClick = onExit) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.msp_library_exit_selection),
                )
            }
        },
        actions = {
            IconButton(onClick = if (allSelected) onClearSelection else onSelectAll) {
                if (allSelected) {
                    Icon(
                        imageVector = Icons.Outlined.Deselect,
                        contentDescription = stringResource(R.string.msp_library_clear_selection),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.SelectAll,
                        contentDescription = stringResource(R.string.msp_library_select_all),
                    )
                }
            }
            IconButton(onClick = onAddToPlaylist) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.PlaylistAdd,
                    contentDescription = stringResource(R.string.msp_library_add_to_playlist),
                )
            }
            IconButton(onClick = onFavorite) {
                Icon(
                    imageVector = if (favoriteAll) Icons.Outlined.Star else Icons.Outlined.StarBorder,
                    contentDescription = stringResource(
                        if (favoriteAll) R.string.msp_favorites_remove else R.string.msp_favorites_add,
                    ),
                )
            }
            // 队列放在“播放”旁边：两个都是“要不要现在放”的决定，
            // 一个换成这一批、一个排在正在听的那条后面。放得太远会被当成又一种收藏。
            if (onAddToQueue != null) {
                IconButton(onClick = onAddToQueue) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.QueueMusic,
                        contentDescription = stringResource(R.string.msp_library_add_to_queue),
                    )
                }
            }
            IconButton(onClick = onPlay) {
                Icon(
                    imageVector = Icons.Outlined.PlayArrow,
                    contentDescription = stringResource(R.string.msp_library_play_selection),
                )
            }
        },
    )
}

/** 把「时长 + 自定义按钮」拼成一个 trailing 组合。 */
@Composable
internal fun EntryTrailing(content: @Composable () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(EntryRowTrailingSpacing),
        content = { content() },
    )
}

/**
 * 提示条。
 *
 * 两种性质完全不同的提示共用这个外观，**区别只在 [onDismiss]**：
 *
 * - **警告类**（权限不全 / 扫描被截断 / 播放列表里有失效条目）**不给关闭**。
 *   它们说的是「现在有一件事不对」，关掉之后用户就再也看不到唯一的线索，
 *   看到的是一个**看起来完整**的列表，会以为文件丢了，而实际上它们只是
 *   被权限或层级限制挡在了扫描之外。
 * - **说明类**（怎么浏览、怎么拖动排序）传 [onDismiss]。看过一遍就够了，
 *   关掉之后由 `HintSettingsRepository` 记住，下次不再出现。
 */
@Composable
internal fun Banner(
    icon: ImageVector,
    text: String,
    container: Color,
    content: Color,
    /** 传 null = 不可关闭（警告类）。传一个动作 = 说明类，右上角出现关闭按钮。 */
    onDismiss: (() -> Unit)? = null,
) {
    Surface(color = container, contentColor = content, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(start = 16.dp, top = 10.dp, end = 4.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(imageVector = icon, contentDescription = null)
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                // 有关闭按钮时文字必须让出宽度，否则长文案会把按钮挤出屏幕
                // （英文的提示句比中文长将近一倍）。
                modifier = if (onDismiss == null) Modifier else Modifier.weight(1f),
            )
            if (onDismiss != null) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.msp_library_hint_dismiss),
                    )
                }
            }
        }
    }
}

/**
 * 类型名。写成 `@Composable` 函数而不是 `val`：文案在资源里，只能在组合期解析。
 */
@Composable
internal fun MediaKind.label(): String = stringResource(
    when (this) {
        MediaKind.AUDIO -> R.string.msp_library_kind_audio
        MediaKind.VIDEO -> R.string.msp_library_kind_video
        MediaKind.UNKNOWN -> R.string.msp_library_kind_media
    },
)

/**
 * 类型图标。
 *
 * 现在它是 [ArtworkImage] 的**回退图标**，不再是封面的替代品：
 * 能不能拿到真封面由 `core:data` 的取图仓库决定（内嵌封面、视频抽帧、磁盘缓存），
 * 这里只负责「真的没有图的时候画什么」。
 * 图标至少能回答「这条是音频还是视频」，而一个永远空着的占位图什么都回答不了。
 */
internal val MediaKind.icon: ImageVector
    get() = when (this) {
        MediaKind.VIDEO -> Icons.Outlined.Movie
        MediaKind.AUDIO, MediaKind.UNKNOWN -> Icons.Outlined.MusicNote
    }

/**
 * 封面的尺寸规格。
 *
 * 只存在于界面层：`ArtworkLoader` 一律出 512 长边的图，用多大的框显示是
 * 调用方的事（而且同一个磁盘文件要同时服务列表里的小方框和播放页的大圆图，
 * 尺寸进缓存键的话它们就各存一份了）。
 */
internal object ArtworkSizes {

    /** 列表行左槽的宽高。比 Material 默认的 40dp 图标位略大，正好装满不挤文字。 */
    val LIST = 44.dp

    /** 小圆角方框：方形封面裁成圆角比正圆多留住一圈画面，行列对齐也更整齐。 */
    val LIST_SHAPE = RoundedCornerShape(6.dp)

    /** 回退图标在 44dp 框里的尺寸，沿用列表图标的视觉重量。 */
    val LIST_ICON = 22.dp

    /** 网格视图的封面是整格大小，回退图标也得跟着变大，否则一格中央一个小音符。 */
    val TILE_ICON = 32.dp
}
