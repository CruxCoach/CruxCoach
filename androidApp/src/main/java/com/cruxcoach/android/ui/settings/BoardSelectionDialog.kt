package com.cruxcoach.android.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.outlined.Info
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.data.BoardConstants
import com.cruxcoach.android.data.BoardGymShares
import com.cruxcoach.android.ui.board.ZoomableBoardPreview
import com.cruxcoach.android.ui.theme.OrangeAccent
import com.cruxcoach.android.data.BoardSizeCheckPoints
import com.cruxcoach.android.ui.board.BoardSizeCheckLink
import com.cruxcoach.android.ui.board.BoardSizeCheckRequest
import com.cruxcoach.android.ui.board.BoardSizeCheckSheet
import com.cruxcoach.android.ui.common.AlertDialog
import com.cruxcoach.data.repository.BoardSize
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.MoonBoardVariant
import com.cruxcoach.domain.board.MoonBoardHoldSets
import com.cruxcoach.domain.board.QuantumBoardModel
import com.cruxcoach.domain.board.ShinyWallVariant

/**
 * Tier-0 board category of the unified picker (FEAT-027 follow-up).
 *
 * Replaces the old 2-way brand chooser so onboarding and Settings present
 * the *same* three-way choice. Kilter Original and Kilter Homewall are one
 * brand but physically distinct boards (own layout, own hold geometry),
 * so they are first-class categories rather than a buried sub-segment.
 */
private enum class BoardCategory { KILTER_ORIGINAL, KILTER_HOMEWALL, MOONBOARD, QUANTUM, SHINYWALL }

/** The interactive Aurora-family boards offered as tier-0 picks alongside
 *  Kilter + MoonBoard (FEAT-031). Data-driven over [BoardBrand] so a board
 *  promoted to interactive (usesAuroraProtocol, excl. Kilter itself) appears
 *  automatically with no further picker wiring. */
private val AURORA_PICK_BRANDS: List<BoardBrand> =
    BoardBrand.entries.filter { it.usesAuroraProtocol && it != BoardBrand.KILTER }

