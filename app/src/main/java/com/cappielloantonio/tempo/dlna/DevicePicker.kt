package com.cappielloantonio.tempo.dlna

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.*
import android.widget.*
import com.cappielloantonio.tempo.R
import java.util.concurrent.Executors

internal class DevicePicker(private val host: Activity, private val active: Output?,
                            private val phone: () -> Unit, private val choose: (Output) -> Unit,
                            private val renamed: () -> Unit) {
    private val dialog = Dialog(host, android.R.style.Theme_Material_NoActionBar)
    private val context = dialog.context
    private val credentials = HomeCredentials(host)
    private val remembered = host.getSharedPreferences("cast_devices", Context.MODE_PRIVATE)
    private val aliases = host.getSharedPreferences("cast_names", Context.MODE_PRIVATE)
    private val list = column()
    private val status = label("", 13)
    private val online = linkedMapOf<String, Output>()
    private val work = Executors.newFixedThreadPool(3)
    private var revision = 0
    private var child: AlertDialog? = null
    private var waiting = 0
    private var problem = ""
    private val orange = 0xffff9d00.toInt()
    private val grey = 0xffbdbdbd.toInt()
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    private fun string(id: Int) = host.getString(id)
    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun label(value: String, size: Int) = TextView(context).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(Color.WHITE)
    }
    private fun icon(image: Int, description: String, action: () -> Unit) = ImageButton(context).apply {
        setImageResource(image)
        setColorFilter(Color.WHITE)
        contentDescription = description
        setBackgroundResource(android.R.drawable.list_selector_background)
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        setOnClickListener { action() }
    }

    fun show() {
        val content = column().apply {
            setBackgroundColor(Color.BLACK)
            setOnApplyWindowInsetsListener { view, insets ->
                view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                insets
            }
        }
        val header = row().apply {
            setBackgroundColor(0xff212121.toInt())
            addView(icon(R.drawable.ic_arrow_back, string(R.string.route_back)) { dismiss() })
            addView(label(string(R.string.route_title), 20), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            val more = icon(R.drawable.ic_more_vert, string(R.string.route_options)) {}
            more.setOnClickListener {
                PopupMenu(context, more).apply {
                    menu.add("Home Assistant").setOnMenuItemClickListener { configure(); true }
                    menu.add(string(R.string.route_refresh)).setOnMenuItemClickListener { refresh(); true }
                    show()
                }
            }
            addView(more)
        }
        content.addView(header, MATCH_PARENT, dp(56))
        list.setPadding(dp(16), dp(16), dp(16), dp(8))
        content.addView(ScrollView(context).apply { addView(list) },
            LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        status.setTextColor(grey)
        status.setPadding(dp(20), 0, dp(20), 0)
        content.addView(status)
        content.addView(row().apply {
            setPadding(dp(16), dp(4), dp(16), dp(12))
            addView(Button(context).apply {
                setText(R.string.route_refresh)
                setOnClickListener { refresh() }
            })
            addView(Button(context).apply {
                text = "Home Assistant"
                setAllCaps(false)
                setOnClickListener { configure() }
            })
        })
        dialog.setContentView(content)
        dialog.setOnDismissListener {
            revision++
            child?.dismiss()
            work.shutdownNow()
        }
        dialog.show()
        refresh()
    }

    fun dismiss() = dialog.dismiss()

    private fun draw() {
        list.removeAllViews()
        device(null, "local", string(R.string.route_phone), "", true)
        val devices = online.toMutableMap()
        if (active != null) devices.putIfAbsent(active.key, active)
        devices.values.sortedBy { it.name.lowercase() }.forEach {
            device(it, it.key, it.name, it.detail, true)
        }
        remembered.all.forEach { (key, name) ->
            if (!devices.containsKey(key)) device(null, key, name.toString(),
                string(if (waiting > 0) R.string.route_search else R.string.route_offline), false)
        }
        status.text = when {
            waiting > 0 -> string(R.string.route_search)
            problem.isNotEmpty() -> problem
            devices.isEmpty() -> string(R.string.route_empty)
            else -> ""
        }
    }

    private fun device(output: Output?, key: String, title: String, info: String, available: Boolean) {
        val selected = (active?.key ?: "local") == key
        val name = aliases.getString(key, null) ?: title
        val line = row().apply {
            minimumHeight = dp(80)
            setBackgroundColor(if (selected) 0xff212121.toInt() else 0xff303030.toInt())
            setPadding(dp(12), dp(6), dp(4), dp(6))
        }
        val image = when {
            key == "local" -> R.drawable.route_phone
            !available -> R.drawable.route_offline
            output?.renderer != null -> R.drawable.route_radio
            else -> R.drawable.route_speaker
        }
        line.addView(ImageView(context).apply {
            setImageResource(image)
            setColorFilter(if (selected) orange else grey)
        }, dp(42), dp(42))
        line.addView(column().apply {
            setPadding(dp(18), 0, 0, 0)
            addView(label(name, 19).apply {
                setTextColor(if (selected) orange else Color.WHITE)
                setSingleLine()
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            if (info.isNotBlank()) addView(label(info, 14).apply {
                setTextColor(if (selected) orange else grey)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        line.addView(icon(R.drawable.ic_settings, string(R.string.route_options) + " " + name) {
            val value = EditText(context).apply { setText(name); selectAll() }
            val controls = column().apply {
                setPadding(dp(20), 0, dp(20), 0)
                addView(value)
            }
            if (output?.player != null && output.supports(1024)) {
                val volume = row()
                volume.addView(label(string(R.string.route_volume), 15),
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                for ((caption, command) in listOf("−" to "volume_down", "+" to "volume_up")) {
                    volume.addView(Button(context).apply {
                        text = caption
                        contentDescription = string(R.string.route_volume) + " " + caption
                        setOnClickListener {
                            isEnabled = false
                            work.execute {
                                val ok = runCatching { output.api!!.send(output.player.id, command) }.isSuccess
                                host.runOnUiThread {
                                    isEnabled = true
                                    if (!ok && dialog.isShowing) Toast.makeText(host,
                                        R.string.ha_control, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }, dp(56), dp(48))
                }
                controls.addView(volume)
            }
            child = AlertDialog.Builder(context).setTitle(R.string.route_rename)
                .setView(ScrollView(context).apply { addView(controls) })
                .setMessage(listOf(title, info, output?.player?.id ?: output?.renderer?.address?.hostAddress)
                    .filterNot { it.isNullOrBlank() }.joinToString("\n"))
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val alias = value.text.toString().trim().take(50)
                    aliases.edit().putString(key, alias.ifBlank { null }).apply()
                    renamed()
                    draw()
                }.setNegativeButton(android.R.string.cancel, null).show()
        }.apply { setColorFilter(if (selected) orange else grey) })
        if (!available && waiting == 0) line.addView(icon(R.drawable.ic_close, string(R.string.route_remove)) {
            remembered.edit().remove(key).apply()
            aliases.edit().remove(key).apply()
            draw()
        })
        if (available) line.setOnClickListener {
            dismiss()
            if (output == null) phone() else if (!selected) choose(output)
        }
        list.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = dp(4)
        })
    }

    private fun refresh() {
        val token = ++revision
        val link = host.wifiLink()
        val address = credentials.address
        online.clear()
        waiting = 0
        problem = ""
        if (link == null) {
            problem = string(R.string.dlna_wifi)
            draw()
            return
        }
        fun ui(block: () -> Unit) {
            host.runOnUiThread { if (token == revision && dialog.isShowing) block() }
        }
        fun found(device: Output) = ui {
            online[device.key] = device
            remembered.edit().putString(device.key, device.name).apply()
            draw()
        }
        fun scan(error: Int, request: () -> Unit) {
            waiting++
            work.execute {
                val failure = runCatching(request).exceptionOrNull()
                ui {
                    waiting--
                    if (failure != null) problem = string(if (failure is SecurityException)
                        R.string.ha_auth else error)
                    draw()
                }
            }
        }
        scan(R.string.dlna_error) {
            discover(link) { d ->
                found(Output("dlna:${d.control}", d.name.ifBlank { d.address.hostAddress.orEmpty() },
                    d.model.ifBlank { "DLNA · ${d.address.hostAddress}" }, renderer = d))
            }
        }
        if (address.isNotBlank()) scan(R.string.ha_error) {
            val api = HomeApi(address, credentials.read(address))
            val items = api.players()
            if (items.isEmpty()) ui { problem = string(R.string.ha_empty) }
            items.forEach { p ->
                found(Output("ha:$address/${p.id}", p.name, "Home Assistant · ${p.id.removePrefix("media_player.")}",
                    api = api, player = p))
            }
        }
        draw()
    }

    private fun configure() {
        val url = EditText(context).apply {
            setHint(R.string.ha_address)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(credentials.address)
        }
        val secret = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled = false
            setHint(if (credentials.address.isEmpty()) R.string.ha_token else R.string.ha_saved)
        }
        val hint = label(string(R.string.ha_hint), 14)
        val form = column().apply {
            setPadding(dp(20), 0, dp(20), 0)
            addView(url)
            addView(secret)
            addView(Button(context).apply {
                setText(R.string.route_paste_token)
                setAllCaps(false)
                setOnClickListener {
                    val clipboard = host.getSystemService(android.content.ClipboardManager::class.java)
                    val clip = clipboard?.primaryClip
                    val text = if (clip != null && clip.itemCount > 0) {
                        clip.getItemAt(0).text?.toString()?.trim().orEmpty()
                    } else ""
                    if (text.isNotEmpty() && text.none { it.isWhitespace() }) {
                        secret.setText(text)
                        secret.setSelection(text.length)
                        hint.setText(R.string.ha_hint)
                    } else hint.setText(R.string.ha_missing)
                }
            })
            addView(hint)
        }
        val settings = AlertDialog.Builder(context).setTitle("Home Assistant")
            .setView(ScrollView(context).apply { addView(form) })
            .setPositiveButton(R.string.ha_connect, null)
            .setNeutralButton(R.string.ha_forget, null)
            .setNegativeButton(android.R.string.cancel, null).show()
        child = settings
        val connect = settings.getButton(AlertDialog.BUTTON_POSITIVE)
        val forget = settings.getButton(AlertDialog.BUTTON_NEUTRAL)
        forget.setOnClickListener {
            if (active?.player != null) {
                hint.setText(R.string.route_stop_first)
                return@setOnClickListener
            }
            runCatching { credentials.forget() }.onFailure {
                hint.setText(R.string.ha_storage)
                return@setOnClickListener
            }
            remembered.all.keys.filter { it.startsWith("ha:") }.forEach {
                remembered.edit().remove(it).apply()
                aliases.edit().remove(it).apply()
            }
            settings.dismiss()
            refresh()
        }
        connect.setOnClickListener {
            val address = url.text.toString().trim().trimEnd('/')
            val entered = secret.text.toString().trim()
            if (entered.isEmpty() && (address.isEmpty() || address != credentials.address)) {
                hint.setText(R.string.ha_missing)
                return@setOnClickListener
            }
            hint.setText(R.string.dlna_connect)
            connect.isEnabled = false
            forget.isEnabled = false
            work.execute {
                var error = R.string.ha_error
                val result = runCatching {
                    val token = entered.ifEmpty { credentials.read(address) }
                    HomeApi(address, token).players()
                    token
                }
                host.runOnUiThread {
                    if (dialog.isShowing && settings.isShowing) {
                        connect.isEnabled = true
                        forget.isEnabled = true
                        runCatching {
                            val value = result.getOrThrow()
                            error = R.string.ha_storage
                            if (entered.isNotEmpty()) credentials.save(address, value)
                        }.onSuccess {
                            settings.dismiss()
                            refresh()
                        }.onFailure {
                            hint.setText(if (it is SecurityException) R.string.ha_auth else error)
                        }
                    }
                }
            }
        }
    }
}
