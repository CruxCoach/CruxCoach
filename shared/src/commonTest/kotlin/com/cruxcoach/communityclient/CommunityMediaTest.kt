package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.CHANNEL
import com.cruxcoach.communityclient.CommunityTestEvents.event
import com.cruxcoach.communityclient.CommunityTestEvents.id
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Which addresses count as the community's media, and what a message's `imeta` tags become. */
class CommunityMediaTest {
    private val endpoint = CommunityEndpoint("community.cruxcoach.org")
    private val hash = "0123456789abcdef".repeat(4)
    private val other = "fedcba9876543210".repeat(4)
    private val base = "https://community.cruxcoach.org/media/"
    private fun url(h: String = hash, ext: String = "png") = "$base$h.$ext"

    // ── Addresses ────────────────────────────────────────────────────────────

    @Test
    fun mediaUrl_exactFormOfTheJoinedHost() {
        assertEquals(MediaRef(url(), hash, "png"), CommunityMediaUrls.parse(url(), endpoint))
        assertEquals("mp4", CommunityMediaUrls.parse(url(ext = "mp4"), endpoint)?.ext)
        assertEquals("m4a", CommunityMediaUrls.parse(url(ext = "m4a"), endpoint)?.ext)
    }

    @Test
    fun mediaUrl_refusesEverythingElse() {
        val refused = listOf(
            "https://cdn.example.org/media/$hash.png",
            "http://community.cruxcoach.org/media/$hash.png",
            "https://community.cruxcoach.org:443/media/$hash.png",
            "https://community.cruxcoach.org:8443/media/$hash.png",
            "https://user@community.cruxcoach.org/media/$hash.png",
            "https://community.cruxcoach.org@evil.example/media/$hash.png",
            "https://community.cruxcoach.org.evil.example/media/$hash.png",
            "https://evilcommunity.cruxcoach.org/media/$hash.png",
            "https://COMMUNITY.cruxcoach.org/media/$hash.png",
            "${url()}?download=1",
            "${url()}#top",
            "${url()}/",
            "$base${hash.uppercase()}.png",
            "$base${hash.dropLast(1)}.png",
            "$base${hash}0.png",
            "$base$hash",
            "$base$hash.",
            "$base$hash.PNG",
            "$base$hash.thumb.jpg",
            "$base$hash.toolongext",
            "$base$hash.p-g",
            "$base../upload/$hash.png",
            "$base$hash.png/../../upload",
            "https://community.cruxcoach.org/media/%2e%2e/$hash.png",
            "https://community.cruxcoach.org/upload",
            "https://community.cruxcoach.org/upload/$hash.png",
            "https://community.cruxcoach.org/$hash.png",
            " ${url()}",
        )
        refused.forEach { assertNull(CommunityMediaUrls.parse(it, endpoint), it) }
    }

    @Test
    fun mediaUrl_plainHttpOnlyForALocalTestRelay() {
        val local = CommunityEndpoint("localhost:3000", secure = false)
        val address = "http://localhost:3000/media/$hash.png"
        assertNull(CommunityMediaUrls.parse(address, local))
        assertNotNull(CommunityMediaUrls.parse(address, local, allowInsecure = true))
        assertNull(CommunityMediaUrls.parse("http://localhost:3001/media/$hash.png", local, allowInsecure = true))
    }

    // ── Attachments ──────────────────────────────────────────────────────────

    private fun imeta(vararg fields: String) = listOf("imeta") + fields.toList()

    @Test
    fun singleImage_fromImeta_linkLeavesTheText() {
        val tags = listOf(
            listOf("h", CHANNEL),
            imeta("url ${url()}", "m image/png", "x $hash", "dim 1200x900", "blurhash LEHV6nWB2yk8pyo0adR*.7kCMdnj", "size 48211", "alt Gelber Griff"),
        )
        val media = MessageMedia.of("Neuer Boulder\n\n![image](${url()})", tags, endpoint)
        val image = media.attachments.single()
        assertEquals(MediaKind.IMAGE, image.kind)
        assertEquals(1200, image.width)
        assertEquals(900, image.height)
        assertEquals(48211L, image.size)
        assertEquals("Gelber Griff", image.alt)
        assertEquals("LEHV6nWB2yk8pyo0adR*.7kCMdnj", image.blurhash)
        assertEquals("Neuer Boulder", media.text)
    }

