package com.cruxcoach.domain.board

/**
 * The holds of every climb a board filter matches, small enough to stay in memory (about 10 MB for the 115,000
 * climbs of Kilter at 40°). Reading them from the database takes a phone seconds; with them at hand, a hold search
 * or a heat map takes milliseconds.
 */
class CatalogueHolds private constructor(
    private val uuids: List<String>,
    /** Where each climb's holds end in [placements]; they begin where the climb before it ends. */
    private val ends: IntArray,
    private val placements: IntArray,
    private val roles: ByteArray,
) {
    /**
     * The climbs that use every hold of [selected], in any role, and only holds that are [inside]. A climb without
     * holds never matches.
     */
    fun matching(selected: Set<Int>, inside: ((placementId: Int) -> Boolean)? = null): Set<String> {
        val wanted = selected.toIntArray()
        val result = HashSet<String>()
        var start = 0
        for (climb in uuids.indices) {
            val end = ends[climb]
            if (end > start && wanted.all { contains(it, start, end) } &&
                (inside == null || (start until end).all { inside(placements[it]) })
            ) result += uuids[climb]
            start = end
        }
        return result
    }

    private fun contains(placement: Int, start: Int, end: Int): Boolean {
        for (i in start until end) if (placements[i] == placement) return true
        return false
    }

    /** How often each hold is used, with [role] only in that role, as [HoldHeatmapComputer] counts it. */
    fun usage(role: Int? = null): Map<Int, Int> {
        val wanted = role?.let { roleIndex(it) }
        val counts = HashMap<Int, Int>()
        for (i in placements.indices) {
            if (wanted == null || roles[i] == wanted) counts[placements[i]] = (counts[placements[i]] ?: 0) + 1
        }
        return counts
    }

    class Builder {
        private val uuids = ArrayList<String>()
        private var ends = IntArray(1024)
        private var placements = IntArray(8192)
        private var roles = ByteArray(8192)
        private var size = 0

        fun add(uuid: String, frames: String) {
            BoardClimbParser.forEachHold(frames) { placement, role ->
                if (size == placements.size) {
                    placements = placements.copyOf(size * 2)
                    roles = roles.copyOf(size * 2)
                }
                placements[size] = placement
                roles[size++] = roleIndex(role)
            }
            if (uuids.size == ends.size) ends = ends.copyOf(ends.size * 2)
            ends[uuids.size] = size
            uuids += uuid
        }

        fun build() = CatalogueHolds(uuids, ends.copyOf(uuids.size), placements.copyOf(size), roles.copyOf(size))
    }

    private companion object {
        private val ROLES = listOf(HoldRole.START, HoldRole.HAND, HoldRole.FINISH, HoldRole.FOOT)

        fun roleIndex(role: Int): Byte = ROLES.indexOf(HoldRole.roleClass(role)).toByte()
    }
}
