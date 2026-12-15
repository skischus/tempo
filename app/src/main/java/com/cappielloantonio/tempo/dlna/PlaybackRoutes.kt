package com.cappielloantonio.tempo.dlna

import android.app.Activity
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.NetworkCapabilities
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import com.cappielloantonio.tempo.R
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.function.Supplier

internal data class Output(
    val key: String, val name: String, val detail: String,
    val renderer: Renderer? = null, val api: HomeApi? = null, val player: HomePlayer? = null
) {
    fun supports(flag: Int) = player == null || (player.features and flag) != 0

    fun send(dlna: String, ha: String) {
        renderer?.send(dlna) ?: api!!.send(player!!.id, ha)
    }
}

internal fun Activity.wifiLink(): LinkAddress? {
    val cm = getSystemService(ConnectivityManager::class.java) ?: return null
    val net = cm.activeNetwork ?: return null
    if (cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) return null
    return cm.getLinkProperties(net)?.linkAddresses?.firstOrNull {
        it.address is Inet4Address && it.address.isSiteLocalAddress
    }
}

private fun LinkAddress.containsPeer(peer: InetAddress): Boolean {
    if (peer !is Inet4Address || !peer.isSiteLocalAddress) return false
    val a = address.address
    val b = peer.address
    return (0 until prefixLength).all {
        ((a[it / 8].toInt() xor b[it / 8].toInt()) and (128 shr (it % 8))) == 0
    }
}

