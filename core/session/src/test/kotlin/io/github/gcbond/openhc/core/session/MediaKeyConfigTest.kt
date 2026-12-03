package io.github.gcbond.openhc.core.session

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 媒体键开关从会话配置原样带进投屏层配置，默认关。测试数据都是合成值。 */
class MediaKeyConfigTest {

    @Test
    fun mediaKeysReachTheProjectionLayer() {
        val on = Synthetic.config(mediaKeyInput = true)
        assertTrue(on.mediaKeyInput)
        assertTrue(on.hisightConfig().mediaKeyInput)
        assertFalse(on.hisightConfig().keyInput, "媒体键不打开严格的按键能力")

        val off = Synthetic.config()
        assertFalse(off.hisightConfig().mediaKeyInput)
    }
}
