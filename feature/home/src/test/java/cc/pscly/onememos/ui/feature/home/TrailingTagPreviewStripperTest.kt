package cc.pscly.onememos.ui.feature.home

import org.junit.Assert.assertEquals
import org.junit.Test

class TrailingTagPreviewStripperTest {
    @Test
    fun `strips inline trailing tags that are already shown as chips`() {
        val raw = "雨停了，窗台上的桂花被风吹落了一层，空气里都是微凉的甜味。 #日常"
        val stripped = TrailingTagPreviewStripper.strip(raw, listOf("日常"))
        assertEquals("雨停了，窗台上的桂花被风吹落了一层，空气里都是微凉的甜味。", stripped)
    }

    @Test
    fun `strips inline trailing tags immediately after Chinese punctuation without space`() {
        val raw = "雨停了，窗台上的桂花被风吹落了一层，空气里都是微凉的甜味。#日常"
        val stripped = TrailingTagPreviewStripper.strip(raw, listOf("日常"))
        assertEquals("雨停了，窗台上的桂花被风吹落了一层，空气里都是微凉的甜味。", stripped)

        val multi = "午后泡了一壶白茶，光线斜着穿过百叶窗落在书页上。#读书 #光影"
        val multiStripped = TrailingTagPreviewStripper.strip(multi, listOf("读书", "光影"))
        assertEquals("午后泡了一壶白茶，光线斜着穿过百叶窗落在书页上。", multiStripped)
    }

    @Test
    fun `strips multiple inline trailing tags`() {
        val raw = "午后泡了一壶白茶，光线斜着穿过百叶窗落在书页上。 #读书 #光影"
        val stripped = TrailingTagPreviewStripper.strip(raw, listOf("读书", "光影"))
        assertEquals("午后泡了一壶白茶，光线斜着穿过百叶窗落在书页上。", stripped)
    }

    @Test
    fun `strips trailing pure tag line`() {
        val raw = "第一段正文\n\n#产品思考 #设计 #心流"
        val stripped = TrailingTagPreviewStripper.strip(raw, listOf("产品思考", "设计", "心流"))
        assertEquals("第一段正文", stripped)
    }

    @Test
    fun `keeps original text when memo contains only tags`() {
        val raw = "#日常 #随记"
        val stripped = TrailingTagPreviewStripper.strip(raw, listOf("日常", "随记"))
        assertEquals(raw, stripped)
    }

    @Test
    fun `keeps mid-sentence tags untouched`() {
        val raw = "今天看了一本 #读书 相关的书，很有启发。"
        val stripped = TrailingTagPreviewStripper.strip(raw, listOf("读书"))
        assertEquals(raw, stripped)
    }

    @Test
    fun `keeps trailing tag if not in visibleTags`() {
        val raw = "记一笔 #隐藏标签"
        val stripped = TrailingTagPreviewStripper.strip(raw, listOf("日常"))
        assertEquals(raw, stripped)
    }
}
