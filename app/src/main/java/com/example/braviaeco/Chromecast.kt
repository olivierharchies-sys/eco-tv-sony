package com.example.braviaeco

import android.content.Context
import android.graphics.Color
import android.widget.EditText
import android.widget.TextView

/** Réglages du Chromecast (Google TV) : adresse IP et entrée HDMI de la TV. */
object ChromecastPrefs {
    private fun sp(ctx: Context) = AppPrefs.sp(ctx)

    fun ip(ctx: Context): String = sp(ctx).getString("cc_ip", "") ?: ""
    fun inputUri(ctx: Context): String = sp(ctx).getString("cc_input_uri", "") ?: ""
    fun inputName(ctx: Context): String = sp(ctx).getString("cc_input_name", "") ?: ""

    fun saveIp(ctx: Context, ip: String) {
        sp(ctx).edit().putString("cc_ip", ip.trim()).apply()
    }

    fun saveInput(ctx: Context, uri: String, name: String) {
        sp(ctx).edit().putString("cc_input_uri", uri).putString("cc_input_name", name).apply()
    }
}

/**
 * Chromecast branché sur la TV : piloté en Wi-Fi direct s'il est associé ([AtvRemote]),
 * sinon par la TV qui relaie les touches en HDMI-CEC. Détection automatique de son IP et de son entrée HDMI.
 */
object Chromecast {

    private const val KEY_HOME = 3

    /** Mots qui identifient le Chromecast (nom mDNS ou nom HDMI-CEC affiché par la TV). */
    private val NAMES = listOf("chromecast", "google", "cast")

    @Volatile
    private var detecting = false

    /** Chromecast connu de l'appli (entrée HDMI ou IP trouvée). */
    fun configured(ctx: Context): Boolean = ChromecastPrefs.inputUri(ctx).isNotEmpty() || ChromecastPrefs.ip(ctx).isNotEmpty()

    /** true si le Chromecast est associé en Wi-Fi direct. */
    fun wifi(ctx: Context): Boolean = AtvDevice.CHROMECAST.paired(ctx) && ChromecastPrefs.ip(ctx).isNotEmpty()

    /** Touche envoyée au Chromecast (Wi-Fi direct, sinon relais HDMI-CEC par la TV). */
    fun sendKey(ctx: Context, vararg names: String): Result<Unit> {
        if (wifi(ctx)) {
            val first = names.first()
            val code: Int? =
                if (first.equals(Prefs.deviceHomeKey(ctx), ignoreCase = true)) KEY_HOME else AtvRemote.keyCode(first)
            if (code != null) return AtvRemote.sendKey(ctx, code, AtvDevice.CHROMECAST)
        }
        return BraviaClient.sendIrcc(ctx, *names)
    }

    fun home(ctx: Context): Result<Unit> =
        if (wifi(ctx)) AtvRemote.sendKey(ctx, KEY_HOME, AtvDevice.CHROMECAST) else BraviaClient.sendDeviceHome(ctx)

    fun warmUp(ctx: Context) {
        if (wifi(ctx)) AtvRemote.warmUp(ctx, AtvDevice.CHROMECAST) else BraviaClient.warmUp(ctx)
    }

    /**
     * Ouvre une application sur le Chromecast : TV allumée et sur son entrée HDMI, puis lancement en Wi-Fi.
     * Hors du thread principal.
     */
    fun launch(ctx: Context, pkg: String): Result<Unit> = runCatching {
        if (!wifi(ctx)) error("Chromecast non associé (Réglages > Chromecast)")
        runCatching {
            if (BraviaClient.powerOn(ctx).getOrThrow()) Thread.sleep(6000)
            val uri = ChromecastPrefs.inputUri(ctx)
            if (uri.isNotEmpty()) {
                val name = ChromecastPrefs.inputName(ctx)
                val current = BraviaClient.currentInputUri(ctx).getOrNull()
                if (current == null || !BraviaClient.sameInput(current, uri)) {
                    BraviaClient.setInput(ctx, TvInput(uri, name, "", true)).getOrThrow()
                    Thread.sleep(2500)
                }
                Prefs.saveSource(ctx, name)
            }
        }
        AtvRemote.launch(ctx, pkg, AtvDevice.CHROMECAST).getOrThrow()
    }

    private fun looksLikeCast(text: String): Boolean = NAMES.any { text.contains(it, ignoreCase = true) }

    /** Entrée HDMI de la TV où le Chromecast est branché (nom HDMI-CEC), ou null. Hors thread principal. */
    fun findInput(ctx: Context): TvInput? {
        val decoderUri = ShortcutPrefs.decoderInputUri(ctx)
        return BraviaClient.getInputs(ctx).getOrNull()
            ?.filter { decoderUri.isEmpty() || !BraviaClient.sameInput(it.uri, decoderUri) }
            ?.firstOrNull { looksLikeCast(it.title) || looksLikeCast(it.label) }
    }

    /** IP du Chromecast parmi les appareils Android TV annoncés (hors TV, décodeur, Edenwood). */
    fun findIp(ctx: Context, onResult: (String?) -> Unit) {
        val others = setOf(Prefs.ip(ctx), AtvPrefs.ip(ctx), EdenwoodPrefs.ip(ctx)).filter { it.isNotEmpty() }
        Discovery.findAllAtv(ctx) { list ->
            val candidates = list.filter { it.second !in others }
            val ip = (candidates.firstOrNull { looksLikeCast(it.first) } ?: candidates.singleOrNull())?.second
            onResult(ip)
        }
    }

