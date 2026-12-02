package com.multisuperplayer.feature.library

import com.multisuperplayer.core.model.text.MspText

/**
 * 一条**一次性**的提示（Snackbar）。
 *
 * [nonce] 看起来多余，实际是必需的：只把文案放进状态时，用户连着两次「加入 N 项」
 * 会得到两个**结构相等**的状态，Compose 的 `LaunchedEffect(text)` 认为 key 没变，
 * 第二次的提示就再也不显示了。所以让每一次事件都带上一个只增不减的序号，
 * 界面拿它当 key。
 *
 * 放在自己的文件里而不是挂在某个 ViewModel 上：媒体库页和浏览页都会发这种提示，
 * 谁「拥有」这个类型都不合适。
 */
data class UiMessage(val text: MspText, val nonce: Long)

/**
 * 一次性提示的**消费**规则。
 *
 * 「显示一次」这件事光靠 `nonce` 当 key 还不够：`nonce` 只能保证**同一个页面实例**
 * 不会漏掉第二条相同的文案，它管不了「页面被销毁又重建」。
 *
 * 浏览页的 ViewModel 是**Activity 作用域**的（v1.4.11 起挂在 `MspAppScaffold` 上，
 * 为了保住浏览路径），它活过页面的销毁/重建；而提示只是 `StateFlow` 里的一个值，
 * 没人清就一直在。于是「收藏一个项目 → 切到别的标签 → 再切回浏览」会看到那条
 * 「已收藏 N 项」再放一遍，怎么切都放，直到进程重启 —— 正是这个 bug。
 *
 * 消费就是把它置空；但置空之前必须确认「现在这条还是我刚才显示的那一条」，
 * 因为提示被真正消费的时机在 `showSnackbar` 返回之后（甚至是被取消之后的
 * `finally` 里），这期间完全可能已经发布了**下一条**提示，无条件置空会把新的那条
 * 一起吃掉（表现为「第二次点击没反应」）。
 */
internal object UiMessageRules {
    /**
     * @param current 状态里当前那条提示（可能已经被别人改过）。
     * @param shownNonce 界面刚刚显示完的那条的序号。
     * @return 是否可以把状态置空。
     */
    fun shouldClear(current: UiMessage?, shownNonce: Long): Boolean =
        current != null && current.nonce == shownNonce
}
