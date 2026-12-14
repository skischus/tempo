package com.cappielloantonio.tempo.dlna

import android.app.Activity
import android.app.AlertDialog
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.cappielloantonio.tempo.R
import java.net.Inet4Address
import java.util.concurrent.Executors
import java.util.function.Supplier

class DlnaDialog(private val activity: Activity) {
    private val scan = Executors.newSingleThreadExecutor()
    private val commands = Executors.newSingleThreadExecutor()
    private val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val status = TextView(activity).apply {
        val pad = (20 * resources.displayMetrics.density).toInt()
        setPadding(pad, pad, pad, pad)
    }
    private val dialog = AlertDialog.Builder(activity).setTitle("DLNA")
        .setView(ScrollView(activity).apply { addView(list) })
        .setNegativeButton(android.R.string.cancel, null).create()
    private var selected: Renderer? = null
    @Volatile private var closed = false
    private var relay: TrackRelay? = null // accessed only on the command executor
    private var started = false

    private fun ui(block: () -> Unit) {
        activity.runOnUiThread { if (!closed) block() }
    }

    fun dismiss() = dialog.dismiss()

    fun show(source: Supplier<String?>, pauseLocal: Runnable) {
        list.addView(status)
        dialog.setOnDismissListener {
            closed = true
            scan.shutdownNow()
            commands.execute {
                relay?.close()
                if (started) runCatching { selected?.send("Stop") }
            }
            commands.shutdown()
        }
        dialog.show()
        val manager = activity.getSystemService(ConnectivityManager::class.java)
        val network = manager?.activeNetwork
        val link = network?.let { manager.getLinkProperties(it) }?.linkAddresses
            ?.firstOrNull { it.address is Inet4Address && it.address.isSiteLocalAddress }
        if (link == null || manager?.getNetworkCapabilities(network)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) {
            status.setText(R.string.dlna_wifi)
            return
        }
        status.setText(R.string.dlna_scan)
        scan.execute {
            runCatching {
                discover(link) { device ->
                    ui {
                        if (selected == null) {
                            status.setText(R.string.dlna_choose)
                            list.addView(Button(activity).apply {
                                text = "${device.name} (${device.address.hostAddress})"
                                setOnClickListener {
                                    val stream = source.get()
                                    if (stream == null) {
                                        status.setText(R.string.dlna_music)
                                    } else {
                                        selected = device
                                        scan.shutdownNow()
                                        list.removeAllViews()
                                        list.addView(status)
                                        status.setText(R.string.dlna_connect)
                                        commands.execute {
                                            runCatching {
                                                val server = TrackRelay(link.address, device.address, stream) {
                                                    ui { status.setText(R.string.dlna_error) }
                                                }
                                                relay = server
                                                server.start()
                                                if (!closed) {
                                                    device.send("SetAVTransportURI", server.url)
                                                    started = true
                                                    if (!closed) device.send("Play")
                                                    ui {
                                                        pauseLocal.run()
                                                        controls(device)
                                                    }
                                                }
                                            }.onFailure {
                                                relay?.close()
                                                ui { status.setText(R.string.dlna_error) }
                                            }
                                        }
                                    }
                                }
                            })
                        }
                    }
                }
            }
            ui { if (selected == null && list.childCount == 1) status.setText(R.string.dlna_empty) }
        }
    }

    private fun controls(device: Renderer) {
        status.text = device.name
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setText(R.string.dlna_stop)
        val toggle = Button(activity)
        var playing = true
        toggle.setText(R.string.dlna_pause)
        toggle.setOnClickListener {
            toggle.isEnabled = false
            commands.execute {
                val ok = runCatching { device.send(if (playing) "Pause" else "Play") }.isSuccess
                ui {
                    if (ok) {
                        playing = !playing
                        toggle.setText(if (playing) R.string.dlna_pause else R.string.dlna_play)
                        status.text = device.name
                    } else status.setText(R.string.dlna_error)
                    toggle.isEnabled = true
                }
            }
        }
        list.addView(toggle)
    }
}
