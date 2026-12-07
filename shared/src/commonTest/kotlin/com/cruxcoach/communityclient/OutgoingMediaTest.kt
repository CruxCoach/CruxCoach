package com.cruxcoach.communityclient

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OutgoingMediaTest {
    private val endpoint = CommunityEndpoint("community.example.org")
    private val imageHash = "1f".repeat(32)
    private val fileHash = "2e".repeat(32)
    private val origin = "https://community.example.org/media/"

    private val photo = OutgoingAttachment("a1b2c3d4e5f6.jpg", MediaKind.IMAGE, "image/jpeg", 48_213, imageHash, 1600, 1200, "LEHV6nWB2yk8pyo0adR*.7kCMdnj")
    private val notes = OutgoingAttachment("0f9e8d7c6b5a.bin", MediaKind.FILE, "text/plain", 42, fileHash, filename = "Hallenplan [neu].txt")

    private val photoBlob = UploadedBlob("${origin}$imageHash.jpg", "image/jpeg", 48_213, dim = "1600x1200", blurhash = "LKO2?U%2Tw=w]~RBVZRi};RPxuwH", thumb = "${origin}$imageHash.thumb.jpg")
    private val notesBlob = UploadedBlob("${origin}$fileHash.bin", "application/octet-stream", 42)

    @Test
    fun uploadToken_hasTheShapeTheRelayChecks() {
        val token = CommunityEventTemplates.uploadToken("community.example.org", imageHash, 1_765_000_000)
        assertEquals(24242, token.kind)
        assertEquals(
            listOf(listOf("t", "upload"), listOf("x", imageHash), listOf("expiration", "1765000060"), listOf("server", "community.example.org")),
            token.tags,
        )
        assertTrue(token.content.isNotBlank(), "the relay refuses an empty content")
        assertEquals(60L, OutgoingMedia.UPLOAD_TOKEN_SECONDS)
    }

    @Test
    fun authorization_isNostrAndTheSignedTokenAsBase64() = runTest {
        val signed = FakeSigner().sign(CommunityEventTemplates.uploadToken("community.example.org", imageHash, 1_765_000_000))
        val header = OutgoingMedia.authorization(signed)
        assertTrue(header.startsWith("Nostr "))
        val json = Json.parseToJsonElement(Base64.decode(header.removePrefix("Nostr ")).decodeToString()).jsonObject
        assertEquals(signed.id, json["id"]!!.jsonPrimitive.content)
        assertEquals("upload", json["tags"]!!.jsonArray[0].jsonArray[1].jsonPrimitive.content)
    }

    @Test
    fun imeta_followsThePhoneApp_urlTypeHashSizeThenDimBlurhashThumb() {
        assertEquals(
            listOf(
                "imeta", "url ${origin}$imageHash.jpg", "m image/jpeg", "x $imageHash", "size 48213",
                "dim 1600x1200", "blurhash LKO2?U%2Tw=w]~RBVZRi};RPxuwH", "thumb ${origin}$imageHash.thumb.jpg",
            ),
            OutgoingMedia.imetaTag(photo.copy(uploaded = photoBlob)),
        )
        // Where the server gave no size or blurhash, the picture's own; an image carries no file name.
        assertEquals(
            listOf("imeta", "url ${origin}$imageHash.jpg", "m image/jpeg", "x $imageHash", "size 48213", "dim 1600x1200", "blurhash LEHV6nWB2yk8pyo0adR*.7kCMdnj"),
            OutgoingMedia.imetaTag(photo.copy(filename = "IMG_2026.jpg", uploaded = photoBlob.copy(dim = null, blurhash = null, thumb = null))),
        )
        assertEquals(
            listOf("imeta", "url ${origin}$fileHash.bin", "m application/octet-stream", "x $fileHash", "size 42", "filename Hallenplan [neu].txt"),
            OutgoingMedia.imetaTag(notes.copy(uploaded = notesBlob)),
        )
    }

    @Test
    fun content_isTheTextThenOneLinkPerLine_filesNamedAndEscaped() {
        val both = listOf(photo.copy(uploaded = photoBlob), notes.copy(uploaded = notesBlob))
        assertEquals(
            "Neue Route\n![image](${origin}$imageHash.jpg)\n[Hallenplan \\[neu\\].txt](${origin}$fileHash.bin)",
            OutgoingMedia.content("Neue Route", both),
        )
        assertEquals("![image](${origin}$imageHash.jpg)", OutgoingMedia.content("", both.take(1)))
        assertEquals("[file](${origin}$fileHash.bin)", OutgoingMedia.markdownLink(notes.copy(filename = null, uploaded = notesBlob)))
        assertEquals("nur Text", OutgoingMedia.content("nur Text", emptyList()))
        // What slice 9 shows of it: the text, the attachments apart.
        val tags = both.map(OutgoingMedia::imetaTag)
        val shown = MessageMedia.of(OutgoingMedia.content("Neue Route", both), tags, endpoint)
        assertEquals("Neue Route", shown.text)
        assertEquals(listOf(MediaKind.IMAGE, MediaKind.FILE), shown.attachments.map { it.kind })
        assertEquals("Hallenplan [neu].txt", shown.attachments[1].filename)
    }

    @Test
    fun safeFilename_dropsPathControlAndDirectionCharacters() {
        assertEquals("plan.pdf", OutgoingMedia.safeFilename("/storage/emulated/0/Download/plan.pdf"))
        assertEquals("plan.pdf", OutgoingMedia.safeFilename("C:\\Users\\kai\\plan.pdf"))
        assertEquals("evilgpj.exe", OutgoingMedia.safeFilename("evil\u202Egpj.exe"))
        assertEquals("ab.txt", OutgoingMedia.safeFilename("a\u0000b\n.txt"))
        assertEquals("file", OutgoingMedia.safeFilename("folder/"))
        assertEquals("file", OutgoingMedia.safeFilename(null))
        assertEquals(120, OutgoingMedia.safeFilename("x".repeat(400) + ".txt").length)
        assertTrue(OutgoingMedia.safeFilename("ü".repeat(200)).encodeToByteArray().size <= 255)
    }

    @Test
    fun checkedBlob_takesOnlyTheOwnServersAddressForTheSameHash() {
        fun check(attachment: OutgoingAttachment = photo, url: String? = "${origin}$imageHash.jpg", sha: String? = imageHash, size: Long? = 48_213, type: String? = "image/jpeg", dim: String? = "1600x1200", blur: String? = null, thumb: String? = null, at: CommunityEndpoint = endpoint) =
            OutgoingMedia.checkedBlob(attachment, url, sha, size, type, dim, blur, thumb, at)

        assertEquals(UploadedBlob("${origin}$imageHash.jpg", "image/jpeg", 48_213, "1600x1200"), check())
        assertNull(check(url = "https://cdn.example.net/media/$imageHash.jpg"), "another host")
        assertNull(check(url = "${origin}${fileHash}.jpg"), "another hash")
        assertNull(check(url = "http://community.example.org/media/$imageHash.jpg"), "plain http")
        assertNull(check(url = "${origin}$imageHash.jpg?x=1"), "a query")
        assertNull(check(url = "${origin}$imageHash.png"), "an image under another type's extension")
        assertNull(check(url = null))
        assertNull(check(sha = fileHash), "the answer names another hash")
        assertNull(check(size = 48_212), "another size")
        assertNull(check(type = "image/png"), "the server found another type")
        assertNull(check(type = "text/html; charset=utf-8\nx"), "not a plain type")
        assertNull(check(attachment = notes, url = "${origin}$fileHash.bin", sha = fileHash, size = 42, type = "application/x msdownload"))
        assertEquals("application/pdf", check(attachment = notes, url = "${origin}$fileHash.pdf", sha = fileHash.uppercase(), size = 42, type = "application/pdf; x=y", dim = null)?.mime)
        // Extras only when well-formed; the thumbnail only beside the blob itself.
        val kept = check(blur = "LKO2?U%2Tw=w]~RBVZRi};RPxuwH", thumb = "${origin}$imageHash.thumb.jpg")
        assertEquals("${origin}$imageHash.thumb.jpg", kept?.thumb)
        assertNotNull(kept?.blurhash)
        assertNull(check(thumb = "https://elsewhere.example/$imageHash.thumb.jpg")?.thumb)
        assertNull(check(blur = "not a hash")?.blurhash)
        assertNull(check(dim = "0x12; drop")?.dim)
        // A local test relay over http, only when allowed.
        val local = CommunityEndpoint("127.0.0.1:8080", secure = false)
        assertNull(OutgoingMedia.checkedBlob(photo, "http://127.0.0.1:8080/media/$imageHash.jpg", imageHash, 48_213, "image/jpeg", null, null, null, local))
        assertNotNull(OutgoingMedia.checkedBlob(photo, "http://127.0.0.1:8080/media/$imageHash.jpg", imageHash, 48_213, "image/jpeg", null, null, null, local, allowInsecure = true))
    }

    @Test
    fun anEdit_changesOnlyTheText_andKeepsEveryAttachmentWithItsImeta() {
        val both = listOf(photo.copy(uploaded = photoBlob), notes.copy(uploaded = notesBlob))
        val tags = both.map(OutgoingMedia::imetaTag)
        val content = OutgoingMedia.content("Neue Route", both)
        assertEquals("Neue Route", OutgoingMedia.editableText(content, tags, endpoint))
        val edited = OutgoingMedia.editedContent("Neue Route, Grad 6b", content, tags, endpoint)
        assertEquals("Neue Route, Grad 6b\n![image](${origin}$imageHash.jpg)\n[Hallenplan \\[neu\\].txt](${origin}$fileHash.bin)", edited)
        val event = CommunityEventTemplates.edit(CommunityTestEvents.CHANNEL, CommunityTestEvents.id(3), edited, 1_765_000_100, carried = tags)
        assertEquals(tags, event.tags.filter { it[0] == "imeta" }, "the edit repeats the full imeta set")
        val shown = MessageMedia.of(event.content, event.tags.filter { it[0] == "imeta" }, endpoint)
        assertEquals("Neue Route, Grad 6b", shown.text)
        assertEquals(2, shown.attachments.size)
        // A message without attachments edits as plain text; an imeta without a link in the text gets none.
        assertEquals("nur Text", OutgoingMedia.editedContent("nur Text", "alt", emptyList(), endpoint))
        assertEquals("neu", OutgoingMedia.editedContent("neu", "alt", tags.take(1), endpoint))
    }

    @Test
    fun anApkCarriesTheWarning_aPdfOrAPhotoDoesNot() {
        assertTrue(notes.copy(filename = "boardapp.apk", mime = "application/zip").isExecutable)
        assertTrue(notes.copy(filename = "setup", mime = "application/vnd.android.package-archive").isExecutable)
        assertFalse(notes.copy(filename = "plan.pdf", mime = "application/pdf").isExecutable)
        assertFalse(photo.isExecutable)
    }

    @Test
    fun blurhashEncoder_roundTripsThroughTheDecoder() {
        // A picture: orange on the left fading into blue on the right, darker at the bottom.
        val w = 32
        val h = 24
        val pixels = IntArray(w * h) { n ->
            val x = n % w
            val y = n / w
            val t = x / (w - 1f)
            val shade = 1f - 0.4f * y / (h - 1f)
            val r = ((245 * (1 - t) + 30 * t) * shade).toInt()
            val g = ((124 * (1 - t) + 136 * t) * shade).toInt()
            val b = ((0 * (1 - t) + 229 * t) * shade).toInt()
            (0xff shl 24) or (r shl 16) or (g shl 8) or b
        }
        val hash = BlurhashEncoder.encode(pixels, w, h)
        assertTrue(Blurhash.isValid(hash), hash)
        assertEquals(4 + 2 * 12, hash.length)
        val decoded = assertNotNull(Blurhash.decode(hash, w, h))
        fun channel(p: Int, shift: Int) = (p shr shift) and 0xff
        // The decoded field stays near the original (a 4×3 hash keeps the broad shape, softer at the edges).
        var worst = 0
        var sum = 0L
        for (n in pixels.indices) for (shift in listOf(16, 8, 0)) {
            val d = abs(channel(pixels[n], shift) - channel(decoded[n], shift))
            worst = maxOf(worst, d)
            sum += d
        }
        val mean = sum.toDouble() / (pixels.size * 3)
        assertTrue(mean < 16 && worst < 90, "mean difference $mean, largest $worst")
        // Left orange, right blue, as in the picture.
        assertTrue(channel(decoded[h / 2 * w], 16) > channel(decoded[h / 2 * w], 0))
        assertTrue(channel(decoded[h / 2 * w + w - 1], 0) > channel(decoded[h / 2 * w + w - 1], 16))
        // One component: a flat field of the average colour.
        val flat = BlurhashEncoder.encode(IntArray(16) { 0xff336699.toInt() }, 4, 4, 1, 1)
        assertEquals(6, flat.length)
        val field = assertNotNull(Blurhash.decode(flat, 2, 2))
        assertTrue(field.all { abs(channel(it, 16) - 0x33) <= 1 && abs(channel(it, 8) - 0x66) <= 1 && abs(channel(it, 0) - 0x99) <= 1 })
    }
}
