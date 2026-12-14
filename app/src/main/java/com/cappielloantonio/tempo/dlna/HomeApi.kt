package com.cappielloantonio.tempo.dlna

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.Proxy
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Bind the stored token to the exact server address so editing the URL cannot forward it.
internal class HomeCredentials(context: Context) {
    private val prefs = context.getSharedPreferences("ha_cast", Context.MODE_PRIVATE)
    private val alias = "allplay.homeassistant"
    val address get() = prefs.getString("address", "").orEmpty()

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance("AES", "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }

    fun save(url: String, token: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(url.toByteArray())
        val bytes = cipher.doFinal(token.toByteArray())
        prefs.edit().putString("address", url)
            .putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("secret", Base64.encodeToString(bytes, Base64.NO_WRAP)).apply()
    }

    fun read(url: String): String {
        require(url.isNotBlank() && url == address)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val iv = Base64.decode(prefs.getString("iv", "").orEmpty(), Base64.NO_WRAP)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        cipher.updateAAD(url.toByteArray())
        return String(cipher.doFinal(Base64.decode(prefs.getString("secret", "").orEmpty(), Base64.NO_WRAP)),
            Charsets.UTF_8)
    }

    fun forget() {
        prefs.edit().clear().apply()
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
    }
}

internal data class HomePlayer(val id: String, val name: String, val features: Int)

internal class HomeApi(address: String, private val token: String) {
    private val server = address.toHttpUrl().also {
        require(it.encodedPath == "/" && it.query == null && it.fragment == null)
        require(it.username.isEmpty() && it.password.isEmpty() && token.isNotBlank())
    }
    private val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).followRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(15, TimeUnit.SECONDS).build()

    private fun request(path: String, data: JSONObject? = null): String {
        val builder = Request.Builder().url(server.newBuilder().encodedPath("/api/$path").build())
            .header("Authorization", "Bearer $token")
        if (data != null) builder.post(data.toString().toRequestBody("application/json".toMediaType()))
        client.newCall(builder.build()).execute().use {
            if (it.code == 401 || it.code == 403) throw SecurityException()
            check(it.isSuccessful)
            return if (data == null) it.body.string() else ""
        }
    }

    fun players(): List<HomePlayer> {
        val states = JSONArray(request("states"))
        return (0 until states.length()).mapNotNull { i ->
            val entity = states.getJSONObject(i)
            val id = entity.optString("entity_id")
            if (!id.startsWith("media_player.") || entity.optString("state") == "unavailable")
                return@mapNotNull null
            val attributes = entity.getJSONObject("attributes")
            val flags = attributes.optInt("supported_features", 512)
            if ((flags and 512) == 0) return@mapNotNull null
            HomePlayer(id, attributes.optString("friendly_name", id), flags)
        }.sortedBy { it.name }
    }

    fun send(id: String, action: String, url: String? = null) {
        val body = JSONObject().put("entity_id", id)
        if (url != null) body.put("media_content_id", url).put("media_content_type", "music")
        request("services/media_player/$action", body)
    }
}