    @Test
    fun severalAttachments_inTagOrder_eachOnce() {
        val tags = listOf(
            imeta("url ${url()}", "m image/png"),
            imeta("url ${url(other, "jpg")}", "m image/jpeg"),
            imeta("url ${url()}", "m image/png"),
        )
        val media = MessageMedia.of("![a](${url()}) ![b](${url(other, "jpg")})", tags, endpoint)
        assertEquals(listOf(hash, other), media.attachments.map { it.ref.sha256 })
        assertEquals("", media.text)
    }

    @Test
    fun anEdit_replacesTheAttachments() {
        val target = id(30)
        val first = imeta("url ${url()}", "m image/png")
        val second = imeta("url ${url(other, "webp")}", "m image/webp")
        val message = CommunityMessage.fromEvent(event(9, listOf(listOf("h", CHANNEL), first), "look ![image](${url()})", id = target))!!
        assertEquals(listOf(hash), MessageMedia.of(message.displayContent, message.carriedTags, endpoint).attachments.map { it.ref.sha256 })
        val edited = applyAux(
            listOf(message),
            listOf(event(40003, listOf(listOf("h", CHANNEL), listOf("e", target), second), "look again ![image](${url(other, "webp")})", id = id(31), createdAt = message.createdAt + 1)),
        ).single()
        val media = MessageMedia.of(edited.displayContent, edited.carriedTags, endpoint)
        assertEquals(listOf(other), media.attachments.map { it.ref.sha256 })
        assertEquals("look again", media.text)
    }

    @Test
    fun voiceNotes_asTheBuzzAppsTellThem() {
        assertEquals(MediaKind.VOICE, kindOf("video/mp4", "voice-note-1733500000.mp4"))
        assertEquals(MediaKind.VOICE, kindOf("audio/mp4", null))
        assertEquals(MediaKind.VOICE, kindOf("audio/ogg", "memo.ogg"))
        assertEquals(MediaKind.VIDEO, kindOf("video/mp4", "boulder.mp4"))
        assertEquals(MediaKind.VIDEO, kindOf("video/mp4", null))
        assertEquals(MediaKind.VIDEO, kindOf("video/quicktime", "clip.mov"))
        assertEquals(MediaKind.IMAGE, kindOf("image/gif", null))
        // Never decoded: SVG, unknown types, and anything without a type.
        assertEquals(MediaKind.FILE, kindOf("image/svg+xml", "logo.svg"))
        assertEquals(MediaKind.FILE, kindOf("image/heic", null))
        assertEquals(MediaKind.FILE, kindOf("application/pdf", "plan.pdf"))
        assertEquals(MediaKind.FILE, kindOf(null, "photo.png"))

        val voice = imeta("url ${url(ext = "mp4")}", "m video/mp4", "filename voice-note-1733500000.mp4", "duration 12.4")
        val media = MessageMedia.of("[voice-note-1733500000.mp4](${url(ext = "mp4")})", listOf(voice), endpoint)
        assertEquals(MediaKind.VOICE, media.attachments.single().kind)
        assertEquals(12.4, media.attachments.single().durationSeconds)
        assertEquals("", media.text)
    }

    @Test
    fun onlyLinksToTheAttachmentsLeaveTheText() {
        val tags = listOf(imeta("url ${url(ext = "pdf")}", "m application/pdf", "filename Hallenplan.pdf"))
        val content = "Plan:\n${url(ext = "pdf")}\n\n\n\nmehr unter [die Seite](https://example.org/plan) und <${url(ext = "pdf")}>\n[Hallenplan.pdf](${url(ext = "pdf")} \"Plan\")"
        val media = MessageMedia.of(content, tags, endpoint)
        assertEquals("Plan:\n\nmehr unter [die Seite](https://example.org/plan) und <${url(ext = "pdf")}>", media.text)
        assertEquals("Hallenplan.pdf", media.attachments.single().name)
    }

