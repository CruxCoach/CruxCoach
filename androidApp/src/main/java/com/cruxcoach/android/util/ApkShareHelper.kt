package com.cruxcoach.android.util

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import androidx.core.content.FileProvider
import com.cruxcoach.android.R
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import kotlin.concurrent.thread

/** No header is the immutable v1 contract; only an exact v2 marker opts into
 * the full-Quantum snapshot build. */
internal fun snapshotProtocolForApkRequest(header: String?): Int =
    if (header?.trim() == LocalShareProtocol.VERSION_V2.toString()) {
        LocalShareProtocol.VERSION_V2
    } else {
        LocalShareProtocol.VERSION
    }

/**
 * Serializes the two snapshot generations without making either receiver
 * contract wait on the server's state lock. Callers own the synchronization;
 * this tiny state machine is separate so ordering can be tested without
 * thread timing.
 */
internal class SnapshotBuildSequencer {
    internal var activeProtocolVersion: Int? = null
        private set
    private val pendingProtocolVersions = linkedSetOf<Int>()

    internal val pending: List<Int>
        get() = pendingProtocolVersions.toList()

    /** Returns true only when the caller should start a worker now. */
    fun request(protocolVersion: Int): Boolean {
        require(
            protocolVersion == LocalShareProtocol.VERSION ||
                protocolVersion == LocalShareProtocol.VERSION_V2,
        ) { "Unsupported snapshot protocol: $protocolVersion" }
        if (activeProtocolVersion == null) {
            activeProtocolVersion = protocolVersion
            return true
        }
        if (activeProtocolVersion != protocolVersion) {
            pendingProtocolVersions += protocolVersion
        }
        return false
    }

    /** Completes [protocolVersion] and returns the next queued generation. */
    fun complete(protocolVersion: Int): Int? {
        check(activeProtocolVersion == protocolVersion) {
            "Snapshot protocol $protocolVersion is not active"
        }
        val next = pendingProtocolVersions.firstOrNull()
        if (next != null) pendingProtocolVersions.remove(next)
        activeProtocolVersion = next
        return next
    }

    fun reset() {
        activeProtocolVersion = null
        pendingProtocolVersions.clear()
    }
}

object ApkShareHelper {

    private const val TAG = "ApkShareHelper"
    private const val SHARE_APK_NAME = "CruxCoach.apk"

    fun shareViaIntent(context: Context) {
        val sourceApk = File(context.applicationInfo.sourceDir)
        val shareApk = File(context.cacheDir, SHARE_APK_NAME)
        sourceApk.copyTo(shareApk, overwrite = true)

        val uri = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", shareApk
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/vnd.android.package-archive"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, context.getString(R.string.share_app_chooser)))
    }

    /**
     * What a catalogue import downloads and unpacks, up to several hundred megabytes. The import deletes it when it
     * ends, but not when the app is ended in the middle, and no import ever continues from it. What a received share
     * does continue from ([LocalShareResumeStore]: `local_*.gz` and the APK) is not matched.
     */
    private val importLeftover = Regex(""".+\.sqlite3(-journal|-wal|-shm)?|blossom_.+\.zst|aurora_nested\.apk""")

    /**
     * Delete stale temp files from previous sharing/import sessions.
     * Call on app start, before anything can import, to prevent cache bloat.
     */
    fun cleanupCache(context: Context) {
        val staleFiles = listOf(
            SHARE_APK_NAME,
            "aurora_apk_download.zip",
            // The raw copy is never a trusted cache artifact. Only the gzip
            // plus its versioned metadata survive between share sessions.
            LocalApkServer.SNAPSHOT_NAME,
            "${LocalApkServer.SNAPSHOT_NAME}-wal",
            "${LocalApkServer.SNAPSHOT_NAME}-shm",
            // v2 is deliberately session-only: unlike the exact legacy v1
            // artifact it is not adopted as a persistent cache.
            LocalApkServer.V2_SNAPSHOT_NAME,
            LocalApkServer.V2_COMPRESSED_SNAPSHOT_NAME,
            LocalApkServer.SNAPSHOT_NAME + COMPACT_SUFFIX,
            LocalApkServer.V2_SNAPSHOT_NAME + COMPACT_SUFFIX,
            "${LocalApkServer.V2_SNAPSHOT_NAME}-wal",
            "${LocalApkServer.V2_SNAPSHOT_NAME}-shm",
            LocalApkServer.SHINYWALL_SHARE_NAME,
            "${LocalApkServer.SHINYWALL_SHARE_NAME}.copy",
        )
        for (name in staleFiles + context.cacheDir.list().orEmpty().filter(importLeftover::matches)) {
            val file = File(context.cacheDir, name)
            if (file.exists()) {
                val deleted = file.delete()
                Log.d(TAG, "Cache cleanup: $name ${if (deleted) "deleted" else "failed"}")
            }
        }
    }

