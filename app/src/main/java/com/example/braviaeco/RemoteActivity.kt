package com.example.braviaeco

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Télécommande sur un seul écran (sans défilement) :
 * marche/arrêt, choix TV / décodeur et source, croix directionnelle ou pavé tactile,
 * retour/accueil/options, volume et chaînes, lecture, puis clavier, chiffres, scènes.
 */
class RemoteActivity : Activity() {

    private lateinit var actions: TvActions
    private lateinit var shortcuts: AppShortcuts
    private lateinit var power: PowerButton
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var scenes: SceneUi
    private lateinit var segTv: TextView
    private lateinit var segDecoder: TextView
    private var segCast: TextView? = null
    private lateinit var dpadView: DpadView
    private lateinit var touchpad: View
    private var brightness: BrightnessControl? = null
    private var volLabel: TextView? = null
    private var muteBtn: ImageView? = null
    private var chLabel: TextView? = null
    private val infoWorker = Executors.newSingleThreadExecutor()
    private val infoHandler = Handler(Looper.getMainLooper())
    private val infoTask = Runnable { loadInfo() }

    /** Design appliqué à la construction des vues ; s'il change (réglages), l'écran est reconstruit. */
    private var design = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        design = Ui.useRemoteDesign(this, false)
        window.statusBarColor = Ui.BG
        window.navigationBarColor = Ui.BG

        actions = TvActions(this)
        actions.onStateChanged = { renderState() }
        shortcuts = AppShortcuts(this, actions)
        scenes = SceneUi(this, actions)

        // Bascule automatique : si la pièce détectée (point d'accès du mesh) a changé, on suit la TV de cette pièce.
        RoomSwitch.pick(this)?.let { Prefs.saveRemoteDevice(this, it) }

        // Dernière télécommande utilisée : la Edenwood (bleue) reprend la main (widgets et icône arrivent ici).
        if (Prefs.remoteDevice(this) == Prefs.DEVICE_EDENWOOD) {
            startActivity(Intent(this, EdenwoodRemoteActivity::class.java))
            finish()
            return
        }

        // Télécommande « Zen » choisie : on lui passe la main (widgets et icône arrivent ici).
        if (Prefs.remoteStyle(this) == Prefs.STYLE_ZEN) {
            startActivity(Intent(this, Remote2Activity::class.java))
            finish()
            return
        }

