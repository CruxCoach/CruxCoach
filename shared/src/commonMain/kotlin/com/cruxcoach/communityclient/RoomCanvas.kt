package com.cruxcoach.communityclient

/**
 * A room's canvas, as the Buzz phone app loads it (mobile/lib/shared/relay/nostr_filters.dart,
 * features/channels/channel_management_provider.dart `channelCanvasProvider`): kind:40100 with
 * the room's `h` tag, newest only.
 */
fun CommunityFilters.canvas(channelId: String): RelayFilter =
    RelayFilter(kinds = listOf(CommunityKinds.CANVAS), tags = mapOf('h' to listOf(channelId)), limit = 1)

/**
 * The canvas text among [events]: the newest kind:40100 of [channelId] (on a tie the lowest id,
 * as for replaceable events), null if there is none or it was emptied (Buzz removes a canvas by
 * writing an empty one).
 */
fun latestCanvas(events: List<CommunityEvent>, channelId: String): String? =
    events.filter { it.kind == CommunityKinds.CANVAS && it.channelId == channelId }
        .maxWithOrNull(compareBy<CommunityEvent> { it.createdAt }.thenByDescending { it.id })
        ?.content
        ?.takeIf { it.isNotBlank() }
