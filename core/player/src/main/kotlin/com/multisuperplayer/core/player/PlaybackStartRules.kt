package com.multisuperplayer.core.player

import androidx.media3.common.Player

/**
 * 「按下播放」这一下究竟该让内核做什么。
 *
 * ## 为什么这件事需要一份单独的规则
 *
 * Media3 的 `play()` 只置 `playWhenReady`，它**不会**替你做 `prepare()`。
 * 所以「按了播放没反应」在两种内核状态上长得一模一样，成因却完全不同：
 *
 * - `STATE_IDLE`：内核手里有媒体项，但没有开始加载（解码失败、被 `stop()` 过、
 *   渲染器重建之后都会落到这里）。此时 `play()` 是纯粹的**空操作**——
 *   不报错、不打日志，界面上的按钮还会照常变一下再变回来。
 * - `STATE_ENDED`：上一首已经播完，内核停在结尾。此时 `play()` 同样是空操作，
 *   必须先 `seekToDefaultPosition()` 回到当前项开头。
 *
 * 本项目过去只在 `togglePlayPause()` 里判了 `STATE_ENDED`，`STATE_IDLE` 那条路
 * 完全没人管，于是出现了「清掉通知栏控制再回来按播放，怎么点都不出声，
 * 只能清空播放列表重新选一遍」——重新选走的是 `setQueue()`，那是**唯一**
 * 调 `prepare()` 的路径，所以它能把人救回来。这条 bug 的可见形态因此非常误导。
 *
 * ## 为什么写成纯函数
 *
 * 内核状态与媒体项数量都是普通整数，判定过程不碰 `Player` 实例，
 * 于是能在 JVM 单测里把每个分支单独钉住（本模块没有 `compose-ui-test`，
 * 播放器本身在单测里也造不出来）。
 */
object PlaybackStartRules {

    /** 一次「开始播放」在内核侧需要的准备动作。 */
    enum class Action {
        /** 没有可播的东西：什么都不做，连服务都不用起。 */
        Ignore,

        /** 内核已经就绪，`play()` 就够了。 */
        Play,

        /** 内核停在 `STATE_IDLE`：先 `prepare()`，否则 `play()` 是空操作。 */
        PrepareThenPlay,

        /** 上一次播到了结尾：先回到当前项开头，否则 `play()` 是空操作。 */
        SeekThenPlay,

        /** 内核里一条媒体项都没有、但队列还在：把队列重新交给内核再 prepare。 */
        ReloadThenPlay,
    }

    /**
     * @param playbackState 内核的 [Player.getPlaybackState]。
     * @param mediaItemCount 内核当前持有的媒体项数量（`player.mediaItemCount`）。
     * @param queueSize 我们自己记账的队列长度（`_queue`）。内核丢了媒体项时靠它兜底。
     */
    fun actionFor(playbackState: Int, mediaItemCount: Int, queueSize: Int): Action {
        if (mediaItemCount <= 0) {
            // 内核空、队列也空：真的没东西可播，别浪费一次 startService。
            return if (queueSize <= 0) Action.Ignore else Action.ReloadThenPlay
        }
        return when (playbackState) {
            Player.STATE_IDLE -> Action.PrepareThenPlay
            Player.STATE_ENDED -> Action.SeekThenPlay
            // BUFFERING / READY 都算「内核已经在动」，play() 即可。
            else -> Action.Play
        }
    }
}