/** The player screen owns the stream. Closing the list only stops discovery. */
class PlaybackRoutes(private val host: Activity, private val root: View,
                     private val source: Supplier<String?>, private val pause: Runnable,
                     private val resume: Runnable, private val duration: java.util.function.LongSupplier) {
    private val names = host.getSharedPreferences("cast_names", android.content.Context.MODE_PRIVATE)
    private val worker = Executors.newSingleThreadExecutor()
    private val bar = root.findViewById<TextView>(R.id.output_name)
    private val toggle = root.findViewById<ImageButton>(R.id.remote_toggle)
    private val remote = root.findViewById<View>(R.id.remote_controls)
    private val timeline = root.findViewById<View>(R.id.remote_timeline)
    private val elapsed = root.findViewById<TextView>(R.id.remote_elapsed)
    private val length = root.findViewById<TextView>(R.id.remote_length)
    private val progress = root.findViewById<android.widget.ProgressBar>(R.id.remote_progress)
    private var offset = 0L
    private var since = 0L
    private fun now() = android.os.SystemClock.elapsedRealtime()
    private fun time(ms: Long) = android.text.format.DateUtils.formatElapsedTime(ms / 1000)
    // An estimate from the first audio request. UPnP and ESPHome do not both report a clock.
    private val tick = object : Runnable {
        override fun run() {
            if (selected == null) return
            val total = duration.asLong
            val position = offset + if (ready && !paused) now() - since else 0L
            val shown = if (total > 0) position.coerceAtMost(total) else position
            elapsed.text = time(shown)
            length.text = if (total > 0) time(total) else "–:––"
            progress.progress = if (total > 0) (shown * 1000 / total).toInt() else 0
            if (ready && !paused && (total <= 0 || shown < total)) bar.postDelayed(this, 500)
        }
    }
    private var picker: DevicePicker? = null
    private var selected: Output? = null
    private var paused = false
    private var ready = false
    @Volatile private var generation = 0
    // Access only from the serial command worker.
    private var session: Pair<Output, TrackRelay>? = null

    init {
        bar.setOnClickListener { show() }
        root.findViewById<View>(R.id.player_dlna).setOnClickListener { show() }
        root.findViewById<View>(R.id.remote_stop).setOnClickListener { local(false) }
        toggle.setOnClickListener {
            val target = selected ?: return@setOnClickListener
            val ticket = generation
            val play = paused
            toggle.isEnabled = false
            worker.execute {
                val ok = runCatching {
                    if (play) target.send("Play", "media_play") else target.send("Pause", "media_pause")
                }.isSuccess
                ui(ticket) {
                    if (ok) {
                        if (play) since = now() else offset += now() - since
                        paused = !play
                    } else toast(R.string.ha_control)
                    render()
                }
            }
        }
        render()
    }

    private fun show() {
        picker?.dismiss()
        picker = DevicePicker(host, selected, { local(true) }, ::start, ::render).also { it.show() }
    }

    private fun toast(id: Int) = Toast.makeText(host, id, Toast.LENGTH_LONG).show()
    private fun ui(ticket: Int, task: () -> Unit) {
        host.runOnUiThread { if (ticket == generation) task() }
    }

    private fun render() {
        val target = selected
        val name = target?.let { names.getString(it.key, it.name) }
        bar.text = when {
            target == null -> host.getString(R.string.route_here)
            !ready -> host.getString(R.string.route_connecting, name)
            else -> host.getString(R.string.route_on, name)
        }
        bar.setTextColor(if (target == null) 0xffcccccc.toInt() else 0xffff9d00.toInt())
        bar.compoundDrawablesRelative.forEach { it?.mutate()?.setTint(bar.currentTextColor) }
        remote.visibility = if (target == null) View.GONE else View.VISIBLE
        root.findViewById<View>(R.id.remote_stop).visibility = remote.visibility
        root.findViewById<View>(androidx.media3.ui.R.id.exo_play_pause).visibility =
            if (target == null) View.VISIBLE else View.INVISIBLE
        timeline.visibility = remote.visibility
        val localVisibility = if (target == null) View.VISIBLE else View.INVISIBLE
        root.findViewById<View>(androidx.media3.ui.R.id.exo_progress).visibility = localVisibility
        root.findViewById<View>(R.id.exo_position).visibility = localVisibility
        root.findViewById<View>(R.id.exo_duration).visibility = localVisibility
        bar.removeCallbacks(tick)
        if (target != null) tick.run()
        remote.keepScreenOn = target != null
        toggle.isEnabled = ready && target != null && target.supports(1) && target.supports(16384)
        toggle.alpha = if (toggle.isEnabled) 1f else .35f
        toggle.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
        toggle.contentDescription = host.getString(if (paused) R.string.dlna_play else R.string.dlna_pause)
    }

    private fun stopSession() {
        val (output, server) = session ?: return
        session = null
        server.close()
        if (output.supports(4096)) runCatching { output.send("Stop", "media_stop") }
    }

    private fun local(play: Boolean) {
        generation++
        selected = null
        render()
        worker.execute { stopSession() }
        if (play) resume.run()
    }

    fun onTrackChanged() {
        val output = selected ?: return
        if (source.get() == null) local(false) else start(output)
    }

    fun onLocalPlayback() {
        if (selected != null) local(false)
    }

    private fun start(output: Output) {
        val stream = source.get() ?: return toast(R.string.dlna_music)
        val link = host.wifiLink() ?: return toast(R.string.dlna_wifi)
        val ticket = ++generation
        offset = 0L
        selected = output
        ready = false
        paused = false
        render()
        fun fail(reason: Int) = ui(ticket) {
            local(false)
            toast(reason)
        }
        worker.execute {
            stopSession()
            if (generation != ticket) return@execute
            try {
                val dlna = output.renderer
                val relay = TrackRelay(link.address, { peer ->
                    if (dlna != null) peer == dlna.address else link.containsPeer(peer)
                }, stream, {
                    ui(ticket) {
                        since = now()
                        ready = true
                        pause.run()
                        render()
                    }
                }, { fail(R.string.ha_stream) })
                session = output to relay
                relay.start()
                if (dlna != null) {
                    dlna.send("SetAVTransportURI", relay.url)
                    if (ticket == generation) dlna.send("Play")
                } else output.api!!.send(output.player!!.id, "play_media", relay.url)
                ui(ticket) {
                    bar.postDelayed({
                        if (ticket == generation && !ready) fail(R.string.ha_timeout)
                    }, 20000)
                }
            } catch (_: Exception) { fail(R.string.ha_control) }
        }
    }

    fun close() {
        picker?.dismiss()
        local(false)
        worker.shutdown()
    }
}
