package com.cappielloantonio.tempo.dlna

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.google.gson.Gson
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

internal data class Target(val id: String, val label: String) {
    override fun toString() = label
}

internal class MusicAssistant(address: String, private val token: String) {
    private val endpoint = address.trimEnd('/').toHttpUrl().also {
        require(it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null)
        require(token.isNotBlank())
    }.newBuilder().addPathSegment("api").build()

    private val client = OkHttpClient.Builder().followRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(20, TimeUnit.SECONDS).build()

    fun cancel() = client.dispatcher.cancelAll()

    private fun call(command: String, args: Map<String, Any> = emptyMap()): JsonElement {
        val json = Gson().toJson(mapOf("message_id" to "tempo", "command" to command, "args" to args))
        val request = Request.Builder().url(endpoint).header("Authorization", "Bearer $token")
            .post(json.toRequestBody("application/json".toMediaType())).build()
        client.newCall(request).execute().use {
            if (it.code == 401 || it.code == 403) throw SecurityException()
            check(it.isSuccessful)
            val data = JsonParser.parseString(it.body.string().ifBlank { "null" })
            if (!data.isJsonObject) return data
            val obj = data.asJsonObject
            check(!obj.has("error_code") && !obj.has("error"))
            return obj.get("result") ?: obj
        }
    }

    fun targets(sources: Boolean): List<Target> {
        val result = call(if (sources) "providers" else "players/all")
        return result.asJsonArray.mapNotNull { element ->
            val item = element.asJsonObject
            fun field(key: String) = item.get(key)?.takeUnless { it.isJsonNull }?.asString
            if (sources && field("domain") !in listOf("opensubsonic", "subsonic", "navidrome")) return@mapNotNull null
            if (field("available") == "false" || field("enabled") == "false") return@mapNotNull null
            val id = field(if (sources) "instance_id" else "player_id") ?: return@mapNotNull null
            val name = field("display_name") ?: field("name") ?: id
            Target(id, if (sources) "$name ($id)" else name)
        }
    }

    fun play(player: String, source: String, ids: List<String>) {
        require(ids.isNotEmpty())
        val uris = ids.map { id ->
            require(id.matches(Regex("[a-zA-Z0-9._-]+")))
            "$source://track/$id"
        }
        call("player_queues/play_media", mapOf("queue_id" to player, "media" to uris, "option" to "play"))
    }

    fun control(player: String, action: String) {
        call("players/cmd/$action", mapOf("player_id" to player))
    }
}
