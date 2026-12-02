package com.multisuperplayer.core.player

import androidx.media3.common.Player
import com.multisuperplayer.core.player.PlaybackStartRules.Action
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「按下播放」的准备动作。
 *
 * 这一组的重点是两条**空操作**：`STATE_IDLE` 与 `STATE_ENDED` 上直接 `play()`
 * 什么都不会发生，而症状（按了没反应、也不报错）离成因足够远，
 * 所以每个分支都得有一个用例钉住。
 */
class PlaybackStartRulesTest {

    private fun actionOf(state: Int, count: Int, queueSize: Int) =
        PlaybackStartRules.actionFor(state, count, queueSize)

    @Test
    fun `就绪状态下直接播放`() {
        assertEquals(Action.Play, actionOf(Player.STATE_READY, 3, 3))
    }

    @Test
    fun `缓冲中也算内核已经在动，直接播放`() {
        assertEquals(Action.Play, actionOf(Player.STATE_BUFFERING, 3, 3))
    }

    @Test
    fun `内核停在 idle 且有媒体项时必须先 prepare`() {
        // 这条就是「按播放没反应」的成因：play() 在 IDLE 上是空操作。
        assertEquals(Action.PrepareThenPlay, actionOf(Player.STATE_IDLE, 3, 3))
    }

    @Test
    fun `播到结尾时先回到开头`() {
        assertEquals(Action.SeekThenPlay, actionOf(Player.STATE_ENDED, 3, 3))
    }

    @Test
    fun `内核丢了媒体项但队列还在时重新装载`() {
        assertEquals(Action.ReloadThenPlay, actionOf(Player.STATE_IDLE, 0, 3))
        assertEquals(Action.ReloadThenPlay, actionOf(Player.STATE_ENDED, 0, 1))
    }

    @Test
    fun `两边都空时什么都不做`() {
        assertEquals(Action.Ignore, actionOf(Player.STATE_IDLE, 0, 0))
    }

    @Test
    fun `只有一条的队列同样适用准备规则`() {
        assertEquals(Action.PrepareThenPlay, actionOf(Player.STATE_IDLE, 1, 1))
        assertEquals(Action.SeekThenPlay, actionOf(Player.STATE_ENDED, 1, 1))
    }

    @Test
    fun `内核持有的媒体项比分队长时按内核状态走，不重新装载`() {
        // 理论上不会发生；一旦发生说明两边记账已经错位，此时重新装载会把内核
        // 真正的播放列表覆盖掉，所以这里只按状态走、让用户看到现象。
        assertEquals(Action.Play, actionOf(Player.STATE_READY, 5, 2))
        assertEquals(Action.PrepareThenPlay, actionOf(Player.STATE_IDLE, 5, 2))
    }

    @Test
    fun `每个分支都至少被一个输入命中`() {
        val hits = setOf(
            actionOf(Player.STATE_READY, 1, 1),
            actionOf(Player.STATE_IDLE, 1, 1),
            actionOf(Player.STATE_ENDED, 1, 1),
            actionOf(Player.STATE_IDLE, 0, 1),
            actionOf(Player.STATE_IDLE, 0, 0),
        )
        assertEquals(Action.entries.toSet(), hits)
    }
}
