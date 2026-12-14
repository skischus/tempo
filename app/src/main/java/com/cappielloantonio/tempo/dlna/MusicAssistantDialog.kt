package com.cappielloantonio.tempo.dlna

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.widget.*
import com.cappielloantonio.tempo.R
import java.util.concurrent.Executors
import java.util.function.Supplier

class MusicAssistantDialog(private val host: Activity) {
    companion object {
        private var sessionToken = ""
        private var sessionAddress = ""
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val prefs = host.getSharedPreferences("music_assistant", 0)
    private val panel = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
        val pad = (16 * resources.displayMetrics.density).toInt()
        setPadding(pad, pad, pad, pad)
    }
    private val dialog = AlertDialog.Builder(host).setTitle("Music Assistant")
        .setView(ScrollView(host).apply { addView(panel) })
        .setNegativeButton(R.string.ma_close, null).create()
    private val status = TextView(host)
    private var api: MusicAssistant? = null
    private var busy = false

    fun dismiss() = dialog.dismiss()

    private fun button(label: String, click: () -> Unit) {
        panel.addView(Button(host).apply {
            text = label
            setOnClickListener { if (!busy) click() }
        })
    }

    private fun <T> runCommand(task: () -> T, success: (T) -> Unit) {
        busy = true
        status.setText(R.string.ma_wait)
        worker.execute {
            val result = runCatching(task)
            host.runOnUiThread {
                if (dialog.isShowing) {
                    busy = false
                    status.setText(when (result.exceptionOrNull()) {
                        null -> R.string.ma_done
                        is SecurityException -> R.string.ma_auth
                        else -> R.string.ma_failed
                    })
                    result.onSuccess(success)
                }
            }
        }
    }

    fun show(queue: Supplier<List<String>>, pauseLocal: Runnable) {
        val url = EditText(host).apply {
            setHint(R.string.ma_url)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(prefs.getString("url", ""))
        }
        val secret = EditText(host).apply {
            setHint(R.string.ma_token)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled = false
            if (url.text.toString() == sessionAddress) setText(sessionToken)
        }
        url.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { secret.text.clear() }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        panel.addView(status)
        panel.addView(url)
        panel.addView(secret)
        panel.addView(TextView(host).apply { setText(R.string.ma_warn) })
        button(host.getString(R.string.ma_connect)) {
            val address = url.text.toString().trim()
            val token = secret.text.toString().trim()
            val client = runCatching { MusicAssistant(address, token) }.getOrNull()
            if (client == null) {
                status.setText(R.string.ma_failed)
            } else {
                api = client
                runCommand({ client.targets(true) to client.targets(false) }) { (sources, players) ->
                    if (sources.isEmpty() || players.isEmpty()) {
                        status.setText(R.string.ma_none)
                    } else {
                        prefs.edit().putString("url", address).apply()
                        sessionAddress = address
                        sessionToken = token
                        controls(client, sources, players, queue, pauseLocal)
                    }
                }
            }
        }
        button(host.getString(R.string.ma_forget)) {
            sessionToken = ""
            secret.text.clear()
        }
        dialog.setOnDismissListener {
            worker.shutdownNow()
            api?.cancel()
            api = null
            panel.removeAllViews()
        }
        dialog.show()
    }

    private fun controls(client: MusicAssistant, sources: List<Target>, players: List<Target>,
                         queue: Supplier<List<String>>, pauseLocal: Runnable) {
        panel.removeAllViews()
        status.setText(R.string.ma_pick)
        panel.addView(status)
        fun picker(items: List<Target>) = Spinner(host).apply {
            adapter = ArrayAdapter(host, android.R.layout.simple_spinner_dropdown_item, items)
            panel.addView(this)
        }
        val source = picker(sources)
        val player = picker(players)
        fun send(all: Boolean) {
            val tracks = queue.get()
            val ids = if (all) tracks else tracks.take(1)
            if (ids.isEmpty() || ids.any { it.isBlank() }) {
                status.setText(R.string.ma_music)
                return
            }
            val provider = (source.selectedItem as Target).id
            val target = (player.selectedItem as Target).id
            runCommand({ client.play(target, provider, ids) }) { pauseLocal.run() }
        }
        button(host.getString(R.string.ma_track)) { send(false) }
        button(host.getString(R.string.ma_queue)) { send(true) }
        mapOf("play_pause" to host.getString(R.string.ma_toggle),
              "previous" to host.getString(R.string.ma_prev),
              "next" to host.getString(R.string.ma_next),
              "volume_down" to "Vol −", "volume_up" to "Vol +",
              "stop" to host.getString(R.string.dlna_stop)).forEach { (action, label) ->
            button(label) {
                val target = (player.selectedItem as Target).id
                runCommand({ client.control(target, action) }) {}
            }
        }
    }
}
