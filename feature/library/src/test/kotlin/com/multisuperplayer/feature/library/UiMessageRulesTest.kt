package com.multisuperplayer.feature.library

import com.multisuperplayer.core.model.text.MspText
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 一次性提示「消费掉」的判定。
 *
 * 这一份能单测，而 `SnackbarHostState.showSnackbar`（连同它被切标签取消的那条路径）
 * 不能（本模块没有 `compose-ui-test`），所以判定搬到了纯函数里：界面只负责
 * 「问一句能不能清 / 清一下」。两个方向都必须钉住：
 *
 * - 该清的没清 ⇒ 切回浏览标签时旧提示反复重放（就是本次修的 bug）；
 * - 不该清的清了 ⇒ 显示期间新来的那条被吃掉，用户以为第二次点击没生效。
 */
class UiMessageRulesTest {

    private fun message(nonce: Long, text: String = "已收藏 1 项") =
        UiMessage(text = MspText.Plain(text), nonce = nonce)

    @Test
    fun `还是刚才显示的那一条时清空`() {
        assertTrue(UiMessageRules.shouldClear(message(7), shownNonce = 7))
    }

    @Test
    fun `状态已经被清空时什么都不用做`() {
        // `showSnackbar` 返回之前可能已经被页面销毁兜底清过一次，重复清不算问题，
        // 但判定要说「不用清」，免得调用方以为状态里有东西。
        assertFalse(UiMessageRules.shouldClear(null, shownNonce = 7))
    }

    @Test
    fun `显示期间来了新提示时不能把新的那条吃掉`() {
        // 第 7 条正在显示，用户又操作了一次（第 8 条）。第 7 条结束时若无条件置空，
        // 第 8 条就永远不会出现——「第二次点击没反应」。
        assertFalse(UiMessageRules.shouldClear(message(8), shownNonce = 7))
    }

    @Test
    fun `序号是唯一依据，文案相同也照常判定`() {
        val shown = message(7)
        val next = message(8)
        // 两条文案完全相等（「已加入 3 项」连点两次），只有序号不同。
        assertFalse(UiMessageRules.shouldClear(next, shownNonce = shown.nonce))
        assertTrue(UiMessageRules.shouldClear(shown, shownNonce = shown.nonce))
    }

    @Test
    fun `旧提示迟到结束时不能清掉更新的那条`() {
        // 页面重建后重新显示的是第 9 条，而第 7 条所在的那个 effect 才刚被取消并走到
        // finally —— 它不能按自己的序号清空当前状态。
        assertFalse(UiMessageRules.shouldClear(message(9), shownNonce = 7))
    }
}
