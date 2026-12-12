package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.BuzzLink
import com.cruxcoach.communityclient.BuzzLinks
import com.cruxcoach.communityclient.ChannelType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommunityLinksTest {
    private val here = "9b353519-f4fe-4757-aef4-bec6cc0ae54c"
    private val other = "25c301df-eb4f-5c91-86d9-8f451b237904"
    private val forum = "1f2e3d4c-0000-4000-8000-000000000001"
    private val loadedId = "ab".repeat(32)
    private val unloadedId = "ef".repeat(32)
    private val root = "cd".repeat(32)
    private val types = mapOf(here to ChannelType.STREAM, other to ChannelType.STREAM, forum to ChannelType.FORUM)

    private fun route(url: String) = routeBuzzLink(BuzzLinks.parse(url), here, setOf(loadedId)) { types[it] }

    @Test
    fun roomLinks() {
        assertEquals(LinkTarget.OpenRoom(other, "stream"), route("buzz://channel/$other"))
        assertEquals(LinkTarget.OpenRoom(forum, "forum"), route("buzz://channel/$forum"))
        assertEquals("an unknown room opens as a stream room", LinkTarget.OpenRoom("0b353519-f4fe-4757-aef4-bec6cc0ae54c", "stream"), route("buzz://channel/0b353519-f4fe-4757-aef4-bec6cc0ae54c"))
        assertEquals("the room on screen", LinkTarget.Here, route("buzz://channel/$here"))
    }

    @Test
    fun messageLinks() {
        assertEquals(LinkTarget.ScrollTo(loadedId), route("buzz://message?channel=$here&id=$loadedId"))
        assertEquals(LinkTarget.ScrollTo(loadedId), route("buzz://channel/$here/$loadedId"))
        assertEquals("not loaded here: stay", LinkTarget.Here, route("buzz://message?channel=$here&id=$unloadedId"))
        assertEquals(LinkTarget.OpenRoom(other, "stream", unloadedId), route("buzz://message?channel=$other&id=$unloadedId"))
        assertEquals(LinkTarget.OpenRoom(other, "stream", loadedId), route("buzz://channel/$other/$loadedId"))
        assertEquals(LinkTarget.OpenThread(other, "stream", root), route("buzz://message?channel=$other&id=$unloadedId&thread=$root"))
        assertEquals(LinkTarget.OpenThread(here, "stream", root), route("buzz://message?channel=$here&id=$loadedId&thread=$root"))
        assertEquals("thread = the message itself", LinkTarget.ScrollTo(loadedId), route("buzz://message?channel=$here&id=$loadedId&thread=$loadedId"))
    }

    @Test
    fun unknownForms_doNothingHarmful() {
        listOf("buzz://join?relay=wss://x.example&code=1", "buzz://settings", "buzz://channel/../../etc", "buzz://message?channel=$here").forEach {
            assertEquals(it, LinkTarget.Unsupported, route(it))
        }
    }

    @Test
    fun labels_nameKnownRooms() {
        val names = mapOf(other to "welcome-everyone")
        assertEquals("#welcome-everyone", buzzLinkLabel(BuzzLink.Channel(other), names))
        assertEquals("#welcome-everyone · ababab", buzzLinkLabel(BuzzLink.Message(other, loadedId), names))
        assertEquals("#welcome-everyone · ababab", buzzLinkLabel(BuzzLink.Channel(other, loadedId), names))
        assertNull(buzzLinkLabel(BuzzLink.Channel(here), names))
        assertNull(buzzLinkLabel(BuzzLink.Invalid, names))
    }

    @Test
    fun markdownSource_linksBuzzAddresses_andLoadsNoImage() {
        val source = communityMarkdownSource(
            "Hi! Say hello in buzz://channel/$other and read https://example.org/guide ![x](https://tracker.example/p.png)",
            mapOf(other to "welcome-everyone"),
        )
        assertTrue(source, source.contains("[\\#welcome\\-everyone](buzz://channel/$other)"))
        assertTrue(source, source.contains("https://example.org/guide"))
        assertFalse(source, source.contains("!["))
        assertTrue(source, source.contains("[x](https://tracker.example/p.png)"))
    }

    /** In a thread: its own replies scroll; this room, or a message of it outside the thread, opens the room. */
    @Test
    fun threadLinks() {
        fun inThread(url: String) = routeInThread(BuzzLinks.parse(url), here, root, setOf(loadedId, root)) { types[it] }
        assertEquals(LinkTarget.ScrollTo(loadedId), inThread("buzz://message?channel=$here&id=$loadedId&thread=$root"))
        assertEquals("a reply of this thread not loaded: stay", LinkTarget.Here, inThread("buzz://message?channel=$here&id=$unloadedId&thread=$root"))
        assertEquals("the head", LinkTarget.ScrollTo(root), inThread("buzz://message?channel=$here&id=$root"))
        assertEquals(LinkTarget.OpenRoom(here, "stream", unloadedId), inThread("buzz://message?channel=$here&id=$unloadedId"))
        assertEquals(LinkTarget.OpenRoom(here, "stream"), inThread("buzz://channel/$here"))
        assertEquals(LinkTarget.OpenThread(here, "stream", loadedId), inThread("buzz://message?channel=$here&id=$unloadedId&thread=$loadedId"))
        assertEquals(LinkTarget.OpenRoom(forum, "forum"), inThread("buzz://channel/$forum"))
        assertEquals(LinkTarget.Unsupported, inThread("buzz://settings"))
    }
}