    /**
     * Détection silencieuse au démarrage : entrée HDMI et IP, seulement si encore inconnues.
     * Appelée hors du thread principal ; une seule à la fois.
     */
    fun autoDetect(ctx: Context) {
        if (detecting) return
        val app = ctx.applicationContext
        val needInput = ChromecastPrefs.inputUri(app).isEmpty()
        val needIp = ChromecastPrefs.ip(app).isEmpty()
        if (!needInput && !needIp) return
        detecting = true
        try {
            if (needInput) findInput(app)?.let { ChromecastPrefs.saveInput(app, it.uri, it.display) }
        } catch (_: Exception) {
        }
        if (needIp && ChromecastPrefs.inputUri(app).isNotEmpty()) {
            // L'IP n'est cherchée que si un Chromecast est réellement branché sur la TV.
            findIp(app) { ip ->
                if (ip != null && ChromecastPrefs.ip(app).isEmpty()) ChromecastPrefs.saveIp(app, ip)
                detecting = false
            }
        } else {
            detecting = false
        }
    }
}

/** Carte « Chromecast » : IP, entrée HDMI (détectées automatiquement) et association Wi-Fi. */
internal class ChromecastCard(act: MainActivity) : SettingsCard(act) {

    private lateinit var ipField: EditText
    private lateinit var state: TextView

    override fun persist() {
        if (!::ipField.isInitialized) return
        ChromecastPrefs.saveIp(act, ipField.text.toString())
    }

    override fun refresh() {
        if (!::state.isInitialized) return
        val input = ChromecastPrefs.inputName(act).ifEmpty { "non trouvée" }
        val link = if (AtvDevice.CHROMECAST.paired(act)) "associé (Wi-Fi)" else "non associé (touches par HDMI-CEC)"
        state.text = "Entrée HDMI : $input\nÉtat : $link"
    }

    override fun add() {
        val card = newCard()
        card.addView(cardText("Chromecast", 17f, Color.WHITE, true))
        card.addView(cardText(
            "Détecté automatiquement. La télécommande le vise dès que la TV affiche son entrée HDMI.",
            12f, Ui.DIM, false
        ))
        ipField = EditText(act)
        ipField.hint = "Adresse IP du Chromecast"
        ipField.setText(ChromecastPrefs.ip(act))
        ipField.setSingleLine(true)
        ipField.inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
        ipField.setTextColor(Color.WHITE)
        ipField.setHintTextColor(Ui.DIM)
        card.addView(ipField, fieldLp())

        state = cardText("", 14f, Color.WHITE, false)
        card.addView(state)
        refresh()

        cardButton(card, "Détecter le Chromecast") { detect() }
        cardButton(card, "Choisir l'entrée HDMI") { pickInput() }
        cardButton(card, "Associer le Chromecast") { act.pairing.pair(AtvDevice.CHROMECAST) }
        cardButton(card, "Dissocier le Chromecast") {
            AtvDevice.CHROMECAST.savePaired(act, false)
            Bg.run { AtvRemote.disconnect(AtvDevice.CHROMECAST) }
            refresh()
        }
        attach(card)
    }

    /** Choix manuel de l'entrée HDMI du Chromecast (nom HDMI-CEC non reconnu). */
    private fun pickInput() {
        tell("Lecture des entrées de la TV…")
        Bg.run {
            val read = BraviaClient.getInputs(act).getOrNull()?.takeIf { it.isNotEmpty() }
            val inputs = read ?: (1..4).map { TvInput("extInput:hdmi?port=$it", "HDMI $it", "", true) }
            act.runOnUiThread {
                if (act.isFinishing) return@runOnUiThread
                val labels = (listOf("Aucune") + inputs.map { it.display }).toTypedArray()
                android.app.AlertDialog.Builder(act, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Entrée HDMI du Chromecast")
                    .setItems(labels) { _, which ->
                        if (which == 0) ChromecastPrefs.saveInput(act, "", "")
                        else inputs[which - 1].let { ChromecastPrefs.saveInput(act, it.uri, it.display) }
                        refresh()
                        tell("Entrée HDMI : ${ChromecastPrefs.inputName(act).ifEmpty { "aucune" }}")
                    }
                    .show()
            }
        }
    }

    private fun detect() {
        act.saveAll()
        tell("Recherche du Chromecast…")
        Bg.run {
            val input = runCatching { Chromecast.findInput(act) }.getOrNull()
            if (input != null) ChromecastPrefs.saveInput(act, input.uri, input.display)
            act.runOnUiThread {
                if (act.isFinishing) return@runOnUiThread
                Chromecast.findIp(act) { ip ->
                    if (act.isFinishing) return@findIp
                    if (ip != null) {
                        ipField.setText(ip)
                        act.saveAll()
                    }
                    refresh()
                    tell(
                        when {
                            ip != null && input != null -> "Chromecast trouvé : $ip · ${input.display}"
                            ip != null -> "Chromecast trouvé : $ip (entrée HDMI non reconnue : TV allumée ?)"
                            input != null -> "Entrée HDMI trouvée : ${input.display} (IP non trouvée : saisis-la)"
                            else -> "Aucun Chromecast trouvé (allumé ? même Wi-Fi ?)"
                        }
                    )
                }
            }
        }
    }
}
