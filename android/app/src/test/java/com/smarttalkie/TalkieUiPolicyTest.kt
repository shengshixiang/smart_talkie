package com.smarttalkie

import org.junit.Assert.*
import org.junit.Test

class TalkieUiPolicyTest {
    private val ready = TalkieUiInput(listening = true, connected = true, mediaReady = true,
        permission = true, focus = true, listeners = 1)

    @Test fun prototypeSizesRemainSingleScreenInBothOrientations() {
        // Insets already removed, including the 320 × 568 small prototype.
        listOf(320 to 496, 390 to 752, 720 to 948, 568 to 248, 824 to 318, 1024 to 644).forEach { (w,h) ->
            val layout = TalkieLayout.of(w,h)
            if (h >= 280) assertFalse("$w × $h", layout.scroll)
            assertEquals(w > h && w >= 480, layout.wide)
            assertEquals(minOf(w,h) >= 600, layout.tablet)
        }
        assertFalse(TalkieLayout.of(320,496).scroll)
        assertFalse(TalkieLayout.of(568,268).scroll)
        assertTrue(TalkieLayout.of(568,268).wide)
        assertTrue(TalkieLayout.of(568,268).compact)
        assertEquals(38, TalkieLayout.of(568,268).avatar)
        assertFalse(TalkieLayout.of(568,248).scroll)
        assertTrue(TalkieLayout.of(320,496,1.6f).scroll)
        assertFalse(TalkieLayout.of(568,320,1.5f).wide)
    }

    @Test fun largeFontsAndKeyboardHaveAnExplicitOverflowFallback() {
        assertTrue(TalkieLayout.of(320,280).scroll)
        assertTrue(TalkieLayout.of(824,230).scroll)
        assertTrue(TalkieLayout.of(390,752,2f).scroll)
        assertTrue(TalkieLayout.of(720,948).pttLimit > TalkieLayout.of(320,496).pttLimit)
    }

    @Test fun offNeverRequestsMicrophoneEvenWhenPermissionIsMissing() {
        val mode = talkieMode(ready.copy(listening = false, permission = false))
        assertEquals(TalkieMode.OFF, mode)
        assertEquals(MainButtonAction.LISTEN, mainButtonAction(mode))
        assertEquals("开启收听", mode.label)
    }

    @Test fun receivingDoesNotRequestPermissionOrRetryMicrophone() {
        listOf(ready.copy(receiving = true, permission = false), ready.copy(receiving = true, micUnavailable = true)).forEach {
            val mode = talkieMode(it)
            assertEquals(TalkieMode.RECEIVING, mode)
            assertEquals(MainButtonAction.NONE, mainButtonAction(mode))
        }
    }

    @Test fun listenOnlyDoesNotPromptWhileConnectingOrWaitingForIncomingAudio() {
        val listener = ready.copy(permission = false)
        assertEquals(TalkieMode.CONNECTING, talkieMode(listener.copy(mediaReady = false)))
        assertEquals(TalkieMode.RECONNECTING, talkieMode(listener.copy(mediaReady = false, reconnecting = true)))
        assertEquals(TalkieMode.WAITING_AUDIO, talkieMode(listener.copy(holder = true)))
        assertEquals(TalkieMode.INTERRUPTED, talkieMode(listener.copy(focus = false, receiving = true)))
        assertEquals(TalkieMode.MICROPHONE, talkieMode(listener.copy(listeners = 0)))
    }

    @Test fun microphonePermissionAndInitializationFailureRemainDifferentStates() {
        assertEquals(TalkieMode.MICROPHONE, talkieMode(ready.copy(permission = false, micUnavailable = true)))
        assertEquals(TalkieMode.MIC_UNAVAILABLE, talkieMode(ready.copy(micUnavailable = true)))
        assertEquals(MainButtonAction.MICROPHONE, mainButtonAction(TalkieMode.MICROPHONE))
        assertEquals(MainButtonAction.RETRY, mainButtonAction(TalkieMode.MIC_UNAVAILABLE))
        assertEquals(MicrophoneAction.REQUEST, microphoneAction(false,false,false))
        assertEquals(MicrophoneAction.REQUEST, microphoneAction(false,true,true))
        assertEquals(MicrophoneAction.SETTINGS, microphoneAction(false,true,false))
        assertEquals(MicrophoneAction.NONE, microphoneAction(true,true,false))
        assertEquals(MicrophoneAction.RETRY, microphoneAction(true,true,false,true))
    }