        // Télécommande « Perso » (boutons déplaçables) choisie.
        if (Prefs.remoteStyle(this) == Prefs.STYLE_CUSTOM) {
            startActivity(Intent(this, CustomRemoteActivity::class.java))
            finish()
            return
        }

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Ui.BG)
        root.setPadding(dp(16), dp(10), dp(16), dp(14))

        // --- Barre du haut : marche/arrêt, état, réglages
        root.addView(buildTopBar(), LinearLayout.LayoutParams(MATCH, dp(56)))

        // --- Appareil visé (TV ou décodeur) et bouton Source
        val source = labeled(R.drawable.ic_input, "Source") { actions.showSourcePicker() }
        val targetRow = LinearLayout(this)
        targetRow.orientation = LinearLayout.HORIZONTAL
        val switchLp = LinearLayout.LayoutParams(0, MATCH, 2f)
        switchLp.rightMargin = dp(8)
        targetRow.addView(buildTargetSwitch(), switchLp)
        targetRow.addView(source, LinearLayout.LayoutParams(0, MATCH, 1f))
        val sourceLp = LinearLayout.LayoutParams(MATCH, dp(52))
        sourceLp.topMargin = dp(10)
        root.addView(targetRow, sourceLp)

        // --- Croix directionnelle (prend toute la place restante), avec deux boutons ronds
        //     en haut : à gauche l'économie d'énergie (Haut / Bas), à droite le streaming de la TV.
        //     Au choix : croix classique ou pavé tactile (bouton « Tactile »).
        dpadView = DpadView(
            this,
            onKey = { key, repeat -> actions.key(key, repeat = repeat) },
            onHold = { key, start -> actions.hold(key, start) }
        )
        touchpad = TouchpadView(this) { key, repeat -> actions.key(key, repeat = repeat) }
        val padBox = FrameLayout(this)
        padBox.addView(dpadView, FrameLayout.LayoutParams(MATCH, MATCH))
        padBox.addView(touchpad, FrameLayout.LayoutParams(MATCH, MATCH))
        applyPadMode()
        val decoderBtn = RoundButton.create(
            this, R.drawable.ic_eco, "Économie d'énergie : Haut / Bas",
            onClick = { actions.toggleEco() },
            onLongClick = { shortcuts.showDecoderApps() }
        )
        val tvAppsBtn = RoundButton.create(
            this, R.drawable.ic_apps, "Applications de l'appareil visé",
            // Applications de l'appareil visé (TV ou décodeur) ; appui long : liste personnalisée / gestion.
            onClick = { shortcuts.showAppsForTarget() },
            onLongClick = { shortcuts.manageAppsForTarget() }
        )
        // En bas : à gauche les actions rapides (écran éteint, minuteur), à droite l'image (profils mémorisés).
        val quickMenu = QuickMenu(this)
        val pictureMenu = PictureMenu(this)
        val quickBtn = RoundButton.create(
            this, R.drawable.ic_timer, "Actions rapides : écran éteint, minuteur",
            onClick = { quickMenu.show() },
            onLongClick = { quickMenu.show() }
        )
        val pictureBtn = RoundButton.create(
            this, R.drawable.ic_tune, "Image : profils mémorisés (appui long : menu)",
            onClick = { pictureMenu.onTap() },
            onLongClick = { pictureMenu.onLongPress() }
        )
        val dpadArea = DpadArea(this, padBox, decoderBtn, tvAppsBtn, dp(50), quickBtn, pictureBtn)
        val dpadLp = LinearLayout.LayoutParams(MATCH, 0, 1f)
        dpadLp.topMargin = dp(10)
        dpadLp.bottomMargin = dp(10)
        root.addView(dpadArea, dpadLp)

        // --- Retour / Home (appareil visé) / Options
        root.addView(
            row(
                dp(60),
                captioned(R.drawable.ic_back, "Retour") { actions.key("Return", "Back") },
                captioned(R.drawable.ic_home, "Home") {
                    // Accueil de l'appareil visé par le sélecteur TV / Décodeur.
                    if (Prefs.target(this) == Target.DECODER) actions.deviceHome() else actions.tvHome()
                },
                captioned(R.drawable.ic_more, "Options") { actions.key("Options") }
            )
        )

        // --- Volume / muet / chaînes
        val volumeRow = row(
            dp(104),
            rocker("VOL", { r -> actions.key("VolumeUp", repeat = r); refreshInfo(350) },
                { r -> actions.key("VolumeDown", repeat = r); refreshInfo(350) }).also { volLabel = it.getChildAt(1) as TextView },
            brightnessRocker(),
            rocker("CH", { r -> actions.key("ChannelUp", repeat = r); refreshInfo(1200) },
                { r -> actions.key("ChannelDown", repeat = r); refreshInfo(1200) }).also { chLabel = it.getChildAt(1) as TextView }
        )
        (volumeRow.layoutParams as LinearLayout.LayoutParams).topMargin = dp(6)
        root.addView(volumeRow)

        // --- Lecture
        root.addView(mediaBar(), LinearLayout.LayoutParams(MATCH, dp(48)).also { it.topMargin = dp(10) })

        // --- Clavier et pavé numérique
        val bottom = row(
            dp(48),
            labeled(R.drawable.ic_keyboard, "Clavier") { actions.showKeyboard() },
            labeled(R.drawable.ic_dialpad, "Chiffres") { actions.showNumpad() },
            // Pavé tactile : désormais dans « Plus ».
            // Appui long : recherche vocale dans StreOli.
            labeled(R.drawable.ic_play, "StreOli", { Voice.start(this, Voice.STREOLI) }) { actions.openStreOli() }
        )
        (bottom.layoutParams as LinearLayout.LayoutParams).topMargin = dp(6)
        root.addView(bottom)

        // --- Web et toutes les autres commandes
        val extra = row(
            dp(48),
            labeled(R.drawable.ic_language, "Web") { actions.openWeb() },
            // Scènes : toujours accessibles via « Plus ».
            // Appui long : dicter le texte à la TV.
            labeled(R.drawable.ic_search, "Coller", { Voice.start(this, Voice.TV) }) { actions.pasteClipboard() },
            labeled(R.drawable.ic_apps, "Plus") { actions.openMore() }
        )
        (extra.layoutParams as LinearLayout.LayoutParams).topMargin = dp(6)
        root.addView(extra)

        setContentView(root)
        renderState()
    }

    override fun onPause() {
        RoomSwitch.stop(this)
        if (::actions.isInitialized) actions.stopSourceWatch()
        // Les autres écrans (réglages…) gardent la palette classique.
        Ui.useBlueTheme(false)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (RemoteDesign.current(this) != design) {
            recreate()
            return
        }
        Ui.useRemoteDesign(this, false)
        applyPadMode() // le choix tactile peut avoir changé dans « Plus »
        if (RoomSwitch.pick(this) == Prefs.DEVICE_EDENWOOD) {
            Prefs.saveRemoteDevice(this, Prefs.DEVICE_EDENWOOD)
            startActivity(Intent(this, EdenwoodRemoteActivity::class.java))
            finish()
            return
        }
        RoomSwitch.follow(this) {
            if (it == Prefs.DEVICE_EDENWOOD) {
                Prefs.saveRemoteDevice(this, Prefs.DEVICE_EDENWOOD)
                startActivity(Intent(this, EdenwoodRemoteActivity::class.java))
                finish()
            }
        }
        renderState()
        actions.refreshPower()
        actions.startSourceWatch()
        refreshInfo(0)
        paintMute()
        if (CallPause.enabled(this)) CallPause.apply(this)
        if (KeepAwake.enabled(this)) KeepAwake.apply(this)
    }

    /** Muet vert = pause automatique pendant les appels activée. */
    private fun paintMute() {
        val on = CallPause.enabled(this)
        muteBtn?.setColorFilter(if (on) Ui.ACCENT else Ui.DIM)
        muteBtn?.contentDescription = if (on) "Muet (pause auto des appels activée)" else "Muet"
    }

    /** Relit volume et chaîne sur la TV (regroupe les appuis rapprochés). */
    private fun refreshInfo(delayMs: Long) {
        infoHandler.removeCallbacks(infoTask)
        infoHandler.postDelayed(infoTask, delayMs)
    }

    private fun loadInfo() {
        try {
            infoWorker.execute {
                val vol = BraviaClient.getVolume(this).getOrNull()?.first
                val content = BraviaClient.currentContent(this).getOrNull()
                // Le numéro lu est celui du tuner de la TV : sans objet quand le décodeur est visé.
                val ch = content?.number?.takeIf { it.isNotEmpty() && Prefs.target(this) == Target.TV }
                // Chaîne du tuner : gardée dans l'historique pour la reprendre plus tard.
                if (content != null && content.uri.startsWith("tv:", ignoreCase = true)) {
                    val name = listOf(ch.orEmpty(), content.title).filter { it.isNotEmpty() }.joinToString(" ")
                    val label = listOf(name, content.program).filter { it.isNotEmpty() }.joinToString(" — ")
                    History.add(this, HistoryEntry("content", label.ifEmpty { content.uri }, content.uri))
                }
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    if (vol != null) volLabel?.text = "VOL $vol"
                    chLabel?.text = if (ch != null) "CH $ch" else "CH"
                }
            }
        } catch (e: RejectedExecutionException) {
            // activité fermée
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (!Voice.handle(this, actions, requestCode, resultCode, data)) {
            super.onActivityResult(requestCode, resultCode, data)
        }
    }

    override fun onDestroy() {
        infoHandler.removeCallbacks(infoTask)
        infoWorker.shutdownNow()
        brightness?.close()
        super.onDestroy()
        actions.close()
        shortcuts.close()
    }

    // ------------------------------------------------------------------ touches volume du téléphone

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        val key = when (keyCode) {
            android.view.KeyEvent.KEYCODE_VOLUME_UP -> "VolumeUp"
            android.view.KeyEvent.KEYCODE_VOLUME_DOWN -> "VolumeDown"
            else -> return super.onKeyDown(keyCode, event)
        }
        actions.sendKey(key, skipIfBusy = event.repeatCount > 0)
        return true
    }

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN
        ) return true
        return super.onKeyUp(keyCode, event)
    }

    // ------------------------------------------------------------------ état affiché

    private fun renderState() {
        val on = Prefs.lastPower(this)
        power.on = on
        val target = Prefs.target(this)
        if (::dpadView.isInitialized) dpadView.badge = Prefs.targetLabel(target).uppercase()
        paintSegment(segTv, target == Target.TV)
        paintSegment(segDecoder, target == Target.DECODER)
        segCast?.let { paintSegment(it, target == Target.CHROMECAST) }
        val state = when (on) {
            true -> "Allumée"
            false -> "En veille"
            null -> "État inconnu"
        }
        val source = Prefs.lastSource(this)
        if (target == Target.DECODER) {
            // Titre et état suivent l'appareil visé.
            title.text = "Décodeur"
            title.setTextColor(Ui.ACCENT)
            chLabel?.text = "CH"
            val link = if (Decoder.wifi(this)) "Wi-Fi" else "HDMI-CEC"
            subtitle.text = "$link · TV ${state.lowercase()}"
        } else if (target == Target.CHROMECAST) {
            title.text = "Chromecast"
            title.setTextColor(Ui.ACCENT)
            val link = if (Chromecast.wifi(this)) "Wi-Fi" else "HDMI-CEC"
            subtitle.text = "$link · TV ${state.lowercase()}"
        } else {
            title.text = "Sony Bravia"
            title.setTextColor(Ui.TEXT)
            subtitle.text = if (on == true && source != null) "$state · $source" else state
        }
    }

    // ------------------------------------------------------------------ morceaux d'interface

    /** Sélecteur à deux positions : la croix, les chaînes et la lecture visent la TV ou le décodeur. */
    private fun buildTargetSwitch(): LinearLayout {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.HORIZONTAL
        box.background = Ui.rounded(this, Ui.SURFACE, 26)
        box.setPadding(dp(4), dp(4), dp(4), dp(4))
        segTv = segment("TV", Target.TV)
        segDecoder = segment("Décodeur", Target.DECODER)
        box.addView(segTv, LinearLayout.LayoutParams(0, MATCH, 1f))
        box.addView(segDecoder, LinearLayout.LayoutParams(0, MATCH, 1f))
        if (Chromecast.configured(this) || Prefs.target(this) == Target.CHROMECAST) {
            segCast = segment("Cast", Target.CHROMECAST).also {
                box.addView(it, LinearLayout.LayoutParams(0, MATCH, 1f))
            }
        }
        return box
    }

    private fun segment(text: String, target: Target): TextView {
        val t = TextView(this)
        t.text = text
        t.gravity = Gravity.CENTER
        t.textSize = 15f
        t.maxLines = 1
        t.isClickable = true
        t.setOnClickListener {
            it.haptic(HapticFeedbackConstants.VIRTUAL_KEY)
            actions.selectTarget(target)
        }
        return t
    }

    private fun paintSegment(view: TextView, selected: Boolean) {
        view.background = if (selected) Ui.rounded(this, Ui.ACCENT, 22) else null
        view.setTextColor(if (selected) Ui.BG else Ui.TEXT)
    }

    private fun toggleTarget() {
        actions.selectTarget(Prefs.nextTarget(this))
    }

    /** Affiche la croix directionnelle ou le pavé tactile, selon le réglage. */
    private fun applyPadMode() {
        val touch = Prefs.touchpad(this)
        dpadView.visibility = if (touch) View.GONE else View.VISIBLE
        touchpad.visibility = if (touch) View.VISIBLE else View.GONE
    }

    private fun buildTopBar(): LinearLayout {
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL

        power = PowerButton(this)
        power.contentDescription = "Marche / Arrêt"
        power.setOnClickListener {
            it.haptic(HapticFeedbackConstants.VIRTUAL_KEY)
            actions.togglePower()
        }
        bar.addView(power, LinearLayout.LayoutParams(dp(56), dp(56)))

        val texts = LinearLayout(this)
        texts.orientation = LinearLayout.VERTICAL
        texts.setPadding(dp(10), 0, dp(4), 0)

        // Une seule ligne : le texte rétrécit (ou est tronqué) au lieu de passer à la ligne et d'être coupé.
        title = TextView(this)
        title.text = "Sony Bravia"
        title.setTextColor(Ui.TEXT)
        title.textSize = 17f
        title.setTypeface(title.typeface, android.graphics.Typeface.BOLD)
        singleLine(title, 11, 17)
        texts.addView(title, LinearLayout.LayoutParams(MATCH, dp(24)))

        subtitle = TextView(this)
        subtitle.setTextColor(Ui.DIM)
        subtitle.textSize = 13f
        singleLine(subtitle, 9, 13)
        texts.addView(subtitle, LinearLayout.LayoutParams(MATCH, dp(18)))

        // Toucher ou glisser sur le titre : bascule TV / décodeur.
        texts.contentDescription = "Basculer entre la TV et le décodeur"
        texts.isClickable = true
        texts.setOnClickListener {
            it.haptic(HapticFeedbackConstants.VIRTUAL_KEY)
            toggleTarget()
        }
        var downX = 0f
        var downY = 0f
        texts.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y }
                android.view.MotionEvent.ACTION_UP -> {
                    val dx = e.x - downX
                    val dy = e.y - downY
                    if (Math.abs(dx) > dp(40) && Math.abs(dx) > Math.abs(dy)) {
                        v.isPressed = false
                        v.haptic(HapticFeedbackConstants.VIRTUAL_KEY)
                        toggleTarget()
                        return@setOnTouchListener true
                    }
                }
            }
            false
        }

        bar.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        // Historique : à gauche du bouton muet.
        val history = icon(R.drawable.ic_history, Ui.DIM)
        history.setPadding(dp(9), dp(9), dp(9), dp(9))
        history.contentDescription = "Historique"
        history.background = Ui.rounded(this, Color.TRANSPARENT, 22)
        history.setOnClickListener {
            it.haptic(HapticFeedbackConstants.VIRTUAL_KEY)
            shortcuts.showHistory()
        }
        bar.addView(history, LinearLayout.LayoutParams(dp(40), dp(40)))

        // Muet : à gauche du bouton de changement de télécommande.
        val mute = icon(R.drawable.ic_mute, Ui.DIM)
        mute.setPadding(dp(9), dp(9), dp(9), dp(9))
        mute.contentDescription = "Muet"
        mute.background = Ui.rounded(this, Color.TRANSPARENT, 22)
        mute.setOnClickListener {
            it.haptic(HapticFeedbackConstants.VIRTUAL_KEY)
            actions.sendKey("Mute")
        }
        muteBtn = mute
        paintMute()
        // Appui long : pause automatique de la TV pendant un appel (téléphone, WhatsApp…), reprise ensuite.
        mute.setOnLongClickListener {
            it.haptic(HapticFeedbackConstants.LONG_PRESS)
            val on = !CallPause.enabled(this)
            CallPause.setEnabled(this, on)
            paintMute()
            if (on && android.os.Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
            }
            Ui.toast(this, if (on) "Pause auto pendant les appels : activée" else "Pause auto pendant les appels : désactivée")
            true
        }
        bar.addView(mute, LinearLayout.LayoutParams(dp(40), dp(40)))

        // Passe à la télécommande Edenwood (bouton à la couleur de l'autre télécommande).
        val edenwood = icon(R.drawable.ic_switch_remote, RemoteDesign.accent(this, true))
        edenwood.setPadding(dp(9), dp(9), dp(9), dp(9))
        edenwood.contentDescription = "Télécommande Edenwood"
        edenwood.background = Ui.rounded(this, Color.TRANSPARENT, 22)
        edenwood.setOnClickListener {
            it.haptic(HapticFeedbackConstants.VIRTUAL_KEY)
            Prefs.saveRemoteDevice(this, Prefs.DEVICE_EDENWOOD)
            startActivity(Intent(this, EdenwoodRemoteActivity::class.java))
            finish()
        }
        bar.addView(edenwood, LinearLayout.LayoutParams(dp(40), dp(40)))

        val swap = icon(R.drawable.ic_swap, Ui.DIM)
        swap.setPadding(dp(9), dp(9), dp(9), dp(9))
        swap.contentDescription = "Télécommande perso (appui long : choisir)"
        swap.background = Ui.rounded(this, Color.TRANSPARENT, 22)
        swap.setOnClickListener {
            it.haptic(HapticFeedbackConstants.VIRTUAL_KEY)
            RemotePicker.openCustom(this)
        }
        swap.setOnLongClickListener {
            it.haptic(HapticFeedbackConstants.LONG_PRESS)
            RemotePicker.show(this)
            true
        }
        bar.addView(swap, LinearLayout.LayoutParams(dp(40), dp(40)))

        val gear = icon(R.drawable.ic_settings, Ui.DIM)
        gear.setPadding(dp(9), dp(9), dp(9), dp(9))
        gear.contentDescription = "Réglages"
        gear.background = Ui.rounded(this, Color.TRANSPARENT, 22)
        gear.setOnClickListener { startActivity(Intent(this, MainActivity::class.java)) }
        bar.addView(gear, LinearLayout.LayoutParams(dp(40), dp(40)))

        return bar
    }

    /** Double bouton + / − avec un libellé au milieu. Reste appuyé = répétition. */
    private fun rocker(label: String, onUp: (Boolean) -> Unit, onDown: (Boolean) -> Unit): LinearLayout {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.background = Ui.rounded(this, Ui.SURFACE, 34)

        val plus = icon(R.drawable.ic_add, Ui.TEXT)
        plus.setPadding(dp(12), dp(12), dp(12), dp(12))
        plus.contentDescription = "$label plus"
        plus.background = Ui.rounded(this, Color.TRANSPARENT, 34)
        Ui.holdRepeat(plus) { repeat -> onUp(repeat) }

        val minus = icon(R.drawable.ic_remove, Ui.TEXT)
        minus.setPadding(dp(12), dp(12), dp(12), dp(12))
        minus.contentDescription = "$label moins"
        minus.background = Ui.rounded(this, Color.TRANSPARENT, 34)
        Ui.holdRepeat(minus) { repeat -> onDown(repeat) }

        val text = TextView(this)
        text.text = label
        text.setTextColor(Ui.DIM)
        text.textSize = 11f
        text.gravity = Gravity.CENTER
        // Appui long sur « VOL » : curseur de volume.
        if (label == "VOL") {
            text.setOnLongClickListener {
                it.haptic(HapticFeedbackConstants.LONG_PRESS)
                actions.showVolume()
                true
            }
        }

        box.addView(plus, LinearLayout.LayoutParams(MATCH, 0, 1f))
        box.addView(text, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(minus, LinearLayout.LayoutParams(MATCH, 0, 1f))
        return box
    }

    /** Double bouton + / − de la luminosité de l'image, comme celui du volume. */
    private fun brightnessRocker(): LinearLayout {
        lateinit var label: TextView
        val control = BrightnessControl(this) { label.text = "LUM $it" }
        brightness = control
        val box = rocker("LUM", { _ -> control.nudge(1) }, { _ -> control.nudge(-1) })
        label = box.getChildAt(1) as TextView
        return box
    }

    private fun mediaBar(): LinearLayout {
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.background = Ui.rounded(this, Ui.SURFACE, 24)

        val keys = listOf(
            Triple(R.drawable.ic_prev, "Précédent", "Prev"),
            Triple(R.drawable.ic_rewind, "Retour rapide", "Rewind"),
            Triple(R.drawable.ic_play, "Lecture", "Play"),
            Triple(R.drawable.ic_pause, "Pause", "Pause"),
            Triple(R.drawable.ic_forward, "Avance rapide", "Forward"),
            Triple(R.drawable.ic_next, "Suivant", "Next")
        )
        for ((res, description, key) in keys) {
            val b = icon(res, Ui.TEXT)
            b.setPadding(dp(11), dp(11), dp(11), dp(11))
            b.contentDescription = description
            b.background = Ui.rounded(this, Color.TRANSPARENT, 24)
            b.setOnClickListener {
                it.haptic(HapticFeedbackConstants.VIRTUAL_KEY)
                actions.key(key)
            }
            bar.addView(b, LinearLayout.LayoutParams(0, MATCH, 1f))
        }
        return bar
    }

    // ------------------------------------------------------------------ fabriques

    private fun dp(value: Int): Int = Ui.dp(this, value)

    /** Texte sur une ligne : taille auto (Android 8+) jusqu'à [minSp], sinon « … ». */
    private fun singleLine(t: TextView, minSp: Int, maxSp: Int) {
        t.maxLines = 1
        t.setSingleLine(true)
        t.ellipsize = android.text.TextUtils.TruncateAt.END
        t.gravity = Gravity.CENTER_VERTICAL
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            t.setAutoSizeTextTypeUniformWithConfiguration(
                minSp, maxSp, 1,
                android.util.TypedValue.COMPLEX_UNIT_SP
            )
        }
    }

    private fun icon(res: Int, tint: Int): ImageView {
        val v = ImageView(this)
        v.setImageResource(res)
        v.setColorFilter(tint)
        v.scaleType = ImageView.ScaleType.FIT_CENTER
        return v
    }

    /** Bouton carré : icône avec un petit libellé dessous. */
    private fun captioned(res: Int, text: String, onClick: () -> Unit): LinearLayout {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.gravity = Gravity.CENTER
        box.background = Ui.rounded(this, Ui.SURFACE, 20)
        box.isClickable = true
        box.contentDescription = text
        box.setOnClickListener {
            it.haptic(HapticFeedbackConstants.VIRTUAL_KEY)
            onClick()
        }
        box.addView(icon(res, Ui.TEXT), LinearLayout.LayoutParams(dp(24), dp(24)))

        val label = TextView(this)
        label.text = text
        label.setTextColor(Ui.DIM)
        label.textSize = 10f
        label.gravity = Gravity.CENTER
        label.maxLines = 1
        box.addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return box
    }

    /** Bouton « pilule » : icône + libellé. */
    private fun labeled(res: Int, text: String, onLong: (() -> Unit)? = null, onClick: () -> Unit): LinearLayout {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.HORIZONTAL
        box.gravity = Gravity.CENTER
        box.background = Ui.rounded(this, Ui.SURFACE, 26)
        box.isClickable = true
        box.setOnClickListener {
            it.haptic(HapticFeedbackConstants.VIRTUAL_KEY)
            onClick()
        }
        if (onLong != null) {
            box.setOnLongClickListener {
                it.haptic(HapticFeedbackConstants.LONG_PRESS)
                onLong()
                true
            }
        }

        box.addView(icon(res, Ui.TEXT), LinearLayout.LayoutParams(dp(22), dp(22)))

        val label = TextView(this)
        label.text = text
        label.setTextColor(Ui.TEXT)
        label.textSize = 14f
        label.maxLines = 1
        label.setPadding(dp(8), 0, 0, 0)
        box.addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return box
    }

    /** Ligne de hauteur fixe dont les enfants se partagent la largeur. */
    private fun row(height: Int, vararg views: View): LinearLayout {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        val gap = dp(4)
        for (v in views) {
            val lp = LinearLayout.LayoutParams(0, MATCH, 1f)
            lp.setMargins(gap, 0, gap, 0)
            r.addView(v, lp)
        }
        r.layoutParams = LinearLayout.LayoutParams(MATCH, height)
        return r
    }

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    }
}

