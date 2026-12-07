package com.cruxcoach.android.ble

import com.cruxcoach.domain.board.BoardBrand

/**
 * Operational connection capacity inferred for the current controller session.
 *
 * [UNKNOWN] is no longer produced by [BoardControllerProfiles] — an
 * unclassified controller is treated as [SINGLE], which is what real hardware
 * does. It remains for call sites that reason about "no board at all".
 */
internal enum class BoardConnectionCapacity {
    SINGLE,
    MULTIPLE,
    UNKNOWN,
}

internal object BoardConnectionOwner {
    const val SESSION = "session"
    const val RELAY = "relay"
    const val BOARD_MESH = "board-mesh"
    const val SIZE_CHECK = "size-check"

    /** A climb waits for its holds on a Quantum wall; it can only light while the link is up. */
    const val WAITING_CLIMB = "waiting-climb"
}

/** What happens to the LEDs after the final controller connection closes. */
internal enum class BoardProjectionLifetime {
    RETAINED_AFTER_DISCONNECT,
    UNTIL_LAST_CONNECTION,
}

internal data class BoardControllerProfile(
    val connectionCapacity: BoardConnectionCapacity,
    val projectionLifetime: BoardProjectionLifetime,
    /** A relay only adds value when an Aurora controller appears exclusive. */
    val relaySupported: Boolean,
)

/**
 * One capability registry for connection, queue and relay UX.
 *
 * **Every physical controller counts as exclusive until observed otherwise.**
 * That is not a guess about firmware, it is how the boards behave and how their
 * own apps treat them: the Kilter app tries each of a wall's endpoints in turn
 * and, when none accepts, can only say "both signals are busy or out of range"
 * — it cannot tell an occupied controller from an absent one either. It ships
 * an inactivity auto-disconnect for the same reason: the board has to be handed
 * back before the next climber can use it.
 *
 * After connecting, CruxCoach checks whether the same controller continues to
 * publish a connectable advertisement. That is the generic runtime signal used
 * by the app for another central being able to discover and connect; absent or
 * inconclusive observations retain the conservative single-client behaviour.
 *
 * CruxRelay is our own endpoint, so its multi-client capacity is known outright.
 *
 * A Shiny Wall controller keeps advertising while connected, but only to hand
 * the wall over: its own app (1.1.7) warns "If another device is already
 * connected, it will be disconnected" and tells the dropped phone "You've been
 * disconnected from the wall". The newest connection wins and only one phone
 * drives the wall, so it is exclusive whatever the advertisement suggests.
 */
internal object BoardControllerProfiles {
    fun forBoard(board: DiscoveredBoard?): BoardControllerProfile = resolve(
        brand = board?.boardBrand,
        isCruxRelay = board?.isCruxRelay == true,
        advertisesWhileConnected = board?.advertisesWhileConnected,
    )

    fun resolve(
        brand: BoardBrand?,
        isCruxRelay: Boolean = false,
        advertisesWhileConnected: Boolean? = null,
    ): BoardControllerProfile {
        if (isCruxRelay) {
            return BoardControllerProfile(
                connectionCapacity = BoardConnectionCapacity.MULTIPLE,
                projectionLifetime = BoardProjectionLifetime.RETAINED_AFTER_DISCONNECT,
                relaySupported = false,
            )
        }

        val capacity = if (advertisesWhileConnected == true && brand != BoardBrand.SHINYWALL) {
            BoardConnectionCapacity.MULTIPLE
        } else {
            BoardConnectionCapacity.SINGLE
        }
        return BoardControllerProfile(
            connectionCapacity = capacity,
            projectionLifetime = if (brand == BoardBrand.MOONBOARD) {
                BoardProjectionLifetime.UNTIL_LAST_CONNECTION
            } else {
                BoardProjectionLifetime.RETAINED_AFTER_DISCONNECT
            },
            relaySupported = brand?.isInteractive == true && brand != BoardBrand.SHINYWALL &&
                capacity == BoardConnectionCapacity.SINGLE,
        )
    }
}
