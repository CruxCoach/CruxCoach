package com.cruxcoach.android.ui.bodystat

import android.content.Context
import android.content.res.Resources
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cruxcoach.android.R
import com.cruxcoach.android.data.CruxCoachCsvArchive
import com.cruxcoach.android.data.CruxCoachExcelWorkbook
import com.cruxcoach.android.nostr.NostrIdentity
import com.cruxcoach.data.CruxCoachBackup
import com.cruxcoach.data.CruxCoachBackup.Category
import com.cruxcoach.data.TransactionRunner
import com.cruxcoach.data.repository.*
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import javax.inject.Inject

enum class DataExchangeFormat { JSON, CSV_ZIP, EXCEL }

/** Categories available in the manual JSON/CSV export/import UI.
 *
 * Keep this list aligned with data users can actually create or inspect in the
 * released app. 0.2.4 opened training (logger, check-ins, injuries), body
 * measurements and fueling, so those three are listed; the older 0.1.x
 * profile, assessment, workout, generic climb-log and training-plan rows stay
 * hidden because nothing in the app shows them. Playlists are included in
 * [Category.CLIMB_LISTS]. Private climb notes and timed board sessions (the year
 * in review counts them) travel with [Category.BOARD_LOGBOOK] instead of
 * occupying a separate UI category.
 *
 * [com.cruxcoach.android.nostr.backup.BackupRepository] deliberately continues
 * to use every codec category for automatic full recovery. When a hidden
 * feature gets a real user-facing entry point, add its category here as part of
 * that feature.
 */
val VISIBLE_CATEGORIES: Set<Category> = setOf(
    Category.BOARD_LOGBOOK,
    Category.CLIMB_LISTS,
    Category.OWN_CLIMBS,
    Category.TRAINING,
    Category.BODY_STATS,
    Category.FUEL,
    Category.HEALTH,
)

/** Athlete data (training, body, fueling, injuries) is nested; only the JSON backup carries it. */
val JSON_ONLY_CATEGORIES: Set<Category> = setOf(Category.TRAINING, Category.BODY_STATS, Category.FUEL, Category.HEALTH)

/** Health data is exported only when the athlete ticks it (research/safety-regulation.md §3.6). */
val OPT_IN_CATEGORIES: Set<Category> = setOf(Category.HEALTH)

/** Categories a manual export in [format] can actually write. */
fun categoriesFor(format: DataExchangeFormat): Set<Category> =
    if (format == DataExchangeFormat.JSON) VISIBLE_CATEGORIES else VISIBLE_CATEGORIES - JSON_ONLY_CATEGORIES

/** Translate the compact manual selection into the more granular wire format. */
internal fun Set<Category>.withLogbookParts(): Set<Category> =
    if (Category.BOARD_LOGBOOK in this) this + LOGBOOK_PARTS else this

/** Written and read with the logbook, without a tick box of their own. */
private val LOGBOOK_PARTS = setOf(Category.CLIMB_NOTES, Category.BOARD_SESSIONS)

/** Collapse wire-format notes and sessions back into the user-facing logbook category. */
internal fun Set<Category>.toManualCategories(): Set<Category> = buildSet {
    addAll(this@toManualCategories.intersect(VISIBLE_CATEGORIES))
    if (this@toManualCategories.any { it in LOGBOOK_PARTS }) add(Category.BOARD_LOGBOOK)
}