/**
 * Zone de la croix directionnelle : la croix (carrée, centrée) et deux boutons ronds
 * placés au-dessus de ses coins haut-gauche et haut-droite, de part et d'autre de la flèche « haut ».
 */
@android.annotation.SuppressLint("ViewConstructor")
class DpadArea(
    context: android.content.Context,
    private val dpad: View,
    private val leftBtn: View,
    private val rightBtn: View,
    private val buttonSize: Int,
    private val bottomLeftBtn: View? = null,
    private val bottomRightBtn: View? = null
) : ViewGroup(context) {

    init {
        addView(dpad)
        addView(leftBtn)
        addView(rightBtn)
        bottomLeftBtn?.let { addView(it) }
        bottomRightBtn?.let { addView(it) }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val side = if (h > 0) minOf(w, h) else w
        val exact = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)
        dpad.measure(exact, exact)
        val bs = MeasureSpec.makeMeasureSpec(buttonSize, MeasureSpec.EXACTLY)
        leftBtn.measure(bs, bs)
        rightBtn.measure(bs, bs)
        bottomLeftBtn?.measure(bs, bs)
        bottomRightBtn?.measure(bs, bs)
        setMeasuredDimension(w, if (h > 0) h else side)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        val side = dpad.measuredWidth
        val dl = (w - side) / 2
        val dt = (h - side) / 2
        dpad.layout(dl, dt, dl + side, dt + side)

        // Centre des boutons sur les coins du carré de la croix, décalé vers l'extérieur
        // s'il y a de la place, pour ne jamais toucher le cercle.
        val half = buttonSize / 2
        val out = minOf(dl, half)
        val top = maxOf(0, dt - half / 2)
        val lx = maxOf(0, dl - out)
        val rx = minOf(w - buttonSize, dl + side + out - buttonSize)
        leftBtn.layout(lx, top, lx + buttonSize, top + buttonSize)
        rightBtn.layout(rx, top, rx + buttonSize, top + buttonSize)

        // Boutons du bas : symétriques de ceux du haut, sous les coins bas-gauche et bas-droit.
        val bottomY = minOf(h, dt + side + half / 2) - buttonSize
        bottomLeftBtn?.layout(lx, bottomY, lx + buttonSize, bottomY + buttonSize)
        bottomRightBtn?.layout(rx, bottomY, rx + buttonSize, bottomY + buttonSize)
    }
}
