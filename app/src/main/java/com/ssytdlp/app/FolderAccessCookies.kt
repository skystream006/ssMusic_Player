package com.ssytdlp.app

import com.ssytdlp.app.core.Account
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.Cookie
import okhttp3.Interceptor
import okhttp3.Response

/** Folder grants supplement, but never replace, the selected server's bearer session. */
internal class FolderAccessCookies(private val currentAccount: () -> Account?) : Interceptor {
    private var owner: MetadataOwner? = null
    private var grant: Cookie? = null

    @Synchronized fun clear() { owner = null; grant = null }

    fun observeAccount(accounts: StateFlow<Account?>) {
        CoroutineScope(SupervisorJob() + Dispatchers.Unconfined).launch {
            accounts.collect { account ->
                synchronized(this@FolderAccessCookies) {
                    if (owner != account?.let(::MetadataOwner)) clear()
                }
            }
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val account = requireNotNull(request.tag(ServerApi.RequestOwner::class.java)).account
        val identity = MetadataOwner(account)
        val cookie = synchronized(this) {
            if (owner != identity) { owner = identity; grant = null }
            grant?.takeIf { it.expiresAt > System.currentTimeMillis() && it.matches(request.url) }
        }
        val authenticated = request.newBuilder().removeHeader("Cookie").apply {
            cookie?.let { header("Cookie", "${it.name}=${it.value}") }
        }.build()
        val response = chain.proceed(authenticated)
        synchronized(this) {
            val grantsAccess = response.isSuccessful && request.method == "POST" &&
                (request.url.encodedPath == "/api/library/entries" ||
                    Regex("/api/library/folders/[^/]+/unlock").matches(request.url.encodedPath))
            if (grantsAccess && currentAccount()?.let(::MetadataOwner) == identity && owner == identity) {
                Cookie.parseAll(request.url, response.headers).lastOrNull {
                    it.name == NAME && it.hostOnly && it.secure && it.httpOnly &&
                        it.domain == request.url.host && it.path == "/"
                }?.let { grant = it.takeIf { value -> value.expiresAt > System.currentTimeMillis() } }
            }
        }
        return response
    }

    private companion object { const val NAME = "ssmusic_folder_access" }
}