data class DataExchangeState(
    // Export
    val exportFormat: DataExchangeFormat = DataExchangeFormat.JSON,
    val exportCategories: Set<Category> = VISIBLE_CATEGORIES - OPT_IN_CATEGORIES,
    val isExporting: Boolean = false,
    val pendingShare: ExportShare? = null,

    // Import — two-phase: preview → confirm
    val isLoadingPreview: Boolean = false,
    val importPreview: CruxCoachBackup.ImportPreview? = null,
    val importCategories: Set<Category> = emptySet(),
    val pendingImportJson: String? = null,
    val isImporting: Boolean = false,
    /** A catalogue is still loading: the import runs anyway, the screen
     *  says what gets linked once the catalogue is in. */
    val catalogueLoading: Boolean = false,
    /** Set when the preview detected that the backup's `nostrPubkey`
     *  envelope field doesn't match the active signer. Drives a one-shot
     *  warning dialog in the UI; the user picks "import anyway" or
     *  "cancel". */
    val importPubkeyMismatch: Boolean = false,
    val importSourcePubkey: String? = null,
    /** Persists across the Mismatch dialog being dismissed: `true` once
     *  the user has explicitly accepted importing across an nsec
     *  boundary (lost-key recovery, deliberate identity migration). UI
     *  shows a persistent inline banner while this is `true` so the
     *  user can't forget the override before tapping "Import"; the
     *  ViewModel passes `expectedNostrPubkey = null` into the codec on
     *  this branch and emits an audit-log line. The default-path
     *  (`false`) wires `expectedNostrPubkey = currentPubkey` so the
     *  codec hard-refuses any mismatch — closes the historical bypass
     *  where the codec defense was dead-code on this UI flow. */
    val importMismatchAccepted: Boolean = false,

    // Feedback
    val message: String? = null,
    val error: String? = null
)

/** The ticked categories the chosen format can write; the others stay ticked for a switch back to JSON. */
internal val DataExchangeState.writtenCategories: Set<Category>
    get() = exportCategories.intersect(categoriesFor(exportFormat))

/** What the app says after writing a file: "3 categories exported (128 entries)". */
internal fun exportedMessage(resources: Resources, categories: Int, entries: Int?): String {
    val exported = resources.getQuantityString(R.plurals.export_categories_exported, categories, categories)
    return if (entries == null) exported else "$exported (${resources.getQuantityString(R.plurals.export_entries, entries, entries)})"
}

/** The time of an export with its offset, so that another phone or program reads the same moment. */
internal fun exportTime(now: OffsetDateTime = OffsetDateTime.now()): String =
    now.truncatedTo(ChronoUnit.SECONDS).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

data class ExportShare(val uri: Uri, val mimeType: String)

