package com.multisuperplayer.feature.library

import com.multisuperplayer.core.data.browser.BrowserContent
import com.multisuperplayer.core.data.browser.BrowserTrail

/**
 * 「手上这批目录内容，是不是当前这个位置的」。
 *
 * ## 为什么需要一条规则来回答这么傻的问题
 *
 * `BrowseViewModel.uiState` 是**五路 `combine`**，其中两条来自不同的时间线：
 *
 * - `nav`：`trail` 是 `MutableStateFlow`，用户点一下**立刻**就是新目录；
 * - `snapshot`：目录内容是 `nav.flatMapLatest { listing(...) }`，换目录要跑完
 *   `flatMapLatest` 才会产出新的 `BrowseSnapshot`。在这之前 `combine` 手上拿到的
 *   还是**上一个目录的那一份**（`shareIn(replay = 1)` 更是会把它当最新值留着）。
 *
 * 于是「切目录的那一瞬间」这两个输入必然错开：`trail` 已经是新的，`content` 还是旧的。
 * 把它们直接拼进 [BrowseUiState] 就得到一个**并不存在的组合**——界面拿到的是
 * 「新目录的 `ref` + 旧目录的条目」。
 *
 * ## 那个组合造成的不是画面问题，而是**滚动位置被永久改坏**
 *
 * `DirectoryList` 恢复位置时按当前条目数夹一下（`clampTo(entries.size)`），并把
 * 「恢复后的位置」当成用户真实位置写回去。拿旧目录的条目去夹新目录的位置，
 * 夹出来的值看起来完全合理（不是 0、不是越界），于是：
 *
 * 1. 从 60 项的父目录进 8 项的子目录，子目录会被记上父目录的行号（越界值）；
 * 2. 反过来从子目录返回父目录时，父目录记得的 30 会被按子目录的 8 项夹成 5，
 *    并且**当场覆盖**掉父目录真正的记录。
 *
 * 这就是「滚动状态记录偶尔失效」的来源——失效与否取决于那一帧有没有把错配的组合
 * 画出来，也就是用户点得够不够快（`Loading` 那一帧被合并掉时更容易撞上）。
 * 它也和「看起来只是偶尔」完全吻合：慢一点操作时 `Loading` 帧正常渲染，
 * 错配的组合根本没被观察到。
 *
 * ## 所以这里的选择是「宁可不显示」
 *
 * 内容不属于当前位置时一律换成 [BrowserContent.Loading]（界面画一个转圈），
 * 而不是把旧目录的条目顶上去。代价是切目录多一帧转圈——而这本来就是
 * `browser.listing` 真正在做的事（它第一行就发 `Loading`）。
 *
 * 单独抽成一个对象而不是就地写个 `if`：`feature:library` 没有 `compose-ui-test`，
 * 组合层测不了，**能测的只有抽出来的纯函数**（同一个理由见 [BrowserScrollMemory]）。
 */
internal object BrowseContentRules {

    /**
     * @param wanted 导航栈此刻给的位置（`BrowseUiState.trail` 的来源）；null = 停在来源清单。
     * @param shownTrail 这批内容是为哪个位置列的；null = 来源清单那一档。
     * @return 这批内容能不能显示在 [wanted] 上。
     */
    fun mayShow(wanted: BrowserTrail?, shownTrail: BrowserTrail?): Boolean {
        // 用 `current.ref` 而不是整个 trail：同一个目录可以从不同层级走到
        // （`Download/电影` 与从收藏夹直达），面包屑不同不代表内容不同。
        // 反过来也不能比 `label`——卷名/目录名可改，`ref` 才是身份。
        return wanted?.current?.ref == shownTrail?.current?.ref
    }

    /**
     * 界面最终该显示的内容。
     *
     * 错配时返回 [BrowserContent.Loading]，**不返回** `shownContent` 的兜底版本：
     * 这里的每一帧都会被 [DirectoryList] 当成真事（写滚动位置、决定列表实例要不要重建），
     * 「先显示错的、稍后再对」在这个页面是有副作用的。
     */
    fun contentFor(
        wanted: BrowserTrail?,
        shownTrail: BrowserTrail?,
        shownContent: BrowserContent,
    ): BrowserContent = if (mayShow(wanted, shownTrail)) shownContent else BrowserContent.Loading
}
