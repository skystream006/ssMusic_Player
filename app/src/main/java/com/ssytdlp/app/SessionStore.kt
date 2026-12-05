package com.ssytdlp.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.ssytdlp.app.core.Account
import com.ssytdlp.app.core.ApiJson
import com.ssytdlp.app.core.AuthProtocol
import com.ssytdlp.app.core.PendingLogin
import com.ssytdlp.app.core.User
import java.security.KeyStore
import java.time.Instant
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString

class SessionStore(context: Context) {
    private val preferences = context.getSharedPreferences("private_session", Context.MODE_PRIVATE)
    private val settings = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val mutableOfflineCacheSize = MutableStateFlow(OfflineCacheSize.fromPreference(
        runCatching { settings.getLong("offline_cache_bytes", OfflineCacheSize.DEFAULT.bytes) }.getOrNull()))
    internal val offlineCacheSize = mutableOfflineCacheSize.asStateFlow()
    private val mutableCacheVideos = MutableStateFlow(settings.getBoolean("cache_videos", false))
    internal val cacheVideos = mutableCacheVideos.asStateFlow()
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val mutableAccount = MutableStateFlow(read("account")?.let {
        runCatching { ApiJson.decodeFromString<Account>(it) }.getOrNull()
    }?.takeIf { runCatching { Instant.parse(it.session.expiresAt).isAfter(Instant.now()) }.getOrDefault(false) })
    val account = mutableAccount.asStateFlow()
    private val mutableLanPlayback = MutableStateFlow(read("lan_playback")?.let {
        runCatching { ApiJson.decodeFromString<LanPlaybackConfig>(it) }.getOrNull()
    }?.takeIf { it.belongsTo(mutableAccount.value) })
    internal val lanPlayback = mutableLanPlayback.asStateFlow()
    internal val wifiNetwork = WifiNetwork(context)
    val playback = PlaybackStore(context).apply { setAccount(mutableAccount.value) }
    internal val artworkCache = MetadataArtworkCache().apply { setAccount(mutableAccount.value) }
    internal val audioCache = AudioCache(context, maxBytes = offlineCacheSize.value.bytes,
        onSessionExpired = { clear(it) }, cacheVideos = cacheVideos.value)
        .apply { setAccount(mutableAccount.value) }
    private val mutableLibraryAccess = MutableStateFlow(0L)
    internal val libraryAccess = mutableLibraryAccess.asStateFlow()

    init {
        // Folder cookies intentionally live only in memory. Do not restore their delivered media.
        if (settings.getBoolean("folder_access_used", false)) {
            resetLibraryAccess()
            check(settings.edit().putBoolean("folder_access_used", false).commit()) {
                "Unable to reset folder access state."
            }
        }
    }

    internal fun noteFolderAccess() {
        check(settings.edit().putBoolean("folder_access_used", true).commit()) {
            "Unable to save folder access state."
        }
    }

    internal fun resetLibraryAccess() {
        audioCache.clearAccess()
        playback.clearPlayback()
        artworkCache.clear()
        mutableLibraryAccess.value++
    }

    @Synchronized internal fun chooseOfflineCacheSize(size: OfflineCacheSize) {
        audioCache.setMaxBytes(size.bytes)
        settings.edit().putLong("offline_cache_bytes", size.bytes).apply()
        mutableOfflineCacheSize.value = size
    }

    @Synchronized internal fun chooseCacheVideos(enabled: Boolean) {
        audioCache.setVideoCachingEnabled(enabled)
        settings.edit().putBoolean("cache_videos", enabled).apply()
        mutableCacheVideos.value = enabled
    }

    var pending: PendingLogin?
        @Synchronized get() = read("pending")?.let { runCatching { ApiJson.decodeFromString<PendingLogin>(it) }.getOrNull() }
        @Synchronized set(value) { write("pending", value?.let { ApiJson.encodeToString(it) }) }

    @Synchronized fun save(account: Account) {
        val previous = mutableAccount.value
        if (previous?.origin != account.origin || previous.user.id != account.user.id ||
            previous.session.token != account.session.token) setLanPlayback(null)
        write("account", ApiJson.encodeToString(account))
        pending = null
        playback.setAccount(account)
        artworkCache.setAccount(account)
        audioCache.setAccount(account)
        mutableAccount.value = account
    }

    @Synchronized internal fun configureLanPlayback(input: String) {
        val primary = checkNotNull(account.value) { "Sign in before configuring LAN playback." }
        val trimmed = input.trim()
        val origin = trimmed.takeIf { it.isNotEmpty() }?.let {
            AuthProtocol.normalizeOrigin(if ("://" in it) it else "https://$it")
        }
        require(origin != primary.origin) { "Use a different LAN hostname from the primary server." }
        if (origin == mutableLanPlayback.value?.origin) return
        pending = null
        setLanPlayback(origin?.let { LanPlaybackConfig(primary.origin, primary.user.id, it) })
    }

    @Synchronized internal fun saveLanAccount(expected: Account, config: LanPlaybackConfig, lan: Account) {
        val primary = account.value
        check(primary?.origin == expected.origin && primary.user.id == expected.user.id &&
            primary.session.token == expected.session.token && mutableLanPlayback.value == config &&
            lan.origin == config.origin) { "The LAN configuration or primary account changed. Sign in again." }
        require(lan.user.id == expected.user.id) { "Sign in to LAN with the same account as the primary server." }
        setLanPlayback(config.copy(account = lan))
    }

    @Synchronized internal fun clearLanSession(expectedToken: String? = null) {
        val config = mutableLanPlayback.value ?: return
        if (expectedToken != null && config.account?.session?.token != expectedToken) return
        setLanPlayback(config.copy(account = null))
    }

    private fun setLanPlayback(config: LanPlaybackConfig?) {
        write("lan_playback", config?.let { ApiJson.encodeToString(it) })
        mutableLanPlayback.value = config
    }

    @Synchronized fun updateUser(expected: Account, user: User): Boolean {
        if (mutableAccount.value != expected || user.id != expected.user.id) return false
        if (user != expected.user) {
            val updated = expected.copy(user = user)
            write("account", ApiJson.encodeToString(updated))
            mutableAccount.value = updated
        }
        return true
    }

    @Synchronized fun clear(expectedToken: String? = null) {
        if (expectedToken != null && mutableAccount.value?.session?.token != expectedToken) return
        write("account", null)
        setLanPlayback(null)
        pending = null
        playback.setAccount(null)
        artworkCache.setAccount(null)
        audioCache.setAccount(null)
        settings.edit().putBoolean("folder_access_used", false).apply()
        mutableAccount.value = null
    }

    private fun key(): SecretKey = (keyStore.getKey("ssmusic.session", null) as? SecretKey) ?: KeyGenerator
        .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("ssmusic.session", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()

    private fun read(name: String): String? {
        val encrypted = preferences.getString(name, null) ?: return null
        return runCatching {
            val parts = encrypted.split(':')
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
            cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
            String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
        }.getOrElse {
            preferences.edit().remove(name).commit()
            null
        }
    }

    private fun write(name: String, value: String?) {
        val encoded = value?.let {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
            Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(cipher.doFinal(it.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        }
        check(preferences.edit().putString(name, encoded).commit()) { "Unable to save the private session on this device." }
    }
}