    @Test
    fun spoilerBars_aroundARemovedLink_goWithIt() {
        val tags = listOf(imeta("url ${url()}", "m image/png"))
        // Buzz desktop's inline form: the bars wrap exactly the image link.
        assertEquals("Beta für den Roten", MessageMedia.of("Beta für den Roten\n||![image](${url()})||", tags, endpoint).text)
        // The block form: delimiter lines around the link's line.
        assertEquals("Beta", MessageMedia.of("Beta\n||\n![image](${url()})\n||", tags, endpoint).text)
        assertEquals("", MessageMedia.of("||![image](${url()})||", tags, endpoint).text)
        // Spoilered text and bars around other things stay as written.
        assertEquals("||Crux am Ende|| und ||![x](https://example.org/a.png)||", MessageMedia.of("||Crux am Ende|| und ||![x](https://example.org/a.png)||\n![image](${url()})", tags, endpoint).text)
    }

    @Test
    fun foreignOrMismatchedImeta_staysALink() {
        val foreign = "https://cdn.example.org/media/$hash.png"
        val content = "![image]($foreign)"
        val media = MessageMedia.of(content, listOf(imeta("url $foreign", "m image/png")), endpoint)
        assertTrue(media.attachments.isEmpty())
        assertEquals(content, media.text)
        // An x that names another hash: the address cannot be checked against what the author meant.
        val mismatched = MessageMedia.of("![image](${url()})", listOf(imeta("url ${url()}", "m image/png", "x $other")), endpoint)
        assertTrue(mismatched.attachments.isEmpty())
        assertEquals("![image](${url()})", mismatched.text)
        // No imeta at all: links stay links, also to the community's own server.
        assertEquals("see ${url()}", MessageMedia.of("see ${url()}", emptyList(), endpoint).text)
    }

    @Test
    fun posters_onlyCheckableImagesOfTheSameServer() {
        val video = imeta(
            "url ${url(ext = "mp4")}", "m video/mp4", "image ${url(other, "jpg")}", "thumb $base$hash.thumb.jpg", "duration 42", "dim 1280x720",
        )
        assertEquals(other, MessageMedia.of("", listOf(video), endpoint).attachments.single().poster?.sha256)
        val thumbOnly = imeta("url ${url(ext = "mp4")}", "m video/mp4", "thumb $base$hash.thumb.jpg")
        assertNull(MessageMedia.of("", listOf(thumbOnly), endpoint).attachments.single().poster)
        val foreignPoster = imeta("url ${url(ext = "mp4")}", "m video/mp4", "image https://cdn.example.org/media/$other.jpg")
        assertNull(MessageMedia.of("", listOf(foreignPoster), endpoint).attachments.single().poster)
    }

    @Test
    fun files_cleanNamesAndProgramWarning() {
        val apk = MessageMedia.of("", listOf(imeta("url ${url(ext = "apk")}", "m application/vnd.android.package-archive", "filename ../../CruxCoach-0.2.6.apk")), endpoint)
            .attachments.single()
        assertEquals(MediaKind.FILE, apk.kind)
        assertEquals("CruxCoach-0.2.6.apk", apk.name)
        assertTrue(apk.isExecutable)
        val disguised = MessageMedia.of("", listOf(imeta("url ${url(ext = "bin")}", "m application/octet-stream", "filename Foto‮gnp.exe")), endpoint)
            .attachments.single()
        assertEquals("Fotognp.exe", disguised.name)
        assertTrue(disguised.isExecutable)
        val pdf = MessageMedia.of("", listOf(imeta("url ${url(ext = "pdf")}", "m application/pdf")), endpoint).attachments.single()
        assertFalse(pdf.isExecutable)
        assertEquals("${hash.take(8)}.pdf", pdf.name)
    }

