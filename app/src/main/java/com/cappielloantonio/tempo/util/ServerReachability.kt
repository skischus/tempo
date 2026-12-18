package com.cappielloantonio.tempo.util

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.cappielloantonio.tempo.App
import com.cappielloantonio.tempo.subsonic.base.ApiResponse
import com.cappielloantonio.tempo.subsonic.models.SubsonicResponse
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import java.util.concurrent.TimeUnit

/** A validated mobile network says nothing about reachability of a LAN-only server. */
object ServerReachability {
    const val ONLY_DOWNLOADS = "allplay_only_downloads"
    private val main = Handler(Looper.getMainLooper())
    private val state = MutableLiveData<Boolean?>()
    private var current: Call<ApiResponse>? = null
    private var checkedAt = 0L
    private var account: String? = null

    @JvmStatic fun status(): LiveData<Boolean?> = state
    @JvmStatic fun manual() = App.getInstance().preferences.getBoolean(ONLY_DOWNLOADS, false)
    @JvmStatic fun offline() = manual() || state.value == false
    @JvmStatic fun online() = !manual() && state.value == true

    @JvmStatic @JvmOverloads fun check(force: Boolean = false) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { check(force) }
            return
        }
        val server = Preferences.getServerId()
        if (account != server) reset()
        account = server
        if (Preferences.getInUseServerAddress().isNullOrBlank() ||
            (Preferences.getToken() == null && Preferences.getPassword() == null)) return
        if (manual()) {
            current?.cancel()
            current = null
            publish(false)
            return
        }
        if (current != null || (!force && checkedAt != 0L && SystemClock.elapsedRealtime() - checkedAt < 20000)) return
        probe(true)
    }

    private fun probe(allowSwitch: Boolean) {
        val address = Preferences.getInUseServerAddress()
        try {
            val call = App.getSubsonicClientInstance(false).getSystemClient().ping()
            current = call
            call.timeout().timeout(4, TimeUnit.SECONDS)
            call.enqueue(object : Callback<ApiResponse> {
                override fun onFailure(call: Call<ApiResponse>, t: Throwable) = complete(call, null)
                override fun onResponse(call: Call<ApiResponse>, response: Response<ApiResponse>) {
                    val body = runCatching { response.body()?.subsonicResponse }.getOrNull()
                    complete(call, body?.takeIf { response.isSuccessful && it.status == "ok" && it.error == null })
                }

                private fun complete(call: Call<ApiResponse>, reply: SubsonicResponse?) {
                    if (current !== call) return
                    current = null
                    if (account != Preferences.getServerId() || address != Preferences.getInUseServerAddress() || manual()) {
                        ServerReachability.check(true)
                        return
                    }
                    if (reply == null && allowSwitch && Preferences.isServerSwitchable()) {
                        Preferences.setServerSwitchableTimer()
                        Preferences.switchInUseServerAddress()
                        App.refreshSubsonicClient()
                        probe(false)
                    } else {
                        if (reply != null) Preferences.setOpenSubsonic(reply.openSubsonic == true)
                        publish(reply != null)
                    }
                }
            })
        } catch (_: Exception) {
            current = null
            publish(false)
        }
    }

    private fun publish(available: Boolean) {
        checkedAt = SystemClock.elapsedRealtime()
        if (state.value != available) state.value = available
    }

    @JvmStatic fun reset() {
        current?.cancel()
        current = null
        account = null
        checkedAt = 0L
        state.value = null
    }
}