    fun getDeviceIpAddress(): String? {
        try {
            NetworkInterface.getNetworkInterfaces()?.toList()?.forEach { iface ->
                iface.inetAddresses?.toList()?.forEach { addr ->
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        return addr.hostAddress
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get IP", e)
        }
        return null
    }

    /**
     * Generate a QR code bitmap for arbitrary content (URL, text, etc.).
     */
    fun generateQrBitmap(content: String, size: Int = 512): Bitmap {
        val hints = mapOf(EncodeHintType.MARGIN to 1)
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)

        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        for (x in 0 until size) {
            for (y in 0 until size) {
                bitmap.setPixel(x, y, if (matrix.get(x, y)) Color.BLACK else Color.WHITE)
            }
        }
        return bitmap
    }

    /**
     * Generate a WiFi QR code bitmap.
     * Format: WIFI:T:WPA;S:<ssid>;P:<password>;;
     */
    fun generateWifiQrBitmap(ssid: String, password: String, size: Int = 512): Bitmap {
        val escapedSsid = ssid.replace("\\", "\\\\").replace(";", "\\;")
        val escapedPass = password.replace("\\", "\\\\").replace(";", "\\;")
        return generateQrBitmap("WIFI:T:WPA;S:$escapedSsid;P:$escapedPass;;", size)
    }
}

/**
 * Folds and scrubs a PRIVATE board-DB snapshot copy in place. Ours is the
 * only connection to [snapshot], so:
 *  1. `journal_mode=DELETE` forces a COMPLETE checkpoint of the copied
 *     -wal pair into the main file (cannot stay partial, unlike on the
 *     live DB) and drops the snapshot back to a single file;
 *  2. [LocalShareSchema.SNAPSHOT_SCRUB] removes the sender's private rows;
 *  3. [LocalShareSnapshotCompactor] rewrites the file so the scrubbed rows
 *     are not recoverable from free pages.
 *
 * File-level + internal so the Robolectric share test can exercise it
 * directly against a seeded DB file.
 */
internal fun scrubAndCompactBoardDbSnapshot(snapshot: File, includeQuantum: Boolean = false) {
    val db = android.database.sqlite.SQLiteDatabase.openDatabase(
        snapshot.absolutePath, null,
        android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
    )
    try {
        // This file is a throwaway private copy, rebuilt from scratch for
        // every share session — durability against a crash is worthless, so
        // skip the fsync storm, and once the WAL is folded the journal too.
        db.rawQuery("PRAGMA synchronous=OFF", null).use { it.moveToFirst() }
        db.rawQuery("PRAGMA journal_mode=DELETE", null).use { it.moveToFirst() }
        db.rawQuery("PRAGMA journal_mode=OFF", null).use { it.moveToFirst() }
        // The live DB is auto_vacuum=FULL: every scrub statement would move
        // pages to shrink a file that is rewritten right afterwards.
        db.rawQuery("PRAGMA auto_vacuum=INCREMENTAL", null).use { it.moveToFirst() }
        LocalShareSnapshotCompactor.useOwnPageCache(db)
        LocalShareSnapshotCompactor.dropSecondaryIndexes(db)
        val statements = if (includeQuantum) {
            com.cruxcoach.android.data.LocalShareSchema.V2_SNAPSHOT_SCRUB
        } else {
            // Do not reorder this historical contract: old v1 receivers must
            // continue to receive the byte-equivalent logical scrub view.
            com.cruxcoach.android.data.LocalShareSchema.SNAPSHOT_SCRUB
        }
        for (statement in statements) {
            db.execSQL(statement)
        }
    } finally {
        db.close()
    }
    File(snapshot.path + "-wal").delete()
    File(snapshot.path + "-shm").delete()
    val compact = File(snapshot.path + COMPACT_SUFFIX)
    LocalShareSnapshotCompactor.compact(snapshot, compact)
    if (!snapshot.delete() || !compact.renameTo(snapshot)) {
        compact.delete()
        throw IOException("Could not replace the board snapshot with its compacted file")
    }
}

/** The compacted copy while it is written, next to the snapshot it replaces. */
internal const val COMPACT_SUFFIX = ".compact"

/**
 * HTTP server that serves an HTML landing page, the APK, and optionally the
 * public board database (for offline sharing via WiFi Direct).
 *
 * **Security**: Only the board DB (cruxcoach.db) is ever touched — NEVER
 * the encrypted user DB (cruxcoach_secure.db). What actually goes on the
 * wire is a checkpointed snapshot with the sender's private rows scrubbed
 * out ([scrubAndCompactBoardDbSnapshot]); if that snapshot cannot be
 * produced the request fails 503 rather than exposing the live file.
 */
class LocalApkServer(
    private val apkFile: File,
    private val boardDbFile: File? = null,
    /** Where the checkpointed board-DB snapshot is written (the app's
     *  cacheDir). null disables DB sharing; the live file is never served. */
    private val snapshotDir: File? = null,
    private val apkVersionCode: Long = 1L,
    private val apkVersionName: String = "unknown",
    /** Fixed lifetime of a share. Requests must never extend this deadline. */
    private val autoShutdownMs: Long = AUTO_SHUTDOWN_MS,
    /** The last imported Shiny Wall catalogue (ShinyWallCatalogueStore). Offered
     *  to v2 receivers as a family artifact, never inside the board snapshot. */
    private val shinyWallCatalogue: File? = null,
    private val usableSpace: (File) -> Long = File::getUsableSpace,
) {

    private var serverSocket: ServerSocket? = null
    @Volatile private var running = false
    private var shutdownTimer: java.util.Timer? = null
    private val clientLock = Any()
    private val clientSockets = linkedSetOf<Socket>()

    /** Snapshot lifecycle. The build (copy, scrub and rewrite of up to 750 MB)
     *  can take minutes on a phone, so /board.db must NEVER block on it —
     *  while BUILDING the request is answered 503 + Retry-After and the
     *  receiver polls. FAILED re-arms on the next request, so transient
     *  causes (a background sync holding the DB lock) heal themselves. */
    private enum class SnapState { IDLE, BUILDING, READY, FAILED }
    private val snapshotLock = Any()
    private val snapshotBuildWorkLock = Any()
    private val snapshotBuildSequencer = SnapshotBuildSequencer()
    private var snapshotBuildGeneration = 0L
    private var snapState = SnapState.IDLE
    private var snapshotFile: File? = null
    private var compressedSnapshotFile: File? = null
    private var snapshotMetadata: SnapshotMetadata? = null
    private var v2SnapState = SnapState.IDLE
    private var v2SnapshotFile: File? = null
    private var v2CompressedSnapshotFile: File? = null
    private var v2SnapshotMetadata: SnapshotMetadata? = null

    private data class SnapshotMetadata(
        val compressedSha256: String,
        val uncompressedSha256: String,
        val uncompressedSizeBytes: Long,
        val schemaVersion: Int,
        val catalogues: List<LocalShareProtocol.BoardCatalogue>,
    )
    private data class SourceFingerprint(
        val mainLength: Long,
        val mainModified: Long,
        val walLength: Long,
        val walModified: Long,
    )
    private data class SnapshotView(
        val state: SnapState,
        val compressed: File?,
        val raw: File?,
        val metadata: SnapshotMetadata?,
    )
    private data class BuiltSnapshot(
        val raw: File,
        val compressed: File,
        val metadata: SnapshotMetadata,
        val sourceFingerprint: SourceFingerprint,
    )

    /** The Shiny Wall family artifact once compressed and hashed for this session. */
    private data class FamilyFile(
        val compressed: File,
        val compressedSha256: String,
        val uncompressedSizeBytes: Long,
        val uncompressedSha256: String,
    )
    @Volatile private var shinyWallFamily: FamilyFile? = null

    private val sessionId = UUID.randomUUID().toString()
    private val apkSha256: String by lazy { LocalShareProtocol.sha256(apkFile) }

    private fun snapshotView(protocolVersion: Int): SnapshotView = synchronized(snapshotLock) {
        if (protocolVersion == LocalShareProtocol.VERSION_V2) {
            SnapshotView(v2SnapState, v2CompressedSnapshotFile, v2SnapshotFile, v2SnapshotMetadata)
        } else {
            SnapshotView(snapState, compressedSnapshotFile, snapshotFile, snapshotMetadata)
        }
    }

    /** Bytes missing on this phone to prepare the catalogues, null once they fit. Set by the last build. */
    @Volatile private var missingSpace: Long? = null

    /** The catalogues cannot be offered for want of [missingSpace], or (null) can again. */
    var onMissingSpace: ((missingBytes: Long?) -> Unit)? = null
    var onAutoShutdown: (() -> Unit)? = null
    var onReceiverComplete: (() -> Unit)? = null
    /** Fires once before this session starts snapshot work or a large file. */
    var onBulkTransferStarted: (() -> Unit)? = null
    private val bulkTransferAnnounced = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Set after start() — used to build deep link URLs in the landing page. */
    var baseUrl: String? = null
        private set

    /**
     * What this sender has, counted off the live database at start — so the manifest can name
     * the catalogues while the snapshot is still "preparing".
     *
     * A receiver decides which boards to take on its first setup screen, seconds after
     * opening the freshly installed app. The snapshot is armed only after the APK transfer
     * and takes minutes, so until it was ready the manifest named no catalogue at all and
     * that screen had nothing to show: the receiver got the ordinary list with Kilter
     * pre-ticked from a sender that only had MoonBoard. Counted on its own thread — the
     * manifest must stay cheap, and the receiver's probe waits barely a second.
     */
    @Volatile private var liveCatalogues: List<LocalShareProtocol.BoardCatalogue> = emptyList()

    private fun countLiveCatalogues() {
        val live = boardDbFile?.takeIf { it.exists() } ?: return
        thread(isDaemon = true, name = "apk-server-catalogues") {
            runCatching {
                android.database.sqlite.SQLiteDatabase.openDatabase(
                    live.absolutePath, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY,
                ).use { db ->
                    db.rawQuery(
                        // Catalogue climbs only: CruxCoach community climbs never cross a share
                        // (they travel through Nostr), so a family this sender only has
                        // community climbs of is not offered, and the counts are what arrives.
                        "SELECT COALESCE(board_brand, 'kilter'), COUNT(*) FROM climbs " +
                            "WHERE is_listed = 1 AND COALESCE(source, '') NOT IN ('nostr','local') " +
                            "GROUP BY 1 ORDER BY 1",
                        null,
                    ).use { cursor ->
                        buildList {
                            while (cursor.moveToNext()) {
                                add(LocalShareProtocol.BoardCatalogue(cursor.getString(0), cursor.getLong(1)))
                            }
                        }
                    }
                }
            }.onSuccess { liveCatalogues = it }
                .onFailure { Log.w("LocalApkServer", "Could not count live catalogues", it) }
        }
    }

    /**
     * Compresses a private copy of the kept Shiny Wall snapshot (a catalogue
     * sync may replace the kept file meanwhile), on its own thread like the
     * catalogue count. A few MB: ready long before a receiver asks.
     */
    private fun prepareShinyWallFamily() {
        val source = shinyWallCatalogue?.takeIf { it.isFile } ?: return
        val dir = snapshotDir ?: return
        thread(isDaemon = true, name = "apk-server-shinywall") {
            val copy = File(dir, "$SHINYWALL_SHARE_NAME.copy")
            val compressed = File(dir, SHINYWALL_SHARE_NAME)
            runCatching {
                source.copyTo(copy, overwrite = true)
                ShareCompression.gzip(copy, compressed)
                FamilyFile(
                    compressed = compressed,
                    compressedSha256 = LocalShareProtocol.sha256(compressed),
                    uncompressedSizeBytes = copy.length(),
                    uncompressedSha256 = LocalShareProtocol.sha256(copy),
                )
            }.onSuccess { family ->
                synchronized(this) { if (running) shinyWallFamily = family else compressed.delete() }
            }.onFailure {
                Log.w("LocalApkServer", "Shiny Wall catalogue not offered", it)
                compressed.delete()
            }
            copy.delete()
        }
    }

    /** Offered only while this sender still holds a Shiny Wall catalogue. */
    private fun shinyWallFamilyJson(): org.json.JSONObject? {
        val family = shinyWallFamily?.takeIf { it.compressed.isFile } ?: return null
        val climbs = liveCatalogues.firstOrNull { it.boardBrand == LocalShareProtocol.SHINYWALL_BRAND }
            ?.climbCount?.takeIf { it > 0 } ?: return null
        return org.json.JSONObject()
            .put("boardBrand", LocalShareProtocol.SHINYWALL_BRAND)
            .put("format", LocalShareProtocol.SHINYWALL_FORMAT)
            .put("path", LocalShareProtocol.V2_SHINYWALL_PATH)
            .put("compression", "gzip")
            .put("sizeBytes", family.compressed.length())
            .put("sha256", family.compressedSha256)
            .put("uncompressedSizeBytes", family.uncompressedSizeBytes)
            .put("uncompressedSha256", family.uncompressedSha256)
            .put("climbCount", climbs)
    }

    fun start(port: Int = LOCAL_SHARE_PORT, hostIp: String? = null): Int {
        restoreCachedSnapshot()
        countLiveCatalogues()
        // Bind to a specific interface IP so the share server isn't reachable
        // on every network the device happens to be connected to (mobile data,
        // home WiFi, …). Default to loopback if the caller didn't pass an IP —
        // useless for LAN sharing, but prevents accidental exposure.
        val bindAddress: InetAddress = when {
            hostIp.isNullOrBlank() || hostIp == "0.0.0.0" || hostIp == "::" -> {
                InetAddress.getByName("127.0.0.1")
            }
            else -> InetAddress.getByName(hostIp)
        }
        // The onboarding auto-discovery contract relies on port 4949. A
        // random-port fallback would make the sender UI look healthy while a
        // newly installed receiver can never find it, so fail visibly when
        // the fixed port is genuinely occupied. Tests may still request 0.
        val ss = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(bindAddress, port))
        }
        serverSocket = ss
        running = true
        prepareShinyWallFamily()
        val ip = hostIp ?: ApkShareHelper.getDeviceIpAddress() ?: "localhost"
        baseUrl = "http://$ip:${ss.localPort}"
        thread(isDaemon = true, name = "apk-server") {
            while (running) {
                try {
                    val client = ss.accept().apply {
                        // Keep the radio fed across short flash-read stalls.
                        sendBufferSize = SOCKET_BUFFER_SIZE
                        receiveBufferSize = SOCKET_BUFFER_SIZE
                        tcpNoDelay = true
                        soTimeout = CLIENT_READ_TIMEOUT_MS
                    }
                    val accepted = synchronized(clientLock) {
                        if (!running || clientSockets.size >= MAX_CONCURRENT_CLIENTS) {
                            false
                        } else {
                            clientSockets += client
                            true
                        }
                    }
                    if (accepted) handleClient(client) else runCatching { client.close() }
                } catch (_: Exception) {
                    break
                }
            }
        }
        scheduleAutoShutdown(autoShutdownMs)