    @Test fun pendingAndActiveFloorStatesTakePrecedenceOverOtherHints() {
        assertEquals(TalkieMode.TRANSMITTING, talkieMode(TalkieUiInput(transmitting = true, requesting = true)))
        assertEquals(TalkieMode.REQUESTING, talkieMode(TalkieUiInput(requesting = true)))
        assertEquals(MainButtonAction.NONE, mainButtonAction(TalkieMode.REQUESTING))
        assertEquals(MainButtonAction.NONE, mainButtonAction(TalkieMode.TRANSMITTING))
    }

    @Test fun connectionAndAudioReadinessNeverClaimThatSoundIsBeingReceived() {
        assertEquals(TalkieMode.CONNECTING, talkieMode(ready.copy(connected = false)))
        assertEquals(TalkieMode.RECONNECTING, talkieMode(ready.copy(connected = false, reconnecting = true)))
        assertEquals(TalkieMode.CONNECTING, talkieMode(ready.copy(mediaReady = false)))
        assertEquals(TalkieMode.WAITING_AUDIO, talkieMode(ready.copy(holder = true)))
        assertEquals(TalkieMode.ALONE, talkieMode(ready.copy(listeners = 0)))
        assertEquals(TalkieMode.INTERRUPTED, talkieMode(ready.copy(focus = false)))
        assertEquals(TalkieMode.READY, talkieMode(ready))
        assertEquals("未收听", connectionLabel(false,true,true,true))
        assertEquals("离线", connectionLabel(true,false,false,true))
        assertEquals("连接中", connectionLabel(true,true,false,false))
        assertEquals("已连接", connectionLabel(true,true,true,false))
    }

    @Test fun anOldGestureCannotAcquireANewClickAction() {
        TalkieMode.entries.forEach { start -> TalkieMode.entries.forEach { current ->
            if (start != current) assertEquals("$start to $current", MainButtonAction.NONE, completeMainClick(start,current,true))
            assertEquals(MainButtonAction.NONE, completeMainClick(start,current,false))
        } }
        assertEquals(MainButtonAction.NONE, completeMainClick(TalkieMode.READY,TalkieMode.READY,true))
        assertEquals(MainButtonAction.LISTEN, completeMainClick(TalkieMode.OFF,TalkieMode.OFF,true))
        assertEquals(MainButtonAction.NONE, completeMainClick(TalkieMode.OFF,TalkieMode.OFF,true,uninterrupted = false))
    }

    @Test fun roundPttCancelsCornersAndReleasesOutsideItsCircularEdge() {
        assertTrue(insidePtt(100f,100f,200,200))
        assertTrue(insidePtt(100f,0f,200,200))
        assertFalse(insidePtt(0f,0f,200,200))
        assertFalse(insidePtt(201f,100f,200,200))
        assertFalse(insidePtt(-1f,100f,200,200))
        assertFalse(insidePtt(100f,201f,200,200))
    }

    @Test fun routineGuidanceIsSilentAndExceptionsStayVisible() {
        assertNull(conciseNotice(""))
        assertNull(conciseNotice("先开启收听，与家人连上线"))
        assertNull(conciseNotice("收听中，按住大按钮说话"))
        listOf("正在登录…", "登录成功，请主动开启收听", "正在连接家庭频道…", "收听已停止", "已退出当前账号").forEach { assertNull(conciseNotice(it)) }
        assertEquals("麦克风未开启，仍可收听", conciseNotice("未允许麦克风，仍可收听家人"))
        assertEquals("麦克风不可用，点击重试", conciseNotice("麦克风无法启动，请检查权限并重试"))
        assertEquals("协议版本不兼容，请更新客户端后重试", conciseNotice("协议版本不兼容，请更新客户端后重试"))
    }
}
