package com.cruxcoach.communityclient

/**
 * What `GET https://<host>/join` answered. Our server hands out its current public invite there
 * (30 days, 50 uses, renewed every hour) as a 302 to `https://<host>/invite/v2.<code>`, or 503
 * while joining is paused. Only these two answers count, and the redirect is read, never followed.
 */
sealed interface JoinRedirect {
    /** The current public invite. Its code never shows in [toString]. */
    class Invite(val invite: CommunityInvite) : JoinRedirect {
        override fun toString(): String = "Invite(${invite.endpoint.host})"
    }

    /** 503: the operator paused joining. */
    data object Paused : JoinRedirect

    /** Any other answer, or a 302 that does not point exactly at an invite of the same host. */
    data class Refused(val status: Int) : JoinRedirect
}

/** Reads the answer of `/join`; the HTTP request itself is the app's (a client that follows no redirect). */
object PublicInvite {
    const val PATH = "/join"

    /** A v2 code after `v2.`: unpadded base64url of 32 bytes. */
    private const val CODE_CHARS = 43
    private const val CODE_PREFIX = "v2."

    fun url(endpoint: CommunityEndpoint): String = endpoint.httpUrl(PATH)

    /**
     * [location] is the response's one `Location` header (null if it had none or several). A 302
     * counts only with a Location of exactly `<origin of endpoint>/invite/v2.` and 43 base64url
     * characters: no other host, scheme, port or path, no query, fragment or v1 code.
     */
    fun fromResponse(status: Int, location: String?, endpoint: CommunityEndpoint): JoinRedirect = when (status) {
        302 -> location?.let { inviteAt(it, endpoint) }?.let { JoinRedirect.Invite(it) } ?: JoinRedirect.Refused(status)
        503 -> JoinRedirect.Paused
        else -> JoinRedirect.Refused(status)
    }

    /** The invite [location] names, if it is exactly the invite address of [endpoint]'s host. */
    internal fun inviteAt(location: String, endpoint: CommunityEndpoint): CommunityInvite? {
        val prefix = endpoint.httpOrigin + "/invite/" + CODE_PREFIX
        if (!location.startsWith(prefix)) return null
        val rest = location.substring(prefix.length)
        if (rest.length != CODE_CHARS || !rest.all(::isBase64Url)) return null
        return CommunityInvite(endpoint, CODE_PREFIX + rest)
    }

    private fun isBase64Url(c: Char): Boolean = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_'
}