/**
 * Unified board picker — used by both onboarding and Settings.
 *
 * Tier 0: Kilter Original / Kilter Homewall / MoonBoard.
 * Tier 1: the Kilter categories show their product-size list (common
 * first); MoonBoard shows its variant list. A MoonBoard variant is a
 * fixed, standardised hold configuration, so it fully determines the
 * board — no separate size choice.
 *
 * @param initialBrand the active brand ("kilter" | "moonboard") — picks
 *        the landing category together with [selectedKilterSizeId].
 * @param productSizes the FULL Kilter size list (both products); the
 *        dialog filters it per category. Empty is handled gracefully.
 * @param frequency optional product-size-id → popularity, for "common
 *        boards first" ordering of the Kilter lists.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BoardSelectionDialog(
    initialBrand: String,
    productSizes: List<BoardSize>,
    selectedKilterSizeId: Int,
    selectedMoonBoardVariant: MoonBoardVariant?,
    /** FEAT-031: the active board's layout_id, used to seed the selected
     *  Aurora variant (e.g. Tension TB2 Mirror) when re-opening the picker. */
    selectedAuroraLayoutId: Int = 0,
    /** FEAT-031: the active board's product_size_id, used to seed the Aurora
     *  size tier so re-opening shows the current size selected. */
    selectedAuroraProductSizeId: Int = 0,
    /** FEAT-031: wire values of Aurora brands (and Shiny Wall) whose catalogue is
     *  already imported. Drives whether the "we'll download …" hint is shown — once a
     *  board is loaded the hint is misleading, so it's hidden. */
    loadedAuroraBrands: Set<String> = emptySet(),
    /** FEAT-031: picker-ready (deduped) product sizes per Aurora brand, keyed by
     *  wire value. Drives the post-sync size tier for EVERY interactive board —
     *  variant boards (Tension/Decoy) and single-layout boards (Grasshopper/So
     *  iLL); empty pre-sync so the tier stays hidden. */
    auroraBrandSizes: Map<String, List<BoardSize>> = emptyMap(),
    onConfirmKilter: (Int) -> Unit,
    onConfirmMoonBoard: (MoonBoardVariant, List<Long>) -> Unit,
    initialMoonBoardHoldSets: Map<MoonBoardVariant, List<Long>> = emptyMap(),
    moonBoardHasHoldSetData: Boolean? = null,
    onConfirmQuantum: (QuantumBoardModel) -> Unit = {},
    onConfirmShinyWall: (ShinyWallVariant) -> Unit = {},
    /** FEAT-031: confirm an Aurora-family board (Tension etc.) + the chosen
     *  variant (null for single-layout boards) + the chosen product size (null
     *  when no size tier is shown, i.e. pre-sync — the selector then uses the
     *  variant default). Defaults to a no-op so call sites that don't offer
     *  Aurora boards (onboarding) compile unchanged. */
    onConfirmAurora: (BoardBrand, BoardConstants.AuroraVariant?, Int?) -> Unit = { _, _, _ -> },
    /** FEAT-031: show the interactive Aurora-family boards as tier-0 picks.
     *  Off by default; the shared [BoardPickerDialog] wrapper turns it ON and
     *  wires [onConfirmAurora] + the catalogue-sync trigger, so both call sites
     *  that go through it (Settings AND onboarding) offer Aurora boards. Direct
     *  call sites that leave it off (e.g. the browse filter's quick board
     *  switch) stay Kilter/MoonBoard-only rather than showing a dead-end chip. */
    showAuroraBoards: Boolean = false,
    /** Trusted identity evidence for guided mismatch recovery. When present,
     *  unknown detail fields stay unselected until the user chooses them. */
    prefill: BoardPickerPrefill? = null,
    mismatch: BoardConfigurationMismatch? = null,
    frequency: Map<Int, Long> = emptyMap(),
    /** How common each board, Kilter size and MoonBoard version is in gyms. A rare pick
     *  asks for a second look; null shows no shares. */
    gymShares: BoardGymShares? = null,
    /** "Don't know your board? find it via your gym" — FEAT-007 gym
     *  search. Shown in the Kilter categories only; null hides it. */
    onFindViaGym: (() -> Unit)? = null,
    /** "Find a gym near you": the gym search in near-me mode. The location
     *  permission is asked for only after this tap. Null hides the row. */
    onFindNearbyGym: (() -> Unit)? = null,
    onFindViaBluetooth: (() -> Unit)? = null,
    /** Set once the user came back from the Bluetooth search: the recognised family, or
     *  [BluetoothFamilyResult.None]. Null = no search happened in this picker session. */
    bluetoothResult: BluetoothFamilyResult? = null,
    onDismiss: () -> Unit,
) {
    val activeBrand = remember(initialBrand) { BoardBrand.fromWire(initialBrand) }
    // Brand-guard the persisted size/layout seeds: the prefs hold the ACTIVE
    // board's ids, and the boards share one id space (Kilter size 7/8 vs
    // Tension TB2 7/8, So iLL 2 vs Decoy 2, Kilter layout 1 vs Decoy Dots
    // layout 1). Seeding another brand's tier from them would pre-select —
    // or, worse, CONFIRM — a nonexistent or wrong option, so each tier only
    // honours the prefs when the active brand owns them, else falls to that
    // tier's default. 0 = "no selection yet".
    val seedKilterSizeId = when {
        prefill?.brand == BoardBrand.KILTER -> prefill.productSizeId ?: 0
        activeBrand == BoardBrand.KILTER -> selectedKilterSizeId
        else -> 0
    }
    val initialCategory = remember(initialBrand, selectedKilterSizeId, productSizes) {
        when {
            prefill?.brand == BoardBrand.KILTER -> when (prefill.layoutId) {
                1L -> BoardCategory.KILTER_ORIGINAL
                8L -> BoardCategory.KILTER_HOMEWALL
                else -> null
            }
            prefill?.brand == BoardBrand.MOONBOARD || activeBrand == BoardBrand.MOONBOARD -> BoardCategory.MOONBOARD
            prefill?.brand == BoardBrand.QUANTUM || activeBrand == BoardBrand.QUANTUM -> BoardCategory.QUANTUM
            prefill?.brand == BoardBrand.SHINYWALL || activeBrand == BoardBrand.SHINYWALL -> BoardCategory.SHINYWALL
            productSizes.firstOrNull { it.id.toInt() == seedKilterSizeId }
                ?.productId?.toInt() == BoardConstants.KILTER_HOMEWALL_PRODUCT_ID ->
                BoardCategory.KILTER_HOMEWALL
            else -> BoardCategory.KILTER_ORIGINAL
        }
    }
    var category by remember { mutableStateOf<BoardCategory?>(initialCategory) }
    var kilterSelection by remember { mutableIntStateOf(seedKilterSizeId) }
    var mbVariant by remember(prefill) {
        mutableStateOf(
            if (prefill?.brand == BoardBrand.MOONBOARD) {
                prefill.layoutId?.let(MoonBoardVariant::fromLayoutId)
                    ?: MoonBoardVariant.MOONBOARD_2016
            } else selectedMoonBoardVariant ?: MoonBoardVariant.entries.first()
        )
    }
    // Dialog-local drafts: changing variants or cancelling never writes preferences.
    val moonHoldDrafts = remember { mutableStateMapOf<MoonBoardVariant, List<Long>>() }
    fun selectedHolds(variant: MoonBoardVariant): List<Long> =
        moonHoldDrafts[variant] ?: initialMoonBoardHoldSets[variant] ?: MoonBoardHoldSets.setIdsFor(variant)

    var quantumModel by remember(prefill) {
        mutableStateOf(
            if (prefill?.brand == BoardBrand.QUANTUM) {
                prefill.layoutId?.let(QuantumBoardModel::fromLayoutId)
                    ?: QuantumBoardModel.XL
            } else {
                QuantumBoardModel.fromLayoutId(selectedAuroraLayoutId.toLong())
                    ?: QuantumBoardModel.XL
            }
        )
    }
    var shinyVariant by remember(prefill) {
        mutableStateOf(
            if (prefill?.brand == BoardBrand.SHINYWALL) {
                prefill.layoutId?.let(ShinyWallVariant::fromLayoutId)?.takeIf { it.supported }
            } else {
                ShinyWallVariant.fromBoardSelection(selectedAuroraLayoutId.toLong(), activeBrand)
                    ?.takeIf { it.supported }
            } ?: ShinyWallVariant.ST1
        )
    }
    // FEAT-031: an Aurora-family board (Tension etc.) as the active pick. When
    // non-null it takes precedence over [category]; selecting a Kilter/MoonBoard
    // chip clears it. Seeded from the active brand so re-opening lands on it.
    var auroraBrand by remember {
        mutableStateOf(
            BoardBrand.fromWire(initialBrand)
                .takeIf { showAuroraBoards && it.usesAuroraProtocol && it != BoardBrand.KILTER }
        )
    }
    // FEAT-031: the chosen variant for a multi-layout Aurora board (Tension:
    // TB1 / TB2 Mirror / TB2 Spray). null for single-layout boards. Re-seeded
    // whenever the board changes — to the active layout's variant if re-opening
    // on that board, else the board's first variant.
    var auroraVariant by remember { mutableStateOf<BoardConstants.AuroraVariant?>(null) }
    LaunchedEffect(auroraBrand) {
        auroraVariant = auroraBrand?.let { b ->
            val variants = BoardConstants.auroraVariants(b)
            // Honour the persisted layout only when THIS brand is the active
            // one — layout ids collide across brands (Kilter Original layout 1
            // would otherwise pre-select Decoy Dots).
            if (prefill?.brand == b) {
                prefill.layoutId?.let { id -> variants.firstOrNull { it.layoutId.toLong() == id } }
                    ?: variants.firstOrNull()
            } else {
                variants.takeIf { b == activeBrand }
                    ?.firstOrNull { it.layoutId == selectedAuroraLayoutId }
                    ?: variants.firstOrNull()
            }
        }
    }
    // FEAT-031: the chosen product size for the active Aurora variant. Seeded to
    // the active size when it belongs to this variant's product, else the
    // variant default; null when no size tier is shown (pre-sync / single-size).
    var auroraSizeId by remember { mutableStateOf<Int?>(null) }
    // Optional board-size check opened from above a size list. A size confirmed there
    // only selects it here; Confirm still saves, as for a tapped size.
    var sizeCheck by remember { mutableStateOf<BoardSizeCheckRequest?>(null) }
    LaunchedEffect(auroraVariant, auroraBrand, auroraBrandSizes) {
        val brand = auroraBrand
        val variant = auroraVariant
        val guidedPrefill = prefill
        val guidedSizeId = guidedPrefill?.productSizeId
        val sizes = if (brand == null) emptyList() else {
            val all = auroraBrandSizes[brand.wireValue].orEmpty()
            // Variant boards: only that variant's product. Single-layout
            // boards: the whole brand's sizes.
            variant?.let { v -> all.filter { it.productId.toInt() == v.productId } } ?: all
        }
        auroraSizeId = when {
            sizes.isEmpty() -> null
            // Honour the persisted size only when THIS brand is the active one
            // — size ids collide across brands (So iLL 2 vs Decoy 2), so a
            // stale foreign id must not mis-seed the tier.
            guidedPrefill?.brand == brand && guidedSizeId != null &&
                sizes.any { it.id.toInt() == guidedSizeId } -> guidedSizeId
            guidedPrefill?.brand == brand -> variant?.defaultSizeId
                ?.takeIf { defaultId -> sizes.any { it.id.toInt() == defaultId } }
                ?: sizes.maxByOrNull {
                    (it.edgeRight - it.edgeLeft) * (it.edgeTop - it.edgeBottom)
                }?.id?.toInt()
            brand == activeBrand && sizes.any { it.id.toInt() == selectedAuroraProductSizeId } ->
                selectedAuroraProductSizeId
            variant != null -> variant.defaultSizeId
            // Single-layout board: default to the largest size, matching the
            // catalogue-derived default (getDefaultProductSizeForBrand).
            else -> sizes.maxByOrNull { (it.edgeRight - it.edgeLeft) * (it.edgeTop - it.edgeBottom) }?.id?.toInt()
        }
    }

    val isAurora = auroraBrand != null
    val isQuantum = !isAurora && category == BoardCategory.QUANTUM
    val isShinyWall = !isAurora && category == BoardCategory.SHINYWALL
    val isKilter = !isAurora && category in setOf(
        BoardCategory.KILTER_ORIGINAL,
        BoardCategory.KILTER_HOMEWALL,
    )
    val kilterProductId = if (category == BoardCategory.KILTER_HOMEWALL) {
        BoardConstants.KILTER_HOMEWALL_PRODUCT_ID
    } else {
        BoardConstants.KILTER_PRODUCT_ID
    }
    // Most common first, ranked once per product: counts that arrive later (the gym list after
    // the bundled numbers) update the shares but must not move a size under the finger.
    val sizeRank = remember(kilterProductId, isKilter) { frequency }
    val shownSizes = remember(category, productSizes, sizeRank) {
        productSizes
            .filter { it.productId.toInt() == kilterProductId }
            .sortedByDescending { sizeRank[it.id.toInt()] ?: 0L }
    }
    val kilterEmpty = isKilter && shownSizes.isEmpty()

    // Switching to a Kilter category: if the current size pick doesn't belong
    // to its product, fall to that category's most common size. Keyed on
    // auroraBrand too — switching from an Aurora board to Kilter often leaves
    // [category] unchanged, but kilterSelection (0 or a foreign id) still
    // needs the same correction or Confirm would persist an invalid size.
    LaunchedEffect(category, auroraBrand) {
        if (isKilter && shownSizes.none { it.id.toInt() == kilterSelection }) {
            shownSizes.firstOrNull()?.let { kilterSelection = it.id.toInt() }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { BoardSelectionDialogTitle(onFindViaGym) },
        textScrolls = false,
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                mismatch?.let {
                    BoardMismatchExplanation(it)
                }
                // The gyms around the user, each with the boards it has: the
                // quickest way to the right board when you stand in your gym.
                // The two ways to let the app find the board, as one tidy block: same icon column, same text
                // column, one line each (they used to be two loose links, one flush left, one centred).
                if (onFindNearbyGym != null || onFindViaBluetooth != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column {
                            onFindNearbyGym?.let { find ->
                                BoardFinderRow(Icons.Default.MyLocation, stringResource(R.string.board_find_nearby_gym), "board_find_nearby_gym", find)
                            }
                            if (onFindNearbyGym != null && onFindViaBluetooth != null) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            }
                            onFindViaBluetooth?.let { find ->
                                BoardFinderRow(Icons.Default.Bluetooth, stringResource(R.string.setup_bluetooth_find), "setup_connect", find) {
                                    com.cruxcoach.android.ui.common.InfoButton(
                                        stringResource(R.string.setup_bluetooth_find), stringResource(R.string.setup_bluetooth_info))
                                }
                            }
                        }
                    }
                }
                if (onFindViaBluetooth != null) {
                    // The search only narrows the family. Say so where the decision happens:
                    // users otherwise assume the board is "found" and confirm the default size.
                    bluetoothResult?.let { result ->
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().testTag("setup_bluetooth_result"),
                        ) {
                            Text(
                                when (result) {
                                    is BluetoothFamilyResult.Detected -> stringResource(
                                        R.string.setup_bluetooth_result_detected, result.brand.displayName)
                                    BluetoothFamilyResult.None -> stringResource(R.string.setup_bluetooth_result_none)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                }
                // Tier 0 — board category. A single dropdown: the labels are too
                // long to share one chip row on a narrow dialog, and the list grows
                // with each interactive Aurora board (FEAT-031).

                // Each entry pairs its menu label with the state-write the old chip
                // did, in the same order. Aurora brands are appended only when
                // offered (Settings), so other call sites stay Kilter/MoonBoard.
                val kilterOriginalLabel = stringResource(R.string.board_category_kilter_original)
                val kilterHomewallLabel = stringResource(R.string.board_category_kilter_homewall)
                val moonBoardLabel = stringResource(R.string.board_category_moonboard)
                val quantumLabel = stringResource(R.string.board_quantum_experimental_label, BoardBrand.QUANTUM.displayName)
                val shinyWallLabel = BoardBrand.SHINYWALL.displayName
                val chooseBoardLabel = stringResource(R.string.board_mismatch_choose_detail)
                val boardOptions = buildList {
                    add(BoardMenuOption(kilterOriginalLabel, gymShares?.board(BoardBrand.KILTER, BoardConstants.KILTER_PRODUCT_ID)) {
                        category = BoardCategory.KILTER_ORIGINAL; auroraBrand = null; kilterSelection = 0
                    })
                    add(BoardMenuOption(kilterHomewallLabel, gymShares?.board(BoardBrand.KILTER, BoardConstants.KILTER_HOMEWALL_PRODUCT_ID)) {
                        category = BoardCategory.KILTER_HOMEWALL; auroraBrand = null; kilterSelection = 0
                    })
                    add(BoardMenuOption(moonBoardLabel, gymShares?.board(BoardBrand.MOONBOARD)) {
                        category = BoardCategory.MOONBOARD
                        auroraBrand = null
                        mbVariant = MoonBoardVariant.MOONBOARD_2016
                    })
                    add(BoardMenuOption(quantumLabel, gymShares?.board(BoardBrand.QUANTUM)) {
                        category = BoardCategory.QUANTUM
                        auroraBrand = null
                        quantumModel = QuantumBoardModel.XL
                    })
                    add(BoardMenuOption(shinyWallLabel, gymShares?.board(BoardBrand.SHINYWALL)) {
                        category = BoardCategory.SHINYWALL
                        auroraBrand = null
                        shinyVariant = ShinyWallVariant.ST1
                    })
                    if (showAuroraBoards) {
                        AURORA_PICK_BRANDS.forEach { brand ->
                            add(BoardMenuOption(brand.displayName, gymShares?.board(brand)) { auroraBrand = brand })
                        }
                    }
                }
                // The collapsed field mirrors the active selection: an Aurora brand
                // wins over [category] (same precedence as the rest of the dialog).
                val selectedBoardLabel = when {
                    isAurora -> auroraBrand!!.displayName
                    category == BoardCategory.KILTER_ORIGINAL -> kilterOriginalLabel
                    category == BoardCategory.KILTER_HOMEWALL -> kilterHomewallLabel
                    category == BoardCategory.QUANTUM -> quantumLabel
                    category == BoardCategory.SHINYWALL -> shinyWallLabel
                    category == BoardCategory.MOONBOARD -> moonBoardLabel
                    else -> chooseBoardLabel
                }
                var boardMenuExpanded by remember { mutableStateOf(false) }
                ExposedDropdownMenuBox(
                    expanded = boardMenuExpanded,
                    onExpandedChange = { boardMenuExpanded = it },
                ) {
                    OutlinedTextField(
                        value = selectedBoardLabel,
                        label = { Text(stringResource(R.string.board_category_label)) },
                        onValueChange = {},
                        readOnly = true,
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(expanded = boardMenuExpanded)
                        },
                        colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
                        modifier = Modifier
                            .menuAnchor()
                            .fillMaxWidth(),
                    )
                    ExposedDropdownMenu(
                        expanded = boardMenuExpanded,
                        onDismissRequest = { boardMenuExpanded = false },
                        // Cap the height so the growing board list (FEAT-031)
                        // stays on-screen and scrolls instead of overflowing.
                        modifier = Modifier.heightIn(max = 280.dp),
                    ) {
                        boardOptions.forEach { option ->
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(option.label)
                                        // Brands only show their share: the name is on the board,
                                        // so a rare brand is no reason to doubt the pick.
                                        option.gymShare?.let { GymShareText(it, flagRare = false) }
                                    }
                                },
                                // Choosing the board that is already chosen changes nothing: every
                                // option also resets the size below it, and "Confirm" went grey.
                                onClick = {
                                    if (option.label != selectedBoardLabel) option.onSelect()
                                    boardMenuExpanded = false
                                },
                            )
                        }
                    }
                }

                HorizontalDivider()

                if (isAurora) {
                    // FEAT-031: variant tier for multi-layout boards (Tension:
                    // TB1 / TB2 Mirror / TB2 Spray). Single-layout boards have
                    // no entry in the catalog, so this is skipped for them.
                    val variants = BoardConstants.auroraVariants(auroraBrand!!)
                    if (variants.size > 1) {
                        Text(
                            stringResource(R.string.board_selection_variant_label),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        variants.forEach { v ->
                            BoardImageChoiceRow(
                                label = v.displayName,
                                selected = auroraVariant?.layoutId == v.layoutId,
                                onSelect = { auroraVariant = v },
                                brand = auroraBrand!!, sizeId = v.defaultSizeId.toLong(), layoutId = v.layoutId.toLong(),
                            )
                        }
                    }
                    // FEAT-031: size tier — once the board's catalogue is synced,
                    // let the user pick the exact product size (e.g. Grasshopper
                    // GrandMaster / Master / Ninja, or Tension TB2 12x12 / 10x12
                    // / 12x8 / 10x8) instead of being pinned to the largest. For
                    // a variant board it shows that variant's product; for a
                    // single-layout board (Grasshopper / So iLL) the whole
                    // brand. Hidden pre-sync and for single-size boards. Labels
                    // come from the synced product_sizes (sizeLabel is Kilter-only).
                    val brandSizes = auroraBrandSizes[auroraBrand!!.wireValue].orEmpty()
                    val auroraSizes = auroraVariant?.let { v ->
                        brandSizes.filter { it.productId.toInt() == v.productId }
                    } ?: brandSizes
                    if (auroraSizes.size > 1) {
                        Text(
                            stringResource(R.string.board_selection_aurora_size_label),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        BoardSizeCheckLink {
                            sizeCheck = BoardSizeCheckRequest(
                                auroraBrand!!,
                                auroraSizeId?.takeIf { id -> auroraSizes.any { it.id.toInt() == id } }
                                    ?: auroraSizes.first().id.toInt(),
                                auroraVariant?.layoutId,
                            )
                        }
                        auroraSizes.forEach { size ->
                            BoardImageChoiceRow(
                                label = BoardConstants.auroraSizeLabel(auroraBrand!!, size),
                                selected = auroraSizeId == size.id.toInt(),
                                onSelect = { auroraSizeId = size.id.toInt() },
                                brand = auroraBrand!!, sizeId = size.id, layoutId = auroraVariant?.layoutId?.toLong(),
                            )
                        }
                    }
                    if (variants.size <= 1 && auroraSizes.size <= 1) {
                        BoardImageChoiceRow(
                            label = listOfNotNull(auroraBrand!!.displayName, auroraVariant?.displayName,
                                auroraSizes.firstOrNull()?.let { BoardConstants.auroraSizeLabel(auroraBrand!!, it) })
                                .distinct().joinToString(" · "),
                            selected = true, onSelect = {}, brand = auroraBrand!!,
                            sizeId = (auroraSizeId ?: auroraVariant?.defaultSizeId ?: 0).toLong(),
                            layoutId = auroraVariant?.layoutId?.toLong(),
                        )
                    }
                    // The download hint is only meaningful before the board is
                    // loaded — once its catalogue is imported it reads wrong
                    // ("we'll download …"), so hide it for loaded boards.
                    if (auroraBrand!!.wireValue !in loadedAuroraBrands) {
                        Text(
                            stringResource(
                                R.string.board_selection_aurora_download_hint,
                                auroraBrand!!.displayName,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                } else if (isKilter) {
                    if (kilterEmpty) {
                        Text(
                            stringResource(R.string.board_model_dialog_body_missing_inline),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        Text(
                            stringResource(R.string.board_model_dialog_title_pick),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (BoardSizeCheckPoints.offered(BoardBrand.KILTER, shownSizes.size)) {
                            BoardSizeCheckLink {
                                sizeCheck = BoardSizeCheckRequest(
                                    BoardBrand.KILTER,
                                    kilterSelection.takeIf { id -> shownSizes.any { it.id.toInt() == id } }
                                        ?: shownSizes.first().id.toInt(),
                                    BoardConstants.layoutIdForProduct(kilterProductId),
                                )
                            }
                        }
                        shownSizes.forEach { size ->
                            BoardImageChoiceRow(
                                label = BoardConstants.sizeLabel(size.id, size.name),
                                selected = kilterSelection == size.id.toInt(),
                                onSelect = { kilterSelection = size.id.toInt() },
                                brand = BoardBrand.KILTER, sizeId = size.id,
                                layoutId = if (category == BoardCategory.KILTER_HOMEWALL) 8L else 1L,
                                gymShare = gymShares?.kilterSize(size.id.toInt()),
                            )
                        }
                        gymShares?.kilterSize(kilterSelection)?.let { share ->
                            // The hint asks for a second look: the check on the board is that look.
                            RareBoardHint(share) {
                                sizeCheck = BoardSizeCheckRequest(
                                    BoardBrand.KILTER, kilterSelection, BoardConstants.layoutIdForProduct(kilterProductId),
                                )
                            }
                        }
                        Text(
                            stringResource(R.string.board_model_dialog_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else if (isQuantum) {
                    Text(
                        stringResource(R.string.board_quantum_experimental_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        stringResource(R.string.board_selection_quantum_model_label),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    QuantumBoardModel.entries.forEach { model ->
                            BoardImageChoiceRow(
                                label = model.displayName,
                                selected = quantumModel == model,
                                onSelect = { quantumModel = model },
                                brand = BoardBrand.QUANTUM, sizeId = model.productSizeId, layoutId = model.layoutId,
                        )
                    }
                    Text(
                        stringResource(R.string.board_selection_quantum_schematic_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (isShinyWall) {
                    Text(
                        stringResource(R.string.board_selection_shinywall_variant_label),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    ShinyWallVariant.SUPPORTED.forEach { variant ->
                        BoardImageChoiceRow(
                            label = variant.displayName,
                            selected = shinyVariant == variant,
                            onSelect = { shinyVariant = variant },
                            brand = BoardBrand.SHINYWALL, sizeId = variant.productSizeId, layoutId = variant.layoutId,
                        )
                    }
                    Text(
                        stringResource(R.string.board_selection_shinywall_variant_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // Shiny Wall is downloaded only once chosen, like a new Aurora board.
                    if (BoardBrand.SHINYWALL.wireValue !in loadedAuroraBrands) {
                        Text(
                            stringResource(R.string.board_selection_shinywall_download_hint),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                } else if (category == BoardCategory.MOONBOARD) {
                    mbVariant?.let { variant ->
                        MoonBoardPickerHoldSets(variant, selectedHolds(variant), moonBoardHasHoldSetData) { selected ->
                            moonHoldDrafts[variant] = selected
                        }
                    }
                    Text(
                        stringResource(R.string.board_selection_moonboard_variant_label),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    MoonBoardVariant.entries.forEach { variant ->
                        BoardImageChoiceRow(
                            label = variant.displayName,
                            selected = mbVariant == variant,
                            onSelect = { mbVariant = variant },
                            brand = BoardBrand.MOONBOARD, sizeId = 0L, layoutId = variant.layoutId,
                            gymShare = gymShares?.moonBoard(variant.layoutId),
                            flagRareShare = variant !in NEW_MOONBOARD_VARIANTS,
                        )
                    }
                    mbVariant?.let { variant ->
                        gymShares?.moonBoard(variant.layoutId)?.let {
                            RareBoardHint(
                                it,
                                if (variant in NEW_MOONBOARD_VARIANTS) R.string.board_gym_share_rare_version_hint
                                else R.string.board_gym_share_rare_hint,
                            )
                        }
                    }
                } else {
                    Text(
                        stringResource(R.string.board_mismatch_choose_detail),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    when {
                        isAurora -> onConfirmAurora(auroraBrand!!, auroraVariant, auroraSizeId)
                        isKilter -> onConfirmKilter(kilterSelection)
                        isQuantum -> quantumModel?.let(onConfirmQuantum)
                        isShinyWall -> onConfirmShinyWall(shinyVariant)
                        category == BoardCategory.MOONBOARD -> mbVariant?.let { onConfirmMoonBoard(it, selectedHolds(it)) }
                    }
                },
                enabled = when {
                    isKilter -> !kilterEmpty && shownSizes.any { it.id.toInt() == kilterSelection }
                    isQuantum -> quantumModel != null
                    isShinyWall -> shinyVariant.supported
                    !isAurora && category == BoardCategory.MOONBOARD -> mbVariant != null
                    isAurora -> {
                        val variants = BoardConstants.auroraVariants(auroraBrand!!)
                        val sizes = auroraBrandSizes[auroraBrand!!.wireValue].orEmpty().let { all ->
                            auroraVariant?.let { variant -> all.filter { it.productId.toInt() == variant.productId } } ?: all
                        }
                        (variants.size <= 1 || auroraVariant != null) && (sizes.size <= 1 || auroraSizeId != null)
                    }
                    else -> false
                },
                colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(
                    stringResource(R.string.board_model_dialog_confirm),
                    fontWeight = FontWeight.Bold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.board_model_dialog_cancel))
            }
        },
    )
    sizeCheck?.let { request ->
        BoardSizeCheckSheet(
            brand = request.brand,
            sizeId = request.sizeId,
            layoutId = request.layoutId,
            applyOnConfirm = false,
            onConfirmed = { id ->
                if (request.brand == BoardBrand.KILTER) kilterSelection = id else auroraSizeId = id
            },
            onDismiss = { sizeCheck = null },
        )
    }
}

/**
 * "Board auswählen" with "Weiß nicht?" (FEAT-007 gym search) beside it, or under it when both do not fit on one line:
 * at 320 dp and the largest font the button squeezed the title to "Board / auswähl / en" (RC1 walk).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BoardSelectionDialogTitle(onFindViaGym: (() -> Unit)?) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.board_selection_dialog_title),
            fontWeight = FontWeight.Bold,
            modifier = Modifier.testTag("board_selection_title"),
        )
        // FEAT-007 gym search — "Don't know your board?". Shown for every
        // board (moved out of the Kilter sub-block) so the escape hatch is
        // always one tap away regardless of the active category.
        if (onFindViaGym != null) {
            TextButton(
                onClick = onFindViaGym,
                contentPadding = PaddingValues(horizontal = 0.dp),
                modifier = Modifier.testTag("board_selection_find_via_gym"),
            ) {
                Text(
                    stringResource(R.string.settings_board_find_via_gym),
                    color = OrangeAccent,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun BoardMismatchExplanation(mismatch: BoardConfigurationMismatch) {
    val mismatchText = when (mismatch.kind) {
        BoardMismatchKind.CONNECTED_BRAND -> stringResource(
            R.string.board_mismatch_connected_brand,
            mismatch.connectedBrand?.displayName ?: mismatch.expectedBrand.displayName,
            mismatch.climbBrand.displayName,
        )
        BoardMismatchKind.ACTIVE_BRAND -> stringResource(
            R.string.board_mismatch_active_brand,
            mismatch.activeBrand?.displayName ?: mismatch.expectedBrand.displayName,
            mismatch.expectedBrand.displayName,
        )
        BoardMismatchKind.CONNECTED_MODEL -> if (mismatch.expectedBrand == BoardBrand.SHINYWALL) {
            stringResource(
                R.string.board_mismatch_shinywall_variant,
                mismatch.climbLayoutId?.let(ShinyWallVariant::fromLayoutId)?.displayName.orEmpty(),
                mismatch.activeLayoutId?.let(ShinyWallVariant::fromLayoutId)?.displayName.orEmpty(),
            )
        } else stringResource(R.string.board_mismatch_connected_model)
        BoardMismatchKind.ACTIVE_LAYOUT -> stringResource(R.string.board_mismatch_active_layout)
        BoardMismatchKind.ACTIVE_SIZE -> stringResource(R.string.board_mismatch_active_size)
    }
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                stringResource(R.string.board_mismatch_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(mismatchText, style = MaterialTheme.typography.bodySmall)
            // A Shiny Wall variant hint or a Quantum model read over BLE is already
            // preselected; the generic "unknown model, layout or size" line would
            // contradict it.
            if (mismatch.kind != BoardMismatchKind.CONNECTED_MODEL) Text(
                stringResource(
                    when (mismatch.prefill.source) {
                        BoardPickerPrefillSource.CONNECTED_CONTROLLER ->
                            if (mismatch.prefill.controllerProvedModel) {
                                R.string.board_mismatch_detected_controller_model
                            } else {
                                R.string.board_mismatch_detected_controller
                            }
                        BoardPickerPrefillSource.CLIMB -> R.string.board_mismatch_detected_climb
                        BoardPickerPrefillSource.CONTROLLER_AND_CLIMB -> R.string.board_mismatch_detected_both
                    },
                    mismatch.prefill.brand.displayName,
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                stringResource(R.string.board_mismatch_confirmation_notice),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/** Image inspection and radio selection are separate targets: zoom never selects. */
@Composable
internal fun BoardImageChoiceRow(
    label: String,
    selected: Boolean,
    onSelect: () -> Unit,
    brand: BoardBrand,
    sizeId: Long,
    layoutId: Long?,
    gymShare: Double? = null,
    flagRareShare: Boolean = true,
) {
    // A compact row: picture, name and share, the radio button at the end. The rows were 160 dp high with the radio
    // button under the text, so two sizes filled the dialog and the choice read as scattered (owner 2026-11-26).
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) OrangeAccent.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surface,
        // The tint is no theme colour, so say what stands on it: without this the chosen row took the dialog's
        // dimmer text colour and read fainter than the rows around it.
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = androidx.compose.foundation.BorderStroke(if (selected) 2.dp else 1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val shinyVariant = layoutId?.let { ShinyWallVariant.fromBoardSelection(it, brand) }
            val picture = Modifier.width(BOARD_CHOICE_PICTURE_WIDTH).height(BOARD_CHOICE_PICTURE_HEIGHT)
            ZoomableBoardPreview(
                brand = brand, sizeId = sizeId, layoutId = layoutId,
                modifier = picture,
                imageLabel = label,
                fallback = {
                    if (shinyVariant != null) {
                        ShinyWallSchematic(shinyVariant, picture.padding(4.dp))
                    } else {
                        Box(picture, contentAlignment = Alignment.Center) {
                            Text(stringResource(R.string.board_preview_unavailable), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                },
            )
            Row(
                Modifier.weight(1f).heightIn(min = BOARD_CHOICE_PICTURE_HEIGHT)
                    .selectable(selected = selected, onClick = onSelect, role = Role.RadioButton)
                    .padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                    Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    gymShare?.let { GymShareText(it, flagRare = flagRareShare) }
                }
                RadioButton(selected = selected, onClick = null,
                    colors = RadioButtonDefaults.colors(selectedColor = OrangeAccent),
                    modifier = Modifier.padding(start = 8.dp, end = 4.dp))
            }
        }
    }
}

private val BOARD_CHOICE_PICTURE_WIDTH = 68.dp
private val BOARD_CHOICE_PICTURE_HEIGHT = 92.dp

/** One way to let the app find the board: icon, label, optional info button; the whole line is the button. */
@Composable
private fun BoardFinderRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tag: String,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .testTag(tag)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f))
        }
        trailing?.invoke()
    }
}

private class BoardMenuOption(val label: String, val gymShare: Double?, val onSelect: () -> Unit)

/** Versions the gym list lags behind: few gyms may list them only because they are new, not rare. */
private val NEW_MOONBOARD_VARIANTS = setOf(MoonBoardVariant.MOONBOARD_2024, MoonBoardVariant.MINI_2025)

/** "In gyms: 82 %", or "Rare in gyms: < 1 %" in the accent colour. */
@Composable
private fun GymShareText(share: Double, flagRare: Boolean = true) {
    val rare = flagRare && BoardGymShares.isRare(share)
    val percent = java.text.NumberFormat.getPercentInstance(LocalConfiguration.current.locales[0])
    // Under half a percent rounds to "0 %", which reads as "none": say "< 1 %" instead.
    val value = if (share < 0.005) "< " + percent.format(0.01) else percent.format(share)
    Text(
        stringResource(if (rare) R.string.board_gym_share_rare else R.string.board_gym_share, value),
        style = MaterialTheme.typography.bodySmall,
        color = if (rare) OrangeAccent else MaterialTheme.colorScheme.onSurfaceVariant,
        fontWeight = if (rare) FontWeight.SemiBold else null,
        modifier = Modifier.testTag("board_gym_share"),
    )
}

/** Second look for a rare pick: few gyms have it, so a wrong choice is more likely than a rare board. */
@Composable
private fun RareBoardHint(
    share: Double,
    @StringRes text: Int = R.string.board_gym_share_rare_hint,
    onCheck: (() -> Unit)? = null,
) {
    if (!BoardGymShares.isRare(share)) return
    Row(
        Modifier.fillMaxWidth().testTag("board_gym_share_rare_hint"),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(Icons.Outlined.Info, contentDescription = null, tint = OrangeAccent, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Column {
            Text(
                stringResource(text),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            onCheck?.let { BoardSizeCheckLink(it) }
        }
    }
}

/** Outcome of the optional Bluetooth family search shown inside the board picker. */
sealed interface BluetoothFamilyResult {
    data class Detected(val brand: BoardBrand) : BluetoothFamilyResult
    data object None : BluetoothFamilyResult
}

/**
 * Schematic Shiny Wall variant for the picker: the big-hold rows (every second
 * one shifted by half a hold) and, on Full walls, the small holds between
 * them. Shown only when the variant's wall image (board_images/shinywall) is
 * missing.
 */
@Composable
private fun ShinyWallSchematic(variant: ShinyWallVariant, modifier: Modifier = Modifier) {
    val big = MaterialTheme.colorScheme.onSurfaceVariant
    val small = big.copy(alpha = 0.45f)
    val bigRows = if (variant == ShinyWallVariant.ST0 || variant == ShinyWallVariant.ST3) 14 else 18
    val withSmallHolds = variant == ShinyWallVariant.ST4 || variant == ShinyWallVariant.ST5
    androidx.compose.foundation.Canvas(modifier) {
        val columns = variant.columns
        val cell = minOf(size.width / columns, size.height / bigRows)
        val left = (size.width - cell * columns) / 2f + cell / 2f
        val bottom = size.height - (size.height - cell * bigRows) / 2f - cell / 2f
        for (row in 0 until bigRows) {
            val shifted = row % 2 == 1
            val y = bottom - row * cell
            for (column in 0 until if (shifted) columns - 1 else columns) {
                val x = left + (column + if (shifted) 0.5f else 0f) * cell
                drawCircle(big, radius = cell * 0.24f, center = androidx.compose.ui.geometry.Offset(x, y))
            }
            if (withSmallHolds && row < bigRows - 1) {
                for (column in 0 until columns - 1) {
                    val x = left + (column + 0.5f) * cell
                    drawCircle(small, radius = cell * 0.12f, center = androidx.compose.ui.geometry.Offset(x, y - cell / 2f))
                }
            }
        }
    }
}