@HiltViewModel
class DataExchangeViewModel @Inject constructor(
    private val userRepository: UserRepository,
    private val bodyStatRepository: BodyStatRepository,
    private val workoutRepository: WorkoutRepository,
    private val climbRepository: ClimbRepository,
    private val planRepository: PlanRepository,
    private val personalBoardRepo: PersonalBoardRepository,
    /** Board (unencrypted) repository — sourced for the v3 own-climb
     *  payload (FEAT-008 §4). See [CruxCoachBackup.export] for the
     *  cross-DB rationale. */
    private val boardRepository: com.cruxcoach.data.repository.BoardRepository,
    private val transactionRunner: TransactionRunner,
    /** Active-signer abstraction — same source of identity as
     *  [com.cruxcoach.android.nostr.backup.BackupRepository]. The previous
     *  direct [com.cruxcoach.android.nostr.NostrKeyStore] use resolved the
     *  LOCAL keypair, which for an Amber (external signer) user is a
     *  different identity: exports silently dropped their authored climbs
     *  and importing their own backup raised a bogus pubkey-mismatch (it
     *  also side-effect-created a fresh local key). */
    private val nostrSigner: NostrIdentity,
    private val boardSyncManager: com.cruxcoach.android.data.BoardSyncManager,
    /** Own climbs need the board DB, which a catalogue import holds: they are
     *  written now or staged, the logbook itself never waits. */
    private val pendingImports: com.cruxcoach.android.data.PendingImports,
    /** Training, body and fueling (athlete database, FEAT-066..068). */
    private val athleteService: dagger.Lazy<com.cruxcoach.android.athlete.AthleteService>,
    @param:ApplicationContext private val context: Context
) : ViewModel() {

    private val _state = MutableStateFlow(DataExchangeState())
    val state: StateFlow<DataExchangeState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            boardSyncManager.state.collect { sync ->
                _state.update { it.copy(catalogueLoading = sync.isSyncing) }
            }
        }
    }

    // ── Export categories ───────────────────────────────────────

    fun setExportFormat(format: DataExchangeFormat) {
        _state.update { it.copy(exportFormat = format) }
    }

    fun toggleExportCategory(category: Category) {
        _state.update { s ->
            val current = s.exportCategories.toMutableSet()
            if (category in current) current.remove(category) else current.add(category)
            s.copy(exportCategories = current)
        }
    }

    fun selectAllExportCategories() {
        _state.update { it.copy(exportCategories = categoriesFor(it.exportFormat) - OPT_IN_CATEGORIES) }
    }

    fun deselectAllExportCategories() {
        _state.update { it.copy(exportCategories = emptySet()) }
    }

    // ── Export ───────────────────────────────────────────────────

    fun exportBackup(uri: Uri) {
        val s = _state.value
        if (s.exportCategories.isEmpty()) {
            _state.update { it.copy(error = context.getString(R.string.error_select_category)) }
            return
        }
        _state.update { it.copy(isExporting = true, error = null, message = null) }
        viewModelScope.launch {
            try {
                val export = withContext(Dispatchers.IO) {
                    buildExport(s).also { content ->
                        context.contentResolver.openOutputStream(uri, "wt")?.use { stream ->
                            stream.write(content.bytes)
                        } ?: throw Exception(context.getString(R.string.error_cannot_open_file))
                    }
                }
                val label = exportedMessage(context.resources, s.writtenCategories.size, export.entries) + trainingMissingNote(export)
                _state.update { it.copy(isExporting = false, message = label) }
            } catch (e: Exception) {
                _state.update { it.copy(isExporting = false, error = context.getString(R.string.error_export_failed, e.message ?: "")) }
            }
        }
    }

    fun shareExport() {
        val s = _state.value
        if (s.exportCategories.isEmpty()) {
            _state.update { it.copy(error = context.getString(R.string.error_select_category)) }
            return
        }
        _state.update { it.copy(isExporting = true, error = null, message = null) }
        viewModelScope.launch {
            try {
                var export: ExportBytes? = null
                val share = withContext(Dispatchers.IO) {
                    val file = File(context.cacheDir, exportFilename(s.exportFormat))
                    file.writeBytes(buildExport(s).also { export = it }.bytes)
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        file,
                    )
                    ExportShare(uri, exportMimeType(s.exportFormat))
                }
                val note = export?.let { trainingMissingNote(it).trim() }?.takeIf { it.isNotEmpty() }
                _state.update { it.copy(isExporting = false, pendingShare = share, message = note) }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isExporting = false,
                        error = context.getString(R.string.error_export_failed, e.message ?: ""),
                    )
                }
            }
        }
    }

    fun shareHandled() {
        _state.update { it.copy(pendingShare = null) }
    }

    /**
     * An export file with its number of [entries], null when they could not be counted;
     * [trainingMissing] = its training, body and nutrition part could not be read.
     */
    private class ExportBytes(val bytes: ByteArray, val entries: Int?, val trainingMissing: Boolean)

    private fun trainingMissingNote(export: ExportBytes): String =
        if (export.trainingMissing) " " + context.getString(R.string.export_training_part_missing) else ""

    private fun buildExport(state: DataExchangeState): ExportBytes {
        val categories = state.writtenCategories.withLogbookParts()
        // The logbook must still export when the athlete database will not open: the file then
        // carries everything else and the message says what is missing. Without a database
        // there is nothing to read, and a board-only user does not get one created here.
        val athlete = athleteService.get()
        var trainingMissing = false
        val readAthlete: (() -> com.cruxcoach.athlete.data.AthleteSnapshot)? = if (!athlete.hasDatabase()) null else {
            {
                try {
                    athlete.backupSnapshot()
                } catch (e: Exception) {
                    trainingMissing = categories.any { it in Category.ATHLETE }
                    com.cruxcoach.athlete.data.AthleteSnapshot()
                }
            }
        }
        val json = CruxCoachBackup.export(
            categories = categories,
            userRepository = userRepository,
            bodyStatRepository = bodyStatRepository,
            workoutRepository = workoutRepository,
            climbRepository = climbRepository,
            planRepository = planRepository,
            personalBoardRepo = personalBoardRepo,
            boardRepository = boardRepository,
            exportedAt = exportTime(),
            nostrPubkey = nostrSigner.getPublicKeyHex(),
            athleteSnapshot = readAthlete,
            runningSession = false,
        )
        val bytes = when (state.exportFormat) {
            DataExchangeFormat.JSON -> json.toByteArray(Charsets.UTF_8)
            DataExchangeFormat.CSV_ZIP -> CruxCoachCsvArchive.fromJson(json, categories)
            DataExchangeFormat.EXCEL -> CruxCoachExcelWorkbook.fromJson(json, categories)
        }
        // The file is written either way; a count that fails must not end the export.
        val entries = runCatching { CruxCoachBackup.preview(json).entries(categories) }.getOrNull()
        return ExportBytes(bytes, entries, trainingMissing)
    }

    /** Suggested filename for the selected CruxCoach export format. */
    fun exportFilename(): String = exportFilename(_state.value.exportFormat)

    private fun exportFilename(format: DataExchangeFormat): String = when (format) {
        DataExchangeFormat.JSON -> "cruxcoach_export.json"
        DataExchangeFormat.CSV_ZIP -> CruxCoachCsvArchive.FILE_NAME
        DataExchangeFormat.EXCEL -> CruxCoachExcelWorkbook.FILE_NAME
    }

    /** MIME type for the file picker. */
    fun exportMimeType(): String = exportMimeType(_state.value.exportFormat)

    private fun exportMimeType(format: DataExchangeFormat): String = when (format) {
        DataExchangeFormat.JSON -> "application/json"
        DataExchangeFormat.CSV_ZIP -> CruxCoachCsvArchive.MIME_TYPE
        DataExchangeFormat.EXCEL -> CruxCoachExcelWorkbook.MIME_TYPE
    }

    // ── Import: Phase 1 — Preview / detect format ───────────────

    fun loadImportPreview(uri: Uri) {
        _state.update { it.copy(isLoadingPreview = true, error = null, message = null, importPreview = null) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val raw = readImportBytes(uri)
                    val jsonString = if (CruxCoachCsvArchive.looksLikeZip(raw)) {
                        CruxCoachCsvArchive.toJson(raw)
                    } else {
                        val text = raw.toString(Charsets.UTF_8)
                        val trimmed = text.trimStart()
                        require(trimmed.startsWith("{") && trimmed.contains("\"app\"")) {
                            context.getString(R.string.error_not_cruxcoach_export)
                        }
                        text
                    }

                    val preview = CruxCoachBackup.preview(jsonString)
                    val detected = preview.detectedCategories().toManualCategories()
                    val currentPubkey = nostrSigner.getPublicKeyHex()
                    val mismatch = preview.nostrPubkey != null &&
                        preview.nostrPubkey != currentPubkey
                    _state.update { it.copy(
                        isLoadingPreview = false,
                        importPreview = preview,
                        importCategories = detected,
                        pendingImportJson = jsonString,
                        importPubkeyMismatch = mismatch,
                        importSourcePubkey = if (mismatch) preview.nostrPubkey else null
                    ) }
                }
            } catch (e: Exception) {
                _state.update { it.copy(
                    isLoadingPreview = false,
                    error = context.getString(R.string.error_file_not_readable, safeImportErrorReason(context, e))
                ) }
            }
        }
    }

    private fun readImportBytes(uri: Uri): ByteArray {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw Exception(context.getString(R.string.error_cannot_read_file))
        return stream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= CruxCoachCsvArchive.MAX_ARCHIVE_BYTES) {
                    context.getString(R.string.error_import_too_large)
                }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    }

    // ── Import: Phase 2 — Category selection ────────────────────

    fun toggleImportCategory(category: Category) {
        _state.update { s ->
            val current = s.importCategories.toMutableSet()
            if (category in current) current.remove(category) else current.add(category)
            s.copy(importCategories = current)
        }
    }

    // ── Import: Phase 3 — Execute ───────────────────────────────

    fun confirmImport() {
        val s = _state.value
        val jsonString = s.pendingImportJson ?: return
        val categories = s.importCategories.withLogbookParts()
        if (categories.isEmpty()) {
            _state.update { it.copy(error = context.getString(R.string.error_select_category)) }
            return
        }
        _state.update { it.copy(isImporting = true, error = null) }
        viewModelScope.launch {
            try {
                val currentPubkey = nostrSigner.getPublicKeyHex()
                // Default-path: pass the active pubkey so the codec
                // hard-refuses any mismatch. Override-path: user has
                // explicitly accepted the cross-pubkey import via the
                // mismatch dialog (lost-key recovery, deliberate
                // identity migration) — pass null to disable the codec
                // check, but emit an audit-log line so the override is
                // attributable in logcat when triaging "why are these
                // climbs in my account?".
                val expectedPubkey: String? = if (s.importMismatchAccepted) {
                    Log.w(
                        TAG,
                        "import-with-pubkey-override: source=${s.importSourcePubkey?.take(8) ?: "?"}…" +
                            " active=${currentPubkey.take(8)}…",
                    )
                    null
                } else {
                    currentPubkey
                }
                val result = withContext(Dispatchers.IO) {
                    CruxCoachBackup.import(
                        jsonString = jsonString,
                        selectedCategories = categories,
                        userRepository = userRepository,
                        bodyStatRepository = bodyStatRepository,
                        workoutRepository = workoutRepository,
                        climbRepository = climbRepository,
                        planRepository = planRepository,
                        personalBoardRepo = personalBoardRepo,
                        boardRepository = boardRepository,
                        transactionRunner = transactionRunner,
                        expectedNostrPubkey = expectedPubkey,
                        adoptLocalDraftsForPubkey = if (s.importMismatchAccepted) currentPubkey else null,
                        restoreOwnClimbsNow = false,
                        athleteRestore = { snapshot, withProfile -> athleteService.get().restoreBackup(snapshot, withProfile) },
                        athleteLegacyBodyStats = { rows -> athleteService.get().importBackupBodyStats(rows) },
                        runningSession = false,
                    )
                }
                // The logbook is in; own climbs follow now or after the catalogue import.
                val own = if (Category.OWN_CLIMBS in categories) {
                    withContext(Dispatchers.IO) {
                        pendingImports.restoreOrStageOwnClimbs(
                            jsonString,
                            adoptLocalDraftsForPubkey = if (s.importMismatchAccepted) currentPubkey else null,
                        )
                    }
                } else com.cruxcoach.android.data.PendingImports.OwnClimbsOutcome()
                if (result.boardAscents + result.boardBids > 0) {
                    withContext(Dispatchers.IO) { pendingImports.linkImportedLogs() }
                }

                val parts = mutableListOf<String>()
                if (result.profileImported) parts.add(context.getString(R.string.import_result_profile))
                if (result.assessments > 0) parts.add(context.resources.getQuantityString(R.plurals.import_result_assessments, result.assessments.toInt(), result.assessments))
                if (result.bodyStats > 0) parts.add(context.resources.getQuantityString(R.plurals.import_result_body_stats, result.bodyStats.toInt(), result.bodyStats))
                if (result.workoutLogs > 0) parts.add(context.resources.getQuantityString(R.plurals.import_result_workouts, result.workoutLogs.toInt(), result.workoutLogs))
                if (result.climbLogs > 0) parts.add(context.resources.getQuantityString(R.plurals.import_result_climbs, result.climbLogs.toInt(), result.climbLogs))
                if (result.trainingPlans > 0) parts.add(context.resources.getQuantityString(R.plurals.import_result_plans, result.trainingPlans.toInt(), result.trainingPlans))
                if (result.boardAscents > 0) parts.add(context.resources.getQuantityString(R.plurals.import_result_board_sends, result.boardAscents.toInt(), result.boardAscents))
                if (result.boardBids > 0) parts.add(context.resources.getQuantityString(R.plurals.import_result_board_bids, result.boardBids.toInt(), result.boardBids))
                if (result.boardSessions > 0) parts.add(context.resources.getQuantityString(R.plurals.import_result_board_sessions, result.boardSessions.toInt(), result.boardSessions))
                if (result.climbLists > 0) parts.add(context.resources.getQuantityString(R.plurals.import_result_lists, result.climbLists.toInt(), result.climbLists))
                if (own.restored > 0) parts.add(context.resources.getQuantityString(R.plurals.import_result_own_climbs, own.restored, own.restored))
                if (result.climbNotes > 0) parts.add(context.resources.getQuantityString(R.plurals.import_result_notes, result.climbNotes.toInt(), result.climbNotes))
                // Training, body and nutrition rows (athlete database): imported, but missing from the message
                // (device test 2026-10-09: "Importiert: 160 Board-Sends, …" after 22 body values and 2 workouts).
                if (result.athleteRows > 0) parts.add(context.resources.getQuantityString(R.plurals.import_result_athlete, result.athleteRows, result.athleteRows))
                val athleteNote = if (result.athleteFailed) " " + context.getString(R.string.import_training_part_failed) else ""

                val summary = if (parts.isNotEmpty()) parts.joinToString(", ") else context.getString(R.string.import_result_no_data)
                val skipped = result.skippedDuplicates + own.skipped
                val dupNote = if (skipped > 0)
                    " " + context.resources.getQuantityString(R.plurals.import_result_duplicates_skipped, skipped, skipped) else ""
                val pendingNote = if (own.staged > 0)
                    ". " + context.resources.getQuantityString(R.plurals.import_result_own_climbs_pending, own.staged, own.staged) else ""

                _state.update { it.copy(
                    isImporting = false,
                    importPreview = null,
                    pendingImportJson = null,
                    importCategories = emptySet(),
                    importMismatchAccepted = false,
                    importSourcePubkey = null,
                    message = context.getString(R.string.import_result_summary, "$summary$dupNote$pendingNote") + athleteNote
                ) }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isImporting = false,
                            error = context.getString(R.string.error_import_failed, safeImportErrorReason(context, e)),
                    )
                }
            }
        }
    }

    fun dismissPubkeyMismatch() {
        // Cancel-branch from the mismatch dialog: discard the pending
        // import entirely. Resets every override-related field.
        _state.update { it.copy(
            importPubkeyMismatch = false,
            importMismatchAccepted = false,
            importSourcePubkey = null,
            importPreview = null,
            pendingImportJson = null,
            importCategories = emptySet()
        ) }
    }

    fun confirmMismatchImport() {
        // Override-branch from the mismatch dialog: user has explicitly
        // accepted importing across nsec boundaries (legitimate use:
        // lost-key recovery from a local file, deliberate migration).
        // The flag drives both the persistent inline warning in the UI
        // and the `expectedNostrPubkey = null` branch in [confirmImport].
        _state.update { it.copy(
            importPubkeyMismatch = false,
            importMismatchAccepted = true,
        ) }
    }

    fun cancelImport() {
        _state.update { it.copy(
            importPreview = null,
            pendingImportJson = null,
            importCategories = emptySet(),
            importPubkeyMismatch = false,
            importMismatchAccepted = false,
            importSourcePubkey = null
        ) }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null, error = null) }
    }

    private companion object {
        const val TAG = "DataExchangeVM"
    }
}

/**
 * User-facing reason for a failed import. Parser exceptions quote the offending input
 * ("JSON input: …"), i.e. the user's private file content, and this text is also prefilled
 * into bug reports. Only our own content-free validation messages pass through.
 */
internal fun safeImportErrorReason(context: android.content.Context, e: Exception): String = when {
    e is kotlinx.serialization.SerializationException ->
        context.getString(R.string.error_import_invalid_format)
    e is IllegalArgumentException && e.message?.startsWith("invalid backup: unsupported version") == true ->
        context.getString(R.string.error_import_newer_version)
    e is IllegalArgumentException && e.message?.startsWith("invalid backup:") == true ->
        e.message!!.take(120)
    else -> e::class.simpleName ?: context.getString(R.string.error_import_invalid_format)
}