        // Do not start the potentially minutes-long copy/rewrite/gzip pass yet.
        // A fresh-install receiver needs the APK first, and doing both against
        // the same phone storage made that download dramatically slower and
        // more likely to outlive an ordinary client's local-only Wi-Fi stay.
        // A board request arms the snapshot explicitly; a browser APK download
        // arms it after the last APK byte has been sent.
        return ss.localPort
    }

    fun stop() {
        stopIfRunning()
    }

    /** Stops exactly once across explicit stop, deadline and receiver-complete
     *  races. Closing accepted sockets is what makes the lifetime absolute:
     *  a client stalled in headers or refusing artifact bytes cannot retain a
     *  daemon thread and hotspot past the session deadline. */
    private fun stopIfRunning(): Boolean {
        synchronized(this) {
            if (!running && serverSocket == null) return false
            running = false
            shutdownTimer?.cancel()
            shutdownTimer = null
            try { serverSocket?.close() } catch (_: Exception) { }
            serverSocket = null
            shinyWallFamily?.compressed?.delete()
            shinyWallFamily = null
        }
        val clients = synchronized(clientLock) {
            clientSockets.toList().also { clientSockets.clear() }
        }
        clients.forEach { runCatching { it.close() } }
        synchronized(snapshotLock) {
            // A worker may still be folding its private copy. Invalidate its
            // result and its queue before a later start() can arm new work.
            snapshotBuildGeneration++
            snapshotBuildSequencer.reset()
            snapshotFile?.let { snap ->
                snap.delete()
                File(snap.path + "-wal").delete()
                File(snap.path + "-shm").delete()
            }
            snapshotFile = null
            compressedSnapshotFile = null
            snapshotMetadata = null
            snapState = SnapState.IDLE
            v2SnapshotFile?.let { snap ->
                snap.delete()
                File(snap.path + "-wal").delete()
                File(snap.path + "-shm").delete()
            }
            v2SnapshotFile = null
            v2CompressedSnapshotFile?.delete()
            v2CompressedSnapshotFile = null
            v2SnapshotMetadata = null
            v2SnapState = SnapState.IDLE
        }
        return true
    }

    /**
     * Hard session deadline. Landing-page refreshes, browser probes and a
     * receiver polling the manifest must not leave the hotspot reachable
     * indefinitely. The deadline closes even active/stalled sockets; receivers
     * can resume a verified range only while this same bounded session exists.
     */
    @Synchronized
    private fun scheduleAutoShutdown(delayMs: Long) {
        shutdownTimer?.cancel()
        shutdownTimer = java.util.Timer("apk-server-timeout", true).apply {
            schedule(object : java.util.TimerTask() {
                override fun run() {
                    if (stopIfRunning()) {
                        Log.d("LocalApkServer", "Auto-shutdown at fixed session deadline")
                        onAutoShutdown?.invoke()
                    }
                }
            }, delayMs)
        }
    }

    private fun handleClient(socket: Socket) {
        thread(isDaemon = true, name = "apk-client") {
            try {
                val input = socket.getInputStream()
                var requestHeadBytes = 0
                fun readHeadLine(): String? {
                    val line = readBoundedAsciiLine(input, MAX_REQUEST_LINE_BYTES)
                    if (line != null) {
                        requestHeadBytes += line.toByteArray(Charsets.US_ASCII).size + 2
                        if (requestHeadBytes > MAX_REQUEST_HEAD_BYTES) {
                            throw IOException("HTTP request head too large")
                        }
                    }
                    return line
                }

                val requestLine = readHeadLine() ?: ""
                val requestParts = requestLine.split(" ")
                val method = requestParts.getOrNull(0)?.uppercase().orEmpty()
                val rawPath = requestParts.getOrNull(1) ?: "/"
                val headers = mutableMapOf<String, String>()
                var headerCount = 0
                var line = readHeadLine()
                while (!line.isNullOrBlank()) {
                    if (++headerCount > MAX_REQUEST_HEADERS) {
                        throw IOException("Too many HTTP request headers")
                    }
                    val separator = line.indexOf(':')
                    if (separator > 0) {
                        headers[line.substring(0, separator).trim().lowercase()] =
                            line.substring(separator + 1).trim()
                    }
                    line = readHeadLine()
                }

                val out = BufferedOutputStream(socket.getOutputStream(), STREAM_BUFFER_SIZE)
                val path = rawPath.substringBefore('?')
                val headOnly = method == "HEAD"
                var receiverCompleted = false

                val requestedSession =
                    headers[LocalShareProtocol.SESSION_HEADER.lowercase()]
                if (requestedSession != null && requestedSession != sessionId) {
                    serveConflict(out)
                    out.flush()
                    return@thread
                }

                when {
                    method == "POST" && path == LocalShareProtocol.COMPLETE_PATH -> {
                        serveNoContent(out)
                        receiverCompleted = true
                    }
                    method != "GET" && method != "HEAD" -> serveMethodNotAllowed(out)
                    path == LocalShareProtocol.V2_MANIFEST_PATH ->
                        serveManifest(out, headOnly, LocalShareProtocol.VERSION_V2)
                    path == LocalShareProtocol.MANIFEST_PATH ||
                        path == "/.well-known/cruxcoach-share" -> serveManifest(out, headOnly)
                    path == LocalShareProtocol.APK_PATH -> serveApk(
                        out,
                        headers["range"],
                        headOnly,
                        snapshotProtocolForApkRequest(
                            headers[LocalShareProtocol.PROTOCOL_HEADER.lowercase()],
                        ),
                    )
                    path == LocalShareProtocol.BOARD_PATH ->
                        serveBoardDb(out, compressed = true, rangeHeader = headers["range"], headOnly = headOnly)
                    path == LocalShareProtocol.V2_BOARD_PATH ->
                        serveBoardDb(out, compressed = true, rangeHeader = headers["range"], headOnly = headOnly,
                            protocolVersion = LocalShareProtocol.VERSION_V2)
                    path == LocalShareProtocol.V2_SHINYWALL_PATH -> {
                        // Served exactly while the v2 manifest offers it.
                        val family = shinyWallFamily?.compressed?.takeIf { shinyWallFamilyJson() != null }
                        if (family == null) serve404(out) else serveFile(
                            out = out,
                            file = family,
                            contentType = "application/gzip",
                            downloadName = "cruxcoach-shinywall.sqlite3.gz",
                            rangeHeader = headers["range"],
                            headOnly = headOnly,
                        )
                    }
                    path == "/board.db" ->
                        serveBoardDb(out, compressed = false, rangeHeader = headers["range"], headOnly = headOnly)
                    path == "/favicon.ico" -> serve404(out)
                    else -> serveLandingPage(out)
                }

                out.flush()
                if (receiverCompleted) onReceiverComplete?.invoke()
            } catch (e: Exception) {
                if (running) Log.e("LocalApkServer", "Client error", e)
            } finally {
                synchronized(clientLock) { clientSockets.remove(socket) }
                runCatching { socket.close() }
            }
        }
    }

    /** A read timeout bounds silence; this additionally bounds live clients
     * that continuously send a request line or header without a newline. */
    private fun readBoundedAsciiLine(input: InputStream, maxBytes: Int): String? {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val value = input.read()
            if (value < 0) {
                if (bytes.size() == 0) return null
                return bytes.toString(Charsets.US_ASCII.name()).removeSuffix("\r")
            }
            if (value == '\n'.code) {
                return bytes.toString(Charsets.US_ASCII.name()).removeSuffix("\r")
            }
            if (bytes.size() >= maxBytes) throw IOException("HTTP request head line too long")
            bytes.write(value)
        }
    }

    private fun serveManifest(
        out: java.io.OutputStream,
        headOnly: Boolean,
        protocolVersion: Int = LocalShareProtocol.VERSION,
    ) {
        // Reading the manifest must stay cheap: the receiver uses it to decide
        // whether an APK is needed. Snapshot work is armed explicitly by a
        // board request, or after the APK's final byte, so APK always wins.
        // Hashing the APK is intentionally lazy but deterministic. The first
        // manifest request pays this one-time read while the board snapshot is
        // normally still being prepared in parallel.
        val view = snapshotView(protocolVersion)
        val boardJson = org.json.JSONObject().put(
            "status",
            when {
                boardDbFile == null || !boardDbFile.exists() -> "unavailable"
                view.state == SnapState.READY -> "ready"
                // Said once a build has found it out; a new request tries again.
                view.state == SnapState.FAILED && missingSpace != null -> "unavailable"
                else -> "preparing"
            },
        )
        if (view.state == SnapState.READY &&
            view.compressed != null && view.metadata != null
        ) {
            boardJson
                .put("path", if (protocolVersion == LocalShareProtocol.VERSION_V2)
                    LocalShareProtocol.V2_BOARD_PATH else LocalShareProtocol.BOARD_PATH)
                .put("compression", "gzip")
                .put("sizeBytes", view.compressed.length())
                .put("sha256", view.metadata.compressedSha256)
                .put("uncompressedSizeBytes", view.metadata.uncompressedSizeBytes)
                .put("uncompressedSha256", view.metadata.uncompressedSha256)
                .put("schemaVersion", view.metadata.schemaVersion)
                .put(
                    "catalogues",
                    org.json.JSONArray().apply {
                        view.metadata.catalogues.forEach { catalogue ->
                            put(
                                org.json.JSONObject()
                                    .put("boardBrand", catalogue.boardBrand)
                                    .put("climbCount", catalogue.climbCount),
                            )
                        }
                    },
                )
        } else if (boardJson.getString("status") == "preparing" && liveCatalogues.isNotEmpty()) {
            // Additive: an older receiver ignores it. The v1 artifact carries no Quantum.
            boardJson.put(
                "catalogues",
                org.json.JSONArray().apply {
                    liveCatalogues
                        .filter { protocolVersion == LocalShareProtocol.VERSION_V2 || it.boardBrand != "quantum" }
                        .filter { it.boardBrand !in com.cruxcoach.android.data.LocalShareSchema.NON_SHAREABLE_BRANDS }
                        .forEach { catalogue ->
                            put(
                                org.json.JSONObject()
                                    .put("boardBrand", catalogue.boardBrand)
                                    .put("climbCount", catalogue.climbCount),
                            )
                        }
                },
            )
        }
        val json = org.json.JSONObject()
            .put("protocolVersion", protocolVersion)
            .put("sessionId", sessionId)
            .apply {
                // v2 only: v1 receivers predate the family entirely. Older v2
                // receivers ignore the unknown key and never request the path.
                if (protocolVersion == LocalShareProtocol.VERSION_V2) {
                    shinyWallFamilyJson()?.let { put("families", org.json.JSONArray().put(it)) }
                }
            }
            .put("idleTimeoutSeconds", AUTO_SHUTDOWN_MS / 1000L)
            .put(
                "apk",
                org.json.JSONObject()
                    .put("path", LocalShareProtocol.APK_PATH)
                    .put("versionCode", apkVersionCode)
                    .put("versionName", apkVersionName)
                    .put("sizeBytes", apkFile.length())
                    .put("sha256", apkSha256),
            )
            .put("board", boardJson)
            .toString()
        serveBytes(out, json.toByteArray(Charsets.UTF_8), "application/json; charset=utf-8", headOnly)
    }

    private fun serveLandingPage(out: java.io.OutputStream) {
        val apkSizeMb = "%.1f".format(java.util.Locale.US, apkFile.length() / 1_048_576.0)
        // A browser can be reached by any app on the sender itself, and a
        // custom-scheme handler is not exclusive. The landing page therefore
        // carries only the local origin. Legacy credential invitations remain
        // accepted by receivers, but are never emitted over HTTP.
        val safeOpenAppUri = baseUrl
            ?.let { runCatching { LocalShareProtocol.connectedInvitationUri(it) }.getOrNull() }
            .orEmpty()
        val html = LANDING_HTML
            .replace("{{VERSION_NAME}}", escapeHtml(apkVersionName))
            .replace("{{APK_SIZE_MB}}", apkSizeMb)
            .replace("{{OPEN_APP_URI_HTML}}", escapeHtml(safeOpenAppUri))
        val headers = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${html.toByteArray().size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(headers.toByteArray())
        out.write(html.toByteArray())
    }

    private fun escapeHtml(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    private fun serveApk(
        out: java.io.OutputStream,
        rangeHeader: String?,
        headOnly: Boolean,
        receiverProtocolVersion: Int,
    ) {
        serveFile(
            out = out,
            file = apkFile,
            contentType = "application/vnd.android.package-archive",
            downloadName = "CruxCoach.apk",
            rangeHeader = rangeHeader,
            headOnly = headOnly,
        )
        // Headerless v1 receivers retain the byte-for-byte legacy artifact and
        // their historical "APK GET arms snapshot" behavior. A v2 receiver
        // identifies itself on that same APK path so only the full Quantum
        // snapshot is built; this avoids concurrent half-gigabyte v1/v2 copies.
        if (!headOnly) ensureSnapshotBuilding(receiverProtocolVersion)
    }

    /**
     * Serves the shareable board-database snapshot: catalogue + community
     * climbs, stats, geometry and gym locations. The sender's PRIVATE rows
     * — unpublished drafts (`source='local'`) and the Kilter publish-attempt
     * log — are scrubbed from the snapshot before a single byte leaves the
     * device (see [LocalShareSchema.SNAPSHOT_SCRUB]); the receiver's import
     * filters drafts again as defence in depth.
     *
     * Privacy over availability: if the snapshot (copy + scrub) cannot be
     * produced, we answer 503 instead of falling back to the raw live file
     * — the live file still contains the drafts.
     */
    private fun serveBoardDb(
        out: java.io.OutputStream,
        compressed: Boolean,
        rangeHeader: String?,
        headOnly: Boolean,
        protocolVersion: Int = LocalShareProtocol.VERSION,
    ) {
        val live = boardDbFile
        if (live == null || !live.exists()) {
            serve404(out)
            return
        }
        if (snapshotDir == null) {
            serve503(out)
            return
        }
        // NEVER block this request thread on the snapshot build (it can take
        // minutes) — that silent wait is exactly what ran the receiver into
        // its socket read-timeout. Answer immediately: 200 + stream when
        // READY, else (re)arm the build and tell the receiver to poll.
        val db = synchronized(snapshotLock) {
            val view = if (protocolVersion == LocalShareProtocol.VERSION_V2) {
                SnapshotView(v2SnapState, v2CompressedSnapshotFile, v2SnapshotFile, v2SnapshotMetadata)
            } else {
                SnapshotView(snapState, compressedSnapshotFile, snapshotFile, snapshotMetadata)
            }
            if (view.state == SnapState.READY) (if (compressed) view.compressed else view.raw)?.takeIf { it.exists() }
            else null
        }
        if (db == null) {
            // Only the gzip endpoint is part of the advertised v1 protocol.
            // A restored cross-session cache deliberately retains the compact
            // gzip file, not another 500+ MB raw copy.
            if (!compressed && synchronized(snapshotLock) {
                    snapshotView(protocolVersion).let { it.state == SnapState.READY && it.compressed?.exists() == true }
                }
            ) {
                serve404(out)
                return
            }
            ensureSnapshotBuilding(protocolVersion)
            serve503(out)
            return
        }
        serveFile(
            out = out,
            file = db,
            contentType = if (compressed) "application/gzip" else "application/x-sqlite3",
            downloadName = if (compressed) "cruxcoach-board.db.gz" else "cruxcoach-board.db",
            rangeHeader = rangeHeader,
            headOnly = headOnly,
        )
    }

    /** Single-range HTTP serving for resumable APK and board downloads. */
    private fun serveFile(
        out: java.io.OutputStream,
        file: File,
        contentType: String,
        downloadName: String,
        rangeHeader: String?,
        headOnly: Boolean,
    ) {
        val total = file.length()
        val start = parseRangeStart(rangeHeader, total)
        if (start == null && rangeHeader != null) {
            val headers = "HTTP/1.1 416 Range Not Satisfiable\r\n" +
                "Content-Range: bytes */$total\r\n" +
                "Content-Length: 0\r\nConnection: close\r\n\r\n"
            out.write(headers.toByteArray())
            return
        }
        val offset = start ?: 0L
        val remaining = total - offset
        val partial = rangeHeader != null
        val headers = buildString {
            append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: $remaining\r\n")
            append("Accept-Ranges: bytes\r\n")
            if (partial) append("Content-Range: bytes $offset-${total - 1}/$total\r\n")
            append("Content-Disposition: attachment; filename=\"$downloadName\"\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray())
        if (headOnly) return

        announceBulkWork()
        runCatching {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY)
        }
        RandomAccessFile(file, "r").use { input ->
            input.seek(offset)
            val buffer = ByteArray(STREAM_BUFFER_SIZE)
            var left = remaining
            while (left > 0L) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (read < 0) break
                out.write(buffer, 0, read)
                left -= read
            }
        }
        out.flush()
    }

    private fun parseRangeStart(header: String?, total: Long): Long? {
        if (header == null) return 0L
        val match = Regex("^bytes=(\\d+)-$").matchEntire(header.trim()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        return start.takeIf { it in 0 until total }
    }

    private fun serveBytes(
        out: java.io.OutputStream,
        bytes: ByteArray,
        contentType: String,
        headOnly: Boolean,
    ) {
        val headers = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        out.write(headers.toByteArray())
        if (!headOnly) out.write(bytes)
    }

    /**
     * Arms a background snapshot build unless one is already running or done.
     * FAILED re-arms (each receiver poll retries), so transient causes — a
     * catalogue sync briefly holding the board-DB write lock — heal without
     * user interaction.
     */
    private fun ensureSnapshotBuilding(protocolVersion: Int = LocalShareProtocol.VERSION_V2) {
        val live = boardDbFile ?: return
        if (snapshotDir == null || !live.exists()) return
        val (startWorker, generation) = synchronized(snapshotLock) {
            val state = if (protocolVersion == LocalShareProtocol.VERSION_V2) v2SnapState else snapState
            if (state == SnapState.BUILDING || state == SnapState.READY) return
            if (protocolVersion == LocalShareProtocol.VERSION_V2) v2SnapState = SnapState.BUILDING
            else snapState = SnapState.BUILDING
            snapshotBuildSequencer.request(protocolVersion) to snapshotBuildGeneration
        }
        // A receiver that already has this APK can arm /board.db directly;
        // don't wait for a file stream before giving SQLite exclusive CPU.
        announceBulkWork()
        if (startWorker) {
            launchSnapshotBuild(live, protocolVersion, generation)
        }
    }

    private fun launchSnapshotBuild(
        live: File,
        protocolVersion: Int,
        generation: Long,
    ) {
        thread(isDaemon = true, name = "apk-snapshot-build-v$protocolVersion") {
            runCatching {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY)
            }
            val startMs = System.currentTimeMillis()
            var built: BuiltSnapshot? = null
            var accepted = false
            var nextProtocolVersion: Int? = null
            // Keep the physical work lock through result adoption/cleanup. A
            // stopped v1 worker and a newly armed v1 worker use the same file
            // names, so releasing it before stale cleanup would let the old
            // worker delete the new worker's files.
            synchronized(snapshotBuildWorkLock) {
                val shouldBuild = synchronized(snapshotLock) {
                    generation == snapshotBuildGeneration &&
                        snapshotBuildSequencer.activeProtocolVersion == protocolVersion &&
                        snapshotState(protocolVersion) == SnapState.BUILDING
                }
                if (shouldBuild) built = buildBoardDbSnapshot(live, protocolVersion)
                synchronized(snapshotLock) {
                    // stop() may have invalidated this session while SQLite was
                    // folding the copy. Never resurrect its state or artifacts.
                    val current = generation == snapshotBuildGeneration &&
                        snapshotBuildSequencer.activeProtocolVersion == protocolVersion &&
                        snapshotState(protocolVersion) == SnapState.BUILDING
                    if (!current) {
                        built?.raw?.delete()
                        built?.compressed?.delete()
                    } else {
                        accepted = true
                        val completed = built
                        if (completed != null) {
                            if (protocolVersion == LocalShareProtocol.VERSION_V2) {
                                v2SnapshotFile = completed.raw
                                v2CompressedSnapshotFile = completed.compressed
                                v2SnapshotMetadata = completed.metadata
                                v2SnapState = SnapState.READY
                            } else {
                                snapshotFile = completed.raw
                                compressedSnapshotFile = completed.compressed
                                snapshotMetadata = completed.metadata
                                snapState = SnapState.READY
                                persistSnapshotCache(
                                    completed.metadata,
                                    completed.sourceFingerprint,
                                )
                            }
                        } else {
                            if (protocolVersion == LocalShareProtocol.VERSION_V2) {
                                v2SnapState = SnapState.FAILED
                            } else {
                                snapState = SnapState.FAILED
                            }
                        }
                        nextProtocolVersion = snapshotBuildSequencer.complete(protocolVersion)
                    }
                }
            }
            val secs = (System.currentTimeMillis() - startMs) / 1000
            val completed = built
            if (accepted && completed != null) {
                Log.i(
                    "LocalApkServer",
                    "board-DB snapshot ready in ${secs}s " +
                        "(${completed.raw.length() / 1024 / 1024} MB raw, " +
                        "${completed.compressed.length() / 1024 / 1024} MB gzip)",
                )
            } else if (accepted) {
                Log.w("LocalApkServer", "board-DB snapshot build failed after ${secs}s — will retry on next request")
            }
            nextProtocolVersion?.let { next ->
                launchSnapshotBuild(live, next, generation)
            }
        }
    }

    private fun snapshotState(protocolVersion: Int): SnapState =
        if (protocolVersion == LocalShareProtocol.VERSION_V2) v2SnapState else snapState

    private fun announceBulkWork() {
        if (bulkTransferAnnounced.compareAndSet(false, true)) {
            onBulkTransferStarted?.invoke()
        }
    }

    /**
     * Snapshot the board DB before serving it. cruxcoach.db runs in WAL
     * mode: streaming the live file raw (a) silently drops whatever still
     * sits in the -wal file — the receiver misses the newest climbs — and
     * (b) races concurrent checkpoints: a page rewritten mid-transfer hands
     * the receiver a torn file that fails import with "database disk image
     * is malformed".
     *
     * Consistency does NOT rely on the live checkpoint succeeding (the
     * app's own connections can keep `wal_checkpoint(TRUNCATE)` partial —
     * its result is best-effort): under BEGIN IMMEDIATE (no writer can
     * commit, no checkpoint can move pages) we copy the main file AND the
     * -wal as a pair, then fold the pair on the PRIVATE copy — where ours
     * is the only connection, so that checkpoint provably completes.
     *
     * The same private pass runs [LocalShareSchema.SNAPSHOT_SCRUB] and
     * rewrites it, so the served file is a single, complete, draft-free
     * SQLite database.
     *
     * @return the snapshot, or null when it could not be produced —
     *   the caller must fail the request rather than serve the live file.
     *
     * Runs on the [ensureSnapshotBuilding] worker thread — NOT under
     * [snapshotLock] (the build takes minutes; holding the lock would make
     * /board.db block instead of answering 503).
     */
    private fun buildBoardDbSnapshot(live: File, protocolVersion: Int): BuiltSnapshot? {
        val v2 = protocolVersion == LocalShareProtocol.VERSION_V2
        val snap = File(snapshotDir, if (v2) V2_SNAPSHOT_NAME else SNAPSHOT_NAME)
        val compressed = File(snapshotDir, if (v2) V2_COMPRESSED_SNAPSHOT_NAME else COMPRESSED_SNAPSHOT_NAME)
        val snapWal = File(snap.path + "-wal")
        val snapShm = File(snap.path + "-shm")
        return try {
            requireSpaceForSnapshot(live, snap)
            var copiedFingerprint: SourceFingerprint? = null
            val db = android.database.sqlite.SQLiteDatabase.openDatabase(
                live.absolutePath, null,
                android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
            )
            try {
                // PRAGMAs return a result row on Android — rawQuery, not execSQL.
                // 30s busy timeout: a catalogue sync's write bursts can hold the
                // lock well past the previous 5s, failing the whole build for a
                // transient reason.
                db.rawQuery("PRAGMA busy_timeout = 30000", null).use { it.moveToFirst() }
                // Best-effort pre-fold to keep the copied -wal small; the
                // pair-copy below is correct even when this stays partial.
                db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
                db.execSQL("BEGIN IMMEDIATE")
                try {
                    live.copyTo(snap, overwrite = true)
                    val liveWal = File(live.path + "-wal")
                    if (liveWal.exists()) liveWal.copyTo(snapWal, overwrite = true)
                    else snapWal.delete()
                    // Never copy the -shm: it's a volatile index for the
                    // LIVE wal; SQLite rebuilds it for the copied pair.
                    snapShm.delete()
                    copiedFingerprint = sourceFingerprint(live)
                } finally {
                    db.execSQL("ROLLBACK")
                }
            } finally {
                db.close()
            }
            scrubAndCompactBoardDbSnapshot(snap, includeQuantum = v2)
            // Compression happens only after SQLite has folded the copied WAL,
            // scrubbed private rows and rewritten the result. Therefore both
            // hashes describe one immutable, internally consistent snapshot.
            ShareCompression.gzip(snap, compressed)
            val schemaVersion = android.database.sqlite.SQLiteDatabase.openDatabase(
                snap.absolutePath,
                null,
                android.database.sqlite.SQLiteDatabase.OPEN_READONLY,
            ).use { snapshotDb ->
                snapshotDb.rawQuery("PRAGMA user_version", null).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getInt(0) else 0
                }
            }
            val catalogues = android.database.sqlite.SQLiteDatabase.openDatabase(
                snap.absolutePath,
                null,
                android.database.sqlite.SQLiteDatabase.OPEN_READONLY,
            ).use { snapshotDb ->
                snapshotDb.rawQuery(
                    """
                    SELECT COALESCE(board_brand, 'kilter'), COUNT(*)
                    FROM climbs
                    WHERE is_listed = 1 AND COALESCE(source, '') NOT IN ('nostr','local')
                    GROUP BY COALESCE(board_brand, 'kilter')
                    ORDER BY COALESCE(board_brand, 'kilter')
                    """.trimIndent(),
                    null,
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            add(
                                LocalShareProtocol.BoardCatalogue(
                                    boardBrand = cursor.getString(0),
                                    climbCount = cursor.getLong(1),
                                ),
                            )
                        }
                    }
                }
            }
            reportMissingSpace(null)
            BuiltSnapshot(
                raw = snap,
                compressed = compressed,
                metadata = SnapshotMetadata(
                    compressedSha256 = LocalShareProtocol.sha256(compressed),
                    uncompressedSha256 = LocalShareProtocol.sha256(snap),
                    uncompressedSizeBytes = snap.length(),
                    schemaVersion = schemaVersion,
                    catalogues = catalogues,
                ),
                sourceFingerprint = checkNotNull(copiedFingerprint),
            )
        } catch (e: Exception) {
            Log.w("LocalApkServer", "board-DB snapshot failed — refusing to serve the live file", e)
            // A disk that filled up on the way counts the same as one that was too full to begin.
            if (isOutOfSpace(e)) reportMissingSpace((e as? OutOfSpace)?.missingBytes ?: spaceForSnapshot(live) / 4)
            snap.delete()
            snapWal.delete()
            snapShm.delete()
            compressed.delete()
            null
        }
    }

    private class OutOfSpace(val missingBytes: Long) : IOException("$missingBytes bytes short for the board snapshot")

    /** The copy and its rewritten form stand side by side for a moment; the second has no lookup
     *  indexes and is a good half of the first. The compressed file follows when the copy is gone. */
    private fun spaceForSnapshot(live: File): Long {
        val size = live.length() + File(live.path + "-wal").length()
        return size + size * 3 / 4 + LocalTransferLimits.RESERVE_BYTES
    }

    private fun requireSpaceForSnapshot(live: File, snap: File) {
        val dir = snapshotDir ?: return
        // Leftovers of an earlier try make room.
        File(snap.path + COMPACT_SUFFIX).delete()
        val missing = spaceForSnapshot(live) - (usableSpace(dir) + snap.length())
        if (missing > 0) throw OutOfSpace(missing)
    }

    private fun isOutOfSpace(error: Throwable): Boolean = generateSequence(error) { it.cause }.any {
        it is OutOfSpace || it is android.database.sqlite.SQLiteFullException ||
            (it as? android.system.ErrnoException)?.errno == android.system.OsConstants.ENOSPC
    }

    private fun reportMissingSpace(missingBytes: Long?) {
        val before = missingSpace
        missingSpace = missingBytes
        if (before != missingBytes) onMissingSpace?.invoke(missingBytes)
    }

    /**
     * Reuses the expensive scrub/rewrite/gzip result across share sessions.
     * The cache is accepted only when every live SQLite file attribute still
     * matches the point at which the consistent main/WAL pair was copied.
     */
    private fun restoreCachedSnapshot() {
        val live = boardDbFile ?: return
        val dir = snapshotDir ?: return
        if (!live.exists()) return
        val compressed = File(dir, COMPRESSED_SNAPSHOT_NAME)
        val metadataFile = File(dir, SNAPSHOT_METADATA_NAME)
        if (!compressed.exists()) {
            if (metadataFile.exists()) discardCachedSnapshot(dir)
            return
        }
        if (!metadataFile.exists()) {
            Log.i("LocalApkServer", "Discarding unverified snapshot cache without metadata")
            discardCachedSnapshot(dir)
            return
        }
        val restored = runCatching {
            val json = org.json.JSONObject(metadataFile.readText())
            check(
                json.getInt("snapshotScrubContractVersion") ==
                    SNAPSHOT_SCRUB_CONTRACT_VERSION,
            ) { "snapshot scrub contract changed" }
            val source = json.getJSONObject("source")
            val expected = SourceFingerprint(
                mainLength = source.getLong("mainLength"),
                mainModified = source.getLong("mainModified"),
                walLength = source.getLong("walLength"),
                walModified = source.getLong("walModified"),
            )
            check(sourceFingerprint(live) == expected) { "board database changed" }
            check(json.getLong("compressedSizeBytes") == compressed.length()) {
                "compressed snapshot size changed"
            }
            val cataloguesJson = json.getJSONArray("catalogues")
            val catalogues = buildList {
                for (index in 0 until cataloguesJson.length()) {
                    val item = cataloguesJson.getJSONObject(index)
                    add(
                        LocalShareProtocol.BoardCatalogue(
                            boardBrand = item.getString("boardBrand"),
                            climbCount = item.getLong("climbCount"),
                        ),
                    )
                }
            }
            SnapshotMetadata(
                compressedSha256 = json.getString("compressedSha256"),
                uncompressedSha256 = json.getString("uncompressedSha256"),
                uncompressedSizeBytes = json.getLong("uncompressedSizeBytes"),
                schemaVersion = json.getInt("schemaVersion"),
                catalogues = catalogues,
            )
        }.getOrElse { error ->
            Log.i("LocalApkServer", "Discarding stale snapshot cache: ${error.message}")
            discardCachedSnapshot(dir)
            return
        }
        synchronized(snapshotLock) {
            compressedSnapshotFile = compressed
            snapshotMetadata = restored
            snapState = SnapState.READY
        }
        Log.i(
            "LocalApkServer",
            "Reused board-DB snapshot cache (${compressed.length() / 1024 / 1024} MB gzip)",
        )
    }

    private fun discardCachedSnapshot(dir: File) {
        listOf(
            SNAPSHOT_NAME,
            "$SNAPSHOT_NAME-wal",
            "$SNAPSHOT_NAME-shm",
            COMPRESSED_SNAPSHOT_NAME,
            SNAPSHOT_METADATA_NAME,
            "$SNAPSHOT_METADATA_NAME.tmp",
        ).forEach { name ->
            File(dir, name).delete()
        }
    }

    private fun persistSnapshotCache(
        metadata: SnapshotMetadata,
        source: SourceFingerprint,
    ) {
        val dir = snapshotDir ?: return
        val target = File(dir, SNAPSHOT_METADATA_NAME)
        val temporary = File(dir, "$SNAPSHOT_METADATA_NAME.tmp")
        runCatching {
            val catalogues = org.json.JSONArray().apply {
                metadata.catalogues.forEach { catalogue ->
                    put(
                        org.json.JSONObject()
                            .put("boardBrand", catalogue.boardBrand)
                            .put("climbCount", catalogue.climbCount),
                    )
                }
            }
            temporary.writeText(
                org.json.JSONObject()
                    .put("snapshotScrubContractVersion", SNAPSHOT_SCRUB_CONTRACT_VERSION)
                    .put("source", org.json.JSONObject()
                        .put("mainLength", source.mainLength)
                        .put("mainModified", source.mainModified)
                        .put("walLength", source.walLength)
                        .put("walModified", source.walModified))
                    .put("compressedSizeBytes", compressedSnapshotFile?.length() ?: 0L)
                    .put("compressedSha256", metadata.compressedSha256)
                    .put("uncompressedSha256", metadata.uncompressedSha256)
                    .put("uncompressedSizeBytes", metadata.uncompressedSizeBytes)
                    .put("schemaVersion", metadata.schemaVersion)
                    .put("catalogues", catalogues)
                    .toString(),
            )
            check(temporary.renameTo(target)) { "metadata rename failed" }
        }.onFailure { error ->
            temporary.delete()
            Log.w("LocalApkServer", "Could not persist snapshot cache metadata", error)
        }
    }

    private fun sourceFingerprint(live: File): SourceFingerprint {
        val wal = File(live.path + "-wal")
        return SourceFingerprint(
            mainLength = live.length(),
            mainModified = live.lastModified(),
            walLength = if (wal.exists()) wal.length() else 0L,
            walModified = if (wal.exists()) wal.lastModified() else 0L,
        )
    }

    private fun serve404(out: java.io.OutputStream) {
        val body = "404 Not Found"
        val headers = "HTTP/1.1 404 Not Found\r\n" +
            "Content-Length: ${body.length}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(headers.toByteArray())
        out.write(body.toByteArray())
    }

    private fun serveMethodNotAllowed(out: java.io.OutputStream) {
        val body = "405 Method Not Allowed"
        val headers = "HTTP/1.1 405 Method Not Allowed\r\n" +
            "Allow: GET, HEAD, POST\r\n" +
            "Content-Length: ${body.length}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(headers.toByteArray())
        out.write(body.toByteArray())
    }

    private fun serve503(out: java.io.OutputStream) {
        val body = "503 Snapshot unavailable — retry in a moment"
        val headers = "HTTP/1.1 503 Service Unavailable\r\n" +
            "Content-Length: ${body.length}\r\n" +
            "Retry-After: 5\r\n" +
            "Connection: close\r\n\r\n"
        out.write(headers.toByteArray())
        out.write(body.toByteArray())
    }

    private fun serveNoContent(out: java.io.OutputStream) {
        out.write(
            "HTTP/1.1 204 No Content\r\n".toByteArray() +
                "Content-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(),
        )
    }

    private fun serveConflict(out: java.io.OutputStream) {
        out.write(
            "HTTP/1.1 409 Conflict\r\n".toByteArray() +
                "Content-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(),
        )
    }

    companion object {
        /** Fixed port for auto-discovery by receivers (WiFi Direct group owner = 192.168.49.1). */
        const val LOCAL_SHARE_PORT = 4949
        const val AUTO_SHUTDOWN_MS = 15 * 60 * 1000L
        private const val CLIENT_READ_TIMEOUT_MS = 30_000
        private const val MAX_CONCURRENT_CLIENTS = 8
        private const val MAX_REQUEST_LINE_BYTES = 8 * 1024
        private const val MAX_REQUEST_HEADERS = 32
        private const val MAX_REQUEST_HEAD_BYTES = 16 * 1024
        private const val STREAM_BUFFER_SIZE = 512 * 1024
        private const val SOCKET_BUFFER_SIZE = 1024 * 1024
        /** Checkpointed board-DB copy in cacheDir; see [buildBoardDbSnapshot]. */
        const val SNAPSHOT_NAME = "board_share_snapshot.db"
        const val COMPRESSED_SNAPSHOT_NAME = "board_share_snapshot.db.gz"
        const val V2_SNAPSHOT_NAME = "board_share_snapshot_v2.db"
        const val V2_COMPRESSED_SNAPSHOT_NAME = "board_share_snapshot_v2.db.gz"
        /** Session-only compressed Shiny Wall family artifact (and its source copy). */
        const val SHINYWALL_SHARE_NAME = "board_share_shinywall.sqlite3.gz"
        internal const val SNAPSHOT_METADATA_NAME = "board_share_snapshot.meta.json"
        /** Exact generation of the privacy + compatibility scrub contract.
         *  2: beta links leave without picture addresses. */
        internal const val SNAPSHOT_SCRUB_CONTRACT_VERSION = 2

        private val LANDING_HTML = """
<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
  <meta name="theme-color" content="#0b0b0d">
  <title>Install CruxCoach</title>
  <style>
    :root {
      color-scheme: dark;
      --bg:#0b0b0d; --surface:#17171b; --surface2:#202027;
      --line:#303038; --text:#f7f7f8; --muted:#aaaab3;
      --orange:#ff9500; --orange2:#ffb13b; --green:#38d67a;
    }
    * { box-sizing:border-box; }
    body {
      margin:0; min-height:100vh; color:var(--text);
      font-family:Inter,Roboto,-apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif;
      background:
        radial-gradient(700px 420px at 50% -120px,rgba(255,149,0,.24),transparent 65%),
        var(--bg);
      -webkit-font-smoothing:antialiased;
    }
    main { width:min(100% - 32px,460px); margin:0 auto; padding:34px 0 max(30px,env(safe-area-inset-bottom)); }
    header { text-align:center; margin-bottom:24px; }
    .logo { width:82px; height:82px; margin:0 auto 15px; display:block; border-radius:22px; box-shadow:0 15px 42px rgba(255,149,0,.2); }
    h1 { margin:0; font-size:30px; line-height:1.15; letter-spacing:-.8px; }
    .subtitle { margin:8px auto 0; max-width:330px; color:var(--muted); font-size:15px; line-height:1.5; }
    .badge {
      display:inline-flex; gap:7px; align-items:center; margin-top:14px; padding:7px 11px;
      border:1px solid rgba(56,214,122,.28); border-radius:99px;
      color:#84e9ae; background:rgba(56,214,122,.08); font-size:12px; font-weight:700;
    }
    .dot { width:7px; height:7px; border-radius:50%; background:var(--green); box-shadow:0 0 0 4px rgba(56,214,122,.12); }
    .card {
      padding:22px; border:1px solid var(--line); border-radius:22px;
      background:linear-gradient(180deg,rgba(255,255,255,.025),transparent),var(--surface);
      box-shadow:0 18px 50px rgba(0,0,0,.25);
    }
    .version { display:flex; justify-content:space-between; gap:12px; color:var(--muted); font-size:13px; }
    .version strong { color:var(--text); font-weight:650; }
    .action {
      display:flex; align-items:center; justify-content:center; gap:10px; width:100%;
      margin:19px 0 0; padding:16px 18px; border-radius:15px; color:#171006;
      background:linear-gradient(135deg,var(--orange2),var(--orange));
      box-shadow:0 10px 26px rgba(255,149,0,.22); text-decoration:none;
      font-size:17px; font-weight:800; transition:transform .12s ease,filter .12s ease;
    }
    .action:active { transform:scale(.985); filter:brightness(.94); }
    .action svg { width:21px; height:21px; fill:currentColor; }
    .action.secondary {
      margin:18px 0 0; padding:10px 14px; border-radius:12px;
      color:var(--muted); background:transparent; border:1px solid var(--line);
      box-shadow:none; font-size:13px; font-weight:650;
    }
    .hint { margin:10px 0 0; color:var(--muted); text-align:center; font-size:12px; }
    .steps { margin:21px 0 0; padding:0; list-style:none; }
    .steps li { display:grid; grid-template-columns:31px 1fr; gap:12px; position:relative; padding:0 0 19px; }
    .steps li:last-child { padding-bottom:0; }
    .steps li:not(:last-child)::after { content:""; position:absolute; left:15px; top:31px; bottom:2px; width:1px; background:var(--line); }
    .num {
      width:31px; height:31px; display:grid; place-items:center; z-index:1;
      border-radius:50%; color:var(--orange2); background:var(--surface2);
      border:1px solid #3b352e; font-size:13px; font-weight:800;
    }
    .steps h2 { margin:2px 0 3px; font-size:15px; line-height:1.35; }
    .steps p { margin:0; color:var(--muted); font-size:13px; line-height:1.45; }
    .auto {
      display:flex; gap:10px; align-items:flex-start; margin-top:20px; padding:13px 14px;
      border-radius:14px; background:rgba(56,214,122,.07); border:1px solid rgba(56,214,122,.18);
      color:#b5f2ce; font-size:13px; line-height:1.45;
    }
    .auto b { color:#e8fff1; }
    .shield { flex:0 0 auto; margin-top:1px; }
    footer { margin-top:18px; text-align:center; color:#777781; font-size:11px; line-height:1.55; }
    [data-lang] { display:none; }
    html.de [data-lang="de"],html:not(.de) [data-lang="en"] { display:block; }
    @media (prefers-reduced-motion:no-preference) { .card { animation:rise .35s ease-out both; } @keyframes rise { from { opacity:0; transform:translateY(8px); } } }
  </style>
</head>
<body>
  <main>
    <header>
      <svg class="logo" viewBox="0 0 512 512" role="img" aria-label="CruxCoach">
        <defs>
          <radialGradient id="gL" cx="256" cy="256" r="210" gradientUnits="userSpaceOnUse"><stop offset="40%" stop-color="#FF8C2A"/><stop offset="100%" stop-color="#B84400"/></radialGradient>
          <radialGradient id="gR" cx="256" cy="256" r="210" gradientUnits="userSpaceOnUse"><stop offset="40%" stop-color="#E05800"/><stop offset="100%" stop-color="#8C3000"/></radialGradient>
          <radialGradient id="gX" cx="256" cy="256" r="80" gradientUnits="userSpaceOnUse"><stop offset="0%" stop-color="#FFD080"/><stop offset="100%" stop-color="#E08A00"/></radialGradient>
        </defs>
        <rect width="512" height="512" rx="96" fill="#000"/>
        <path d="M252 56A200 200 0 1 0 248 456L248 384A128 128 0 1 1 252 128Z" fill="url(#gL)"/>
        <path d="M260 456A200 200 0 1 0 264 56L264 128A128 128 0 1 1 260 384Z" fill="url(#gR)"/>
        <polygon points="192,214 214,192 256,234 298,192 320,214 274,256 320,298 298,320 256,278 214,320 192,298 238,256" fill="url(#gX)" stroke="#fff" stroke-width="1" stroke-opacity=".15"/>
      </svg>
      <h1>CruxCoach</h1>
      <p class="subtitle" data-lang="de">Direkt vom Gerät neben dir installieren — ohne Internet.</p>
      <p class="subtitle" data-lang="en">Install directly from the nearby device — no internet needed.</p>
      <div class="badge"><span class="dot"></span><span data-lang="de">Lokale Verbindung</span><span data-lang="en">Local connection</span></div>
    </header>

    <section class="card">
      <div class="version">
        <span><span data-lang="de">Version</span><span data-lang="en">Version</span> <strong>{{VERSION_NAME}}</strong></span>
        <span><strong>{{APK_SIZE_MB}} MB</strong></span>
      </div>
      <a class="action" href="/CruxCoach.apk" download>
        <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M11 3h2v10.17l3.59-3.58L18 11l-6 6-6-6 1.41-1.41L11 13.17V3zm-5 16h12v2H6v-2z"/></svg>
        <span data-lang="de">CruxCoach installieren</span><span data-lang="en">Install CruxCoach</span>
      </a>
      <a class="action secondary" href="{{OPEN_APP_URI_HTML}}">
        <span data-lang="de">Schon installiert? CruxCoach öffnen</span><span data-lang="en">Already installed? Open CruxCoach</span>
      </a>
      <p class="hint" data-lang="de">APK · direkt über dieses WLAN</p>
      <p class="hint" data-lang="en">APK · transferred directly over this Wi-Fi</p>

      <ol class="steps">
        <li><span class="num">1</span><div><h2 data-lang="de">CruxCoach installieren</h2><h2 data-lang="en">Install CruxCoach</h2><p data-lang="de">Lade die APK herunter, bestätige die Installation und tippe danach auf Öffnen.</p><p data-lang="en">Download the APK, confirm installation, then tap Open.</p></div></li>
        <li><span class="num">2</span><div><h2 data-lang="de">Board-Daten übernehmen</h2><h2 data-lang="en">Transfer board data</h2><p data-lang="de">Bleib in diesem WLAN. CruxCoach erkennt die Freigabe und übernimmt die verfügbaren Board-Kataloge.</p><p data-lang="en">Stay on this Wi-Fi. CruxCoach detects the share and transfers the available board catalogues.</p></div></li>
      </ol>

      <div class="auto"><span class="shield">✓</span><span data-lang="de"><b>Kein Zurückkehren zu dieser Seite nötig.</b> Download, Import und Finalisierung laufen mit sichtbarem Fortschritt direkt in CruxCoach.</span><span data-lang="en"><b>No need to return to this page.</b> Download, import and finalization continue with visible progress inside CruxCoach.</span></div>
    </section>

    <footer data-lang="de">Direkte Übertragung im lokalen WLAN · Es werden keine Daten ins Internet gesendet.</footer>
    <footer data-lang="en">Direct transfer on the local Wi-Fi · Nothing is sent to the internet.</footer>
  </main>
  <script>if((navigator.language||"").toLowerCase().startsWith("de"))document.documentElement.classList.add("de");</script>
</body>
</html>
""".trimIndent()
    }
}
