package com.cruxcoach.android.communityclient

import com.cruxcoach.android.ui.navigation.Routes
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.JoinRedirect
import com.cruxcoach.communityclient.PublicInvite
import com.cruxcoach.communityclient.CommunityInvite
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Asks `https://<host>/join` for the community's current public invite, with a client of its own:
 * it follows no redirect (the answer is read, never followed), keeps no cookies and no cache, and
 * gives up quickly. Only a 302 to exactly the host's invite address counts ([PublicInvite]). The
 * code it finds lives in the caller's memory only: nothing here logs, stores or throws it.
 *
 * [allowInsecure] lets tests talk to a local server over http; the app never sets it.
 */
internal class CommunityInviteFetcher(
    private val allowInsecure: Boolean = false,
) {
    /** Throws an IOException when the server cannot be reached. */
    suspend fun fetch(endpoint: CommunityEndpoint): JoinRedirect = withContext(Dispatchers.IO) {
        if (!endpoint.secure && !allowInsecure) return@withContext JoinRedirect.Refused(0)
        val request = Request.Builder()
            .url(PublicInvite.url(endpoint))
            .header("Cache-Control", "no-store")
            .get()
            .build()
        sharedClient.newCall(request).execute().use { response ->
            // Several Location headers are as wrong as none.
            PublicInvite.fromResponse(response.code, response.headers("Location").singleOrNull(), endpoint)
        }
    }

    private companion object {
        /** Made on the first fetch (off the main thread), then shared for the process: a TLS client is not cheap. */
        val sharedClient: OkHttpClient by lazy { newClient() }

        private const val CONNECT_SECONDS = 10L
        private const val READ_SECONDS = 10L
        private const val CALL_SECONDS = 15L

        /** Not the app's shared client: that one may follow redirects and carry interceptors. */
        fun newClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .cookieJar(CookieJar.NO_COOKIES)
            .cache(null)
            .retryOnConnectionFailure(false)
            .connectTimeout(CONNECT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(READ_SECONDS, TimeUnit.SECONDS)
            .callTimeout(CALL_SECONDS, TimeUnit.SECONDS)
            .build()
    }
}

/**
 * An invite link opened from outside, on its way from the activity to the community screen. In
 * memory only: not in the navigation's arguments, which Android keeps in saved state.
 */
internal object CommunityInviteInbox {
    private val pending = MutableStateFlow<CommunityInvite?>(null)

    /** The link waiting, for a screen that is open already. */
    val waiting: StateFlow<CommunityInvite?> = pending.asStateFlow()

    fun put(invite: CommunityInvite) {
        pending.value = invite
    }

    fun take(): CommunityInvite? = pending.getAndUpdate { null }
}

/**
 * An invite link of [community] opened from outside: it waits in [CommunityInviteInbox] and the
 * route opens Community, where "Join" uses it (nothing is sent before). Null for anything else.
 */
internal fun communityInviteRoute(link: String, community: CommunityEndpoint): String? {
    val invite = CommunityInvite.parse(link)?.takeIf { it.endpoint == community } ?: return null
    CommunityInviteInbox.put(invite)
    return Routes.community()
}