    /** The server stores what it does not recognise as `.bin`: plain text, but unknown programs too. */
    @Test
    fun filesTheServerDoesNotRecognise_warnUnlessTheNameSaysTextOrData() {
        fun warns(filename: String?, ext: String = "bin", mime: String = "application/octet-stream") =
            MessageMedia.of("", listOf(imeta(*listOfNotNull("url ${url(ext = ext)}", "m $mime", filename?.let { "filename $it" }).toTypedArray())), endpoint)
                .attachments.single().isExecutable
        for (name in listOf("notes.txt", "Topo.GPX", "logbook.csv", "backup 2026.json")) assertFalse(warns(name), name)
        for (name in listOf(null, "setup", "tool.py", "notes.txt.exe", "notes.exe.", "notes.txt\u200B", "a.txt b")) assertTrue(warns(name), name)
        // The name only speaks for bytes the server did not recognise.
        assertTrue(warns("notes.txt", ext = "exe"))
        assertTrue(warns("notes.txt", ext = "apk"))
        assertTrue(warns("notes.txt", mime = "application/x-msdownload"))
    }

    @Test
    fun badFields_areLeftOut() {
        val image = MessageMedia.of(
            "",
            listOf(imeta("url ${url()}", "m IMAGE/PNG; charset=x", "dim 0x900", "blurhash nope", "size -3", "duration NaN")),
            endpoint,
        ).attachments.single()
        assertEquals("image/png", image.mime)
        assertNull(image.width)
        assertNull(image.blurhash)
        assertNull(image.size)
        assertNull(image.durationSeconds)
    }

    @Test
    fun atMostTwentyAttachments() {
        val tags = (0 until 25).map { n -> imeta("url ${url(n.toString(16).padStart(64, '0'))}", "m image/png") }
        assertEquals(MessageMedia.MAX_ATTACHMENTS, MessageMedia.of("", tags, endpoint).attachments.size)
    }

    // ── Blurhash ─────────────────────────────────────────────────────────────

    @Test
    fun blurhash_decodesTheReferenceVector() {
        // The README hash of blurha.sh; pixels from an independent port of the reference decoder.
        val pixels = assertNotNull(Blurhash.decode("LEHV6nWB2yk8pyo0adR*.7kCMdnj", 32, 32))
        val expected = mapOf(
            (0 to 0) to Triple(135, 164, 177),
            (31 to 0) to Triple(137, 166, 181),
            (0 to 31) to Triple(136, 144, 147),
            (31 to 31) to Triple(133, 142, 147),
            (16 to 16) to Triple(158, 125, 108),
            (5 to 20) to Triple(132, 139, 146),
        )
        for ((at, rgb) in expected) {
            val p = pixels[at.second * 32 + at.first]
            val actual = Triple((p shr 16) and 255, (p shr 8) and 255, p and 255)
            assertTrue(
                kotlin.math.abs(actual.first - rgb.first) <= 1 && kotlin.math.abs(actual.second - rgb.second) <= 1 && kotlin.math.abs(actual.third - rgb.third) <= 1,
                "$at: $actual, expected $rgb",
            )
            assertEquals(0xFF, (p ushr 24) and 255)
        }
    }

    @Test
    fun blurhash_dcOnlyIsFlat_andBadHashesDecodeToNothing() {
        // Size 0 (one component), DC 0x979695.
        val flat = assertNotNull(Blurhash.decode("00HV6n", 8, 4))
        assertEquals(1, flat.toSet().size, "one colour")
        val p = flat.first()
        assertEquals(0xFF, (p ushr 24) and 255)
        assertTrue(kotlin.math.abs(((p shr 16) and 255) - 151) <= 1 && kotlin.math.abs(((p shr 8) and 255) - 150) <= 1 && kotlin.math.abs((p and 255) - 149) <= 1, p.toUInt().toString(16))
        assertTrue(Blurhash.isValid("LEHV6nWB2yk8pyo0adR*.7kCMdnj"))
        assertFalse(Blurhash.isValid("LEHV6nWB2yk8pyo0adR*.7kCMdn"))
        assertFalse(Blurhash.isValid("LEHV6nWB2yk8pyo0adR*.7kCMdn\""))
        assertFalse(Blurhash.isValid(""))
        assertNull(Blurhash.decode("LEHV6nWB2yk8pyo0adR*.7kCMdnj", 0, 4))
        assertNull(Blurhash.decode("LEHV6nWB2yk8pyo0adR*.7kCMdnj", 4, Blurhash.MAX_SIDE + 1))
    }
}
