package com.cappielloantonio.tempo.dlna

import android.app.Activity
import android.app.AlertDialog
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.text.InputType
import android.view.WindowManager
import android.widget.*
import com.cappielloantonio.tempo.R
import java.net.Inet4Address
import java.util.concurrent.Executors
import java.util.function.Supplier

class HomeCastDialog(private val host: Activity) {
    private val credentials = HomeCredentials(host)
    private val worker = Executors.newSingleThreadExecutor()
    private val panel = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
        val p = (16 * resources.displayMetrics.density).toInt()
        setPadding(p, p, p, p)
    }
    private val status = TextView(host)
    private val dialog = AlertDialog.Builder(host).setTitle("Home Assistant")
        .setView(ScrollView(host).apply { addView(panel) })
        .setNegativeButton(android.R.string.cancel, null).create()
    @Volatile private var closed = false
    private var busy = false
    private var fetched = false
    // Access these only on the serial executor, including during shutdown.
    private var relay: TrackRelay? = null
    private var stop: (() -> Unit)? = null

    fun dismiss() = dialog.dismiss()

    private fun ui(action: () -> Unit) {
        host.runOnUiThread { if (!closed && dialog.isShowing) action() }
    }

    private fun button(label: String, click: () -> Unit) {
        panel.addView(Button(host).apply {
            text = label
            setAllCaps(false)
            setOnClickListener { if (!busy && !closed) click() }
        })
    }

    private fun <T> submit(error: Int, task: () -> T, done: (T) -> Unit) {
        busy = true
        worker.execute {
            val result = runCatching(task)
            ui {
                busy = false
                result.onSuccess(done).onFailure {
                    status.setText(if (it is SecurityException) R.string.ha_auth else error)
                }
            }
        }
    }

    fun show(source: Supplier<String?>, pauseLocal: Runnable) {
        val url = EditText(host).apply {
            setHint(R.string.ha_address)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(credentials.address)
        }
        val secret = EditText(host).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled = false
            setHint(if (credentials.address.isEmpty()) R.string.ha_token else R.string.ha_saved)
        }
        panel.addView(status)
        panel.addView(url)
        panel.addView(secret)
        panel.addView(TextView(host).apply { setText(R.string.ha_hint) })
        button(host.getString(R.string.ha_connect)) {
            val address = url.text.toString().trim().trimEnd('/')
            val entered = secret.text.toString().trim()
            if (entered.isEmpty() && (address.isEmpty() || address != credentials.address)) {
                status.setText(R.string.ha_missing)
            } else {
                status.setText(R.string.dlna_connect)
                submit(R.string.ha_error, {
                    val token = entered.ifEmpty { credentials.read(address) }
                    val api = HomeApi(address, token)
                    val players = api.players()
                    val saved = entered.isEmpty() || (!closed &&
                        runCatching { credentials.save(address, token) }.isSuccess)
                    Triple(api, players, saved)
                }) { (api, players, saved) ->
                    when {
                        !saved -> status.setText(R.string.ha_storage)
                        players.isEmpty() -> status.setText(R.string.ha_empty)
                        else -> {
                            secret.text.clear()
                            panel.removeAllViews()
                            panel.addView(status)
                            status.setText(R.string.ha_choose)
                            players.forEach { player ->
                                button("${player.name}\n${player.id}") {
                                    start(api, player, source, pauseLocal)
                                }
                            }
                        }
                    }
                }
            }
        }
        button(host.getString(R.string.ha_forget)) {
            submit(R.string.ha_storage, { credentials.forget() }) {
                url.text.clear()
                secret.text.clear()
                secret.setHint(R.string.ha_token)
                status.text = ""
            }
        }
        dialog.setOnDismissListener {
            closed = true
            worker.execute {
                relay?.close()
                runCatching { stop?.invoke() }
                stop = null
                relay = null
            }
            worker.shutdown()
            panel.removeAllViews()
        }
        dialog.show()
    }

    private fun start(api: HomeApi, player: HomePlayer, source: Supplier<String?>, pause: Runnable) {
        val stream = source.get()
        if (stream == null) {
            status.setText(R.string.dlna_music)
            return
        }
        val manager = host.getSystemService(ConnectivityManager::class.java)
        val network = manager?.activeNetwork
        val link = network?.let { manager.getLinkProperties(it) }?.linkAddresses
            ?.firstOrNull { it.address is Inet4Address && it.address.isSiteLocalAddress }
        if (link == null || manager?.getNetworkCapabilities(network)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) {
            status.setText(R.string.dlna_wifi)
            return
        }
        // Either HA's transcoder or the ESPHome speaker can fetch the opaque stream URL.
        val local = link.address.address
        fun onWifi(peer: java.net.InetAddress): Boolean {
            if (peer !is Inet4Address || !peer.isSiteLocalAddress) return false
            val remote = peer.address
            return (0 until link.prefixLength).all { bit ->
                val diff = local[bit / 8].toInt() xor remote[bit / 8].toInt()
                (diff and (128 shr (bit % 8))) == 0
            }
        }
        status.setText(R.string.ha_waiting)
        fetched = false
        submit(R.string.ha_control, {
            val server = TrackRelay(link.address, ::onWifi,
                stream, {
                    ui {
                        fetched = true
                        pause.run()
                        status.text = player.name
                    }
                }, { ui { status.setText(R.string.ha_stream) } })
            relay = server
            try {
                server.start()
                if (!closed) {
                    api.send(player.id, "play_media", server.url)
                    if ((player.features and 4096) != 0) stop = { api.send(player.id, "media_stop") }
                }
            } catch (e: Exception) {
                server.close()
                relay = null
                throw e
            }
        }) {
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setText(R.string.dlna_stop)
            panel.removeAllViews()
            panel.addView(status)
            status.postDelayed({ if (!closed && !fetched) status.setText(R.string.ha_timeout) }, 15000)
            fun command(flag: Int, action: String, label: String) {
                if ((player.features and flag) != 0) button(label) {
                    submit(R.string.ha_control, { api.send(player.id, action) }) {
                        status.text = player.name
                    }
                }
            }
            command(1, "media_pause", host.getString(R.string.dlna_pause))
            command(16384, "media_play", host.getString(R.string.dlna_play))
            command(1024, "volume_down", "Vol −")
            command(1024, "volume_up", "Vol +")
        }
    }
}
