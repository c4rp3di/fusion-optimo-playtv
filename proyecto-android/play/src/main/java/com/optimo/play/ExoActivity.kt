package com.optimo.play

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.provider.OpenableColumns
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import java.io.File

/**
 * Reproductor Media3/ExoPlayer para archivos y enlaces directos de vídeo. Usa MediaCodec directamente (como Kodi),
 * sin la cadena de vídeo de libVLC. Mando: OK/flechas muestran los controles y buscan; MENÚ (o INFO) abre las opciones
 * (volver a libVLC, cambiar SurfaceView/TextureView, ver qué decodificador usa). Si Media3 falla o el equipo no
 * puede decodificar el vídeo o el audio (p. ej. DTS), se ofrece o se hace el cambio a libVLC.
 */
@OptIn(UnstableApi::class)
class ExoActivity : Activity() {

    private lateinit var aj: Ajustes
    private lateinit var vista: PlayerView
    private var jugador: ExoPlayer? = null

    private var uri = ""
    /** Clave de recientes/posición: la URL, o la clave del torrent (la URL de un torrent es un flujo local temporal). */
    private var clavePos = ""
    private var esTorrent = false
    private var servicio: PlaybackService? = null

    private val conexion = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName?, b: IBinder?) {
            servicio = (b as PlaybackService.Enlace).servicio
        }

        override fun onServiceDisconnected(n: ComponentName?) {
            servicio = null
        }
    }
    private var titulo = ""
    private var referer: String? = null
    private var ua: String? = null

    private val PEDIR_SUBTITULO = 4242
    private var opcionesAbiertas = false
    private var botonOpciones: View? = null
    private lateinit var raiz: FrameLayout
    private val h = Handler(Looper.getMainLooper())

    // Subtítulo externo (archivo u OpenSubtitles): NO entra en Media3 (reabrir el vídeo bloquea torrents y enlaces).
    // Se lee con Subs.leerCues y se pinta en una capa propia (subExt) siguiendo la posición del vídeo.
    private var subExt: SubtitleView? = null
    private var cuesExt: List<Subs.Cue> = emptyList()
    private var textoSubExt: String? = null
    /** Desfase en ms (positivo = más tarde), igual que en libVLC. Se aplica en vivo. */
    private var desfaseSubsMs = 0L

    // Barra de sincronización (la misma que en libVLC)
    private lateinit var barraSync: LinearLayout
    private lateinit var syncTv: TextView
    private var cuesSync: List<Long> = emptyList()
    private var cueObjetivo = -1L

    private val tickSubs = object : Runnable {
        override fun run() {
            actualizarSubExterno()
            h.postDelayed(this, 100)
        }
    }

    private var preparado = false
    private var terminado = false
    private var saliendoAVlc = false
    private var avisoTracksMostrado = false
    private var estabaReproduciendo = false
    private var decodificadorVideo = ""

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        aj = Ajustes(this)
        val u = intent?.data?.toString()
        if (u.isNullOrEmpty()) {
            finish()
            return
        }
        uri = u
        esTorrent = intent.getBooleanExtra("torrent", false)
        clavePos = intent.getStringExtra("clave_pos")?.takeIf { it.isNotEmpty() } ?: u
        if (esTorrent) bindService(Intent(this, PlaybackService::class.java), conexion, Context.BIND_AUTO_CREATE)
        titulo = intent.getStringExtra("title")?.takeIf { it.isNotBlank() } ?: Utiles.nombreDe(this, u)
        referer = intent.getStringExtra("referer")
        ua = intent.getStringExtra("user_agent")

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        raiz = FrameLayout(this)
        raiz.setBackgroundColor(0xFF000000.toInt())
        vista = layoutInflater.inflate(if (aj.exoTextura) R.layout.play_exo_textura else R.layout.play_exo_surface, raiz, false) as PlayerView
        raiz.addView(vista)
        construirCapaSubs()

        // Botón «Opciones» siempre a mano (ratón o mando): sale con los controles y al mover el ratón.
        val d = resources.displayMetrics.density
        val boton = TextView(this)
        boton.text = "⋮  Opciones"
        boton.setTextColor(Color.WHITE)
        boton.textSize = 17f
        boton.setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt())
        val fondo = GradientDrawable()
        fondo.setColor(0xB3000000.toInt())
        fondo.cornerRadius = 8 * d
        boton.background = fondo
        boton.isFocusable = true
        boton.isClickable = true
        boton.setOnClickListener { opciones() }
        val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT)
        lp.gravity = Gravity.TOP or Gravity.END
        lp.setMargins(0, (28 * d).toInt(), (32 * d).toInt(), 0)
        raiz.addView(boton, lp)
        botonOpciones = boton
        vista.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { vis ->
            botonOpciones?.visibility = if (vis == View.VISIBLE) View.VISIBLE else View.GONE
        })
        setContentView(raiz)
        inmersivo()

        crearJugador()
        aplicarEstiloSubs()
        vista.requestFocus()

        if (!aj.exoPista) {
            aj.exoPista = true
            Toast.makeText(this, "Opciones y subtítulos: botón «⋮ Opciones» arriba a la derecha (o mantén OK). CC en los controles = subtítulos", Toast.LENGTH_LONG).show()
        }
    }

    private fun crearJugador() {
        val renderers = DefaultRenderersFactory(this)
            // ON: primero el decodificador del equipo; el de FFmpeg (audio por software) solo si el equipo no puede con esa pista.
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)

        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(if (esTorrent) 30_000 else 15_000)
            // Un torrent espera a que lleguen las piezas pedidas: lecturas largas.
            .setReadTimeoutMs(if (esTorrent) 180_000 else 20_000)
        ua?.takeIf { it.isNotBlank() }?.let { http.setUserAgent(it) }
        referer?.takeIf { it.isNotBlank() }?.let { http.setDefaultRequestProperties(mapOf("Referer" to it)) }

        val p = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http)))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()

        if (aj.subAuto) {
            // Subtítulos del archivo en el idioma preferido (o el del sistema) activados desde el principio.
            val idioma = aj.subIdioma.trim().ifBlank { java.util.Locale.getDefault().language }
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setPreferredTextLanguage(idioma)
                .setSelectUndeterminedTextLanguage(true)
                .build()
        }

        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) preparado = true
                if (state == Player.STATE_ENDED) {
                    terminado = true
                    aj.guardarPosicion(clavePos, 0L)
                    finish()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                abrirConVlc("Media3 no pudo reproducirlo (" + error.errorCodeName + "): se abre con libVLC")
            }

            override fun onTracksChanged(tracks: Tracks) {
                comprobarPistas(tracks)
            }

            override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) {
                // Si se activa una pista incrustada (botón CC), el subtítulo externo se retira.
                if (cuesExt.isNotEmpty() && !parameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) quitarSubExterno()
            }
        })
        p.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                decodificadorVideo = decoderName
            }
        })

        vista.player = p
        jugador = p
        vista.showController() // se ven los controles al empezar (CC = subtítulos, engranaje = audio y velocidad)

        val item = construirItem()
        aj.registrar(clavePos, titulo)
        val pos = aj.posicion(clavePos)
        if (pos > 15_000) p.setMediaItem(item, pos) else p.setMediaItem(item)
        p.prepare()
        p.playWhenReady = true
    }

    /** Si hay vídeo o audio que este equipo no decodifica con Media3, se vuelve a libVLC (vídeo) o se pregunta (audio). */
    private fun comprobarPistas(t: Tracks) {
        if (avisoTracksMostrado || saliendoAVlc) return
        // «Excede las capacidades» (nivel, tamaño o velocidad que el decodificador no declara) NO cuenta como no soportado:
        // Kodi lo intenta igualmente y suele funcionar. Si de verdad falla, lo recoge onPlayerError y se vuelve a libVLC.
        if (t.containsType(C.TRACK_TYPE_VIDEO) && !t.isTypeSupported(C.TRACK_TYPE_VIDEO, true)) {
            avisoTracksMostrado = true
            jugador?.pause()
            AlertDialog.Builder(this)
                .setTitle("Vídeo no compatible con Media3")
                .setMessage(diagnosticoVideo(t))
                .setPositiveButton("Abrir con libVLC") { _, _ -> abrirConVlc(null) }
                .setNegativeButton("Cerrar") { _, _ -> finish() }
                .setCancelable(false)
                .show()
            return
        }
        if (t.containsType(C.TRACK_TYPE_AUDIO) && !t.isTypeSupported(C.TRACK_TYPE_AUDIO)) {
            avisoTracksMostrado = true
            jugador?.pause()
            AlertDialog.Builder(this)
                .setTitle("Audio no compatible")
                .setMessage("Este equipo no puede decodificar el audio de este vídeo con Media3, ni siquiera por software (FFmpeg). " +
                    "Puedes elegir otra pista de audio en los ajustes de los controles, o abrirlo con libVLC.")
                .setPositiveButton("Abrir con libVLC") { _, _ -> abrirConVlc(null) }
                .setNegativeButton("Seguir sin audio") { _, _ -> jugador?.play() }
                .setCancelable(false)
                .show()
        }
    }

    private fun nombreSoporte(v: Int): String = when (v) {
        C.FORMAT_HANDLED -> "compatible"
        C.FORMAT_EXCEEDS_CAPABILITIES -> "excede lo que declara el decodificador"
        C.FORMAT_UNSUPPORTED_DRM -> "DRM no soportado"
        C.FORMAT_UNSUPPORTED_SUBTYPE -> "perfil o códec no soportado"
        else -> "sin decodificador para este tipo"
    }

    /** Decodificadores de vídeo del sistema para [mime] y los perfiles/niveles que declaran (para saber por qué no se admite). */
    private fun decodificadoresDe(mime: String): String {
        val sb = StringBuilder()
        try {
            val lista = android.media.MediaCodecList(android.media.MediaCodecList.ALL_CODECS).codecInfos
            var n = 0
            for (ci in lista) {
                if (ci.isEncoder || ci.supportedTypes.none { it.equals(mime, true) }) continue
                val cap = ci.getCapabilitiesForType(mime)
                val tipo = if (Build.VERSION.SDK_INT >= 29) (if (ci.isHardwareAccelerated) "HW" else "SW") else "?"
                sb.append("• ").append(ci.name).append(" [").append(tipo).append("] perfiles/niveles: ")
                    .append(cap.profileLevels.joinToString(" ") { it.profile.toString() + "/" + it.level }).append('\n')
                if (++n >= 6) break
            }
            if (n == 0) sb.append("• ninguno declara ").append(mime).append('\n')
        } catch (e: Throwable) {
            sb.append("• no se pudo consultar la lista\n")
        }
        return sb.toString()
    }

    private fun diagnosticoVideo(t: Tracks): String {
        val sb = StringBuilder()
        var mime = "video/hevc"
        for (g in t.groups) {
            if (g.type != C.TRACK_TYPE_VIDEO) continue
            for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                mime = f.sampleMimeType ?: mime
                sb.append(f.sampleMimeType ?: "?").append("  ").append(f.width).append("×").append(f.height)
                if (f.frameRate > 0) sb.append("  ").append(String.format("%.2f", f.frameRate)).append(" fps")
                if (!f.codecs.isNullOrEmpty()) sb.append("\nPerfil: ").append(f.codecs)
                sb.append("\nSoporte: ").append(nombreSoporte(g.getTrackSupport(i))).append("\n\n")
            }
        }
        sb.append("Decodificadores del equipo para ").append(mime).append(":\n").append(decodificadoresDe(mime))
        return sb.toString()
    }

    /** Guarda dónde va y abre la misma fuente en PlayerActivity forzando libVLC. */
    private fun abrirConVlc(motivo: String?) {
        if (saliendoAVlc) return
        saliendoAVlc = true
        guardarPos()
        if (motivo != null) Toast.makeText(this, motivo, Toast.LENGTH_LONG).show()
        val i = Intent(this, PlayerActivity::class.java)
        if (esTorrent) {
            // El torrent lo sigue gestionando el servicio: PlayerActivity solo le pide continuar con libVLC.
            i.putExtra(MotorMedia3.EXTRA_CONTINUAR_TORRENT_VLC, true)
        } else {
            i.action = Intent.ACTION_VIEW
            i.data = Uri.parse(uri)
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            i.putExtra(MotorMedia3.EXTRA_FORZAR_VLC, true)
            i.putExtra("title", titulo)
            referer?.let { i.putExtra("referer", it) }
            ua?.let { i.putExtra("user_agent", it) }
        }
        startActivity(i)
        finish()
    }

    private fun guardarPos() {
        val p = jugador ?: return
        // Si nunca llegó a reproducir no se toca la posición que ya hubiera guardada.
        if (!preparado || terminado) return
        val t = p.currentPosition
        val d = p.duration
        if (t > 15_000 && (d <= 0 || t < d - 30_000)) aj.guardarPosicion(clavePos, t) else aj.guardarPosicion(clavePos, 0L)
    }

    // ---------------------------------------------------------------- opciones (botón MENÚ)

    private fun construirItem(): MediaItem {
        val b = MediaItem.Builder()
            .setUri(Uri.parse(uri))
            .setMediaMetadata(MediaMetadata.Builder().setTitle(titulo).build())
        return b.build()
    }

    private fun opciones() {
        if (opcionesAbiertas) return
        val etiquetas = ArrayList<String>()
        val acciones = ArrayList<() -> Unit>()
        etiquetas.add("Subtítulos…"); acciones.add { menuSubtitulos() }
        etiquetas.add("Abrir con libVLC"); acciones.add { abrirConVlc(null) }
        etiquetas.add(
            if (aj.exoTextura) "Superficie: TextureView (cambiar a SurfaceView)" else "Superficie: SurfaceView (cambiar a TextureView)"
        )
        acciones.add {
            guardarPos()
            aj.exoTextura = !aj.exoTextura
            recreate()
        }
        etiquetas.add("Información del vídeo"); acciones.add { informacion() }
        mostrarLista("Media3", etiquetas, acciones)
    }

    private fun mostrarLista(titulo: String, etiquetas: List<String>, acciones: List<() -> Unit>) {
        opcionesAbiertas = true
        AlertDialog.Builder(this)
            .setTitle(titulo)
            .setItems(etiquetas.toTypedArray()) { _, cual -> acciones[cual]() }
            .setOnDismissListener { opcionesAbiertas = false }
            .show()
    }

    /** Igual que en libVLC: pistas del vídeo, cargar archivo, OpenSubtitles, sincronizar y estilo. */
    private fun menuSubtitulos() {
        val p = jugador ?: return
        val etiquetas = ArrayList<String>()
        val acciones = ArrayList<() -> Unit>()
        val textoOff = p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        val externo = cuesExt.isNotEmpty()
        etiquetas.add((if (textoOff && !externo) "● " else "") + "Sin subtítulos")
        acciones.add { quitarSubExterno(); desactivarTextoMedia3() }
        var imagen = 0
        for (g in p.currentTracks.groups) {
            if (g.type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) { imagen++; continue }
                val f = g.getTrackFormat(i)
                val nombre = f.label ?: f.language ?: ("Pista " + (i + 1))
                etiquetas.add((if (g.isTrackSelected(i) && !textoOff && !externo) "● " else "") + nombre)
                acciones.add {
                    quitarSubExterno()
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
                        .build()
                }
            }
        }
        if (externo) { etiquetas.add("● Subtítulo cargado (archivo u OpenSubtitles)"); acciones.add { } }
        if (imagen > 0) {
            etiquetas.add("Hay subtítulos de imagen (PGS/VobSub): solo se ven en libVLC → abrir con libVLC")
            acciones.add { abrirConVlc(null) }
        }
        etiquetas.add("Cargar archivo de subtítulos…"); acciones.add { elegirArchivoSubs() }
        etiquetas.add("Buscar en OpenSubtitles…"); acciones.add { buscarSubsOnline() }
        etiquetas.add("Sincronizar / desfase…"); acciones.add { abrirSync() }
        if (externo) { etiquetas.add("Quitar el subtítulo cargado"); acciones.add { quitarSubExterno() } }
        etiquetas.add("Estilo (tamaño, color, fondo…)"); acciones.add { DialogoSubs.estilo(this, aj) { aplicarEstiloSubs() } }
        mostrarLista("Subtítulos", etiquetas, acciones)
    }

    private fun desactivarTextoMedia3() {
        val p = jugador ?: return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
    }

    private fun quitarSubExterno() {
        cuesExt = emptyList()
        cuesSync = emptyList()
        cueObjetivo = -1L
        desfaseSubsMs = 0L
        textoSubExt = null
        subExt?.setCues(emptyList())
        if (::barraSync.isInitialized) barraSync.visibility = View.GONE
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun txt(t: String, tam: Float): TextView {
        val tv = TextView(this)
        tv.text = t
        tv.textSize = tam
        tv.setTextColor(Color.WHITE)
        tv.gravity = Gravity.CENTER
        tv.setPadding(dp(12), dp(8), dp(12), dp(8))
        return tv
    }

    private fun miniBoton(t: String, alPulsar: () -> Unit): TextView {
        val tv = txt(t, 14f)
        tv.minWidth = dp(44)
        tv.minHeight = dp(40)
        tv.setBackgroundColor(0x33FFFFFF)
        tv.setPadding(dp(8), dp(4), dp(8), dp(4))
        tv.isFocusable = true
        tv.setOnClickListener { alPulsar() }
        return tv
    }

    private fun aviso(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    /** Capa propia de subtítulos externos + barra de sincronización (misma que en libVLC: ±, línea ◀ ▶, AHORA, 0, ✕). */
    private fun construirCapaSubs() {
        val sv = SubtitleView(this)
        sv.isClickable = false
        sv.isFocusable = false
        raiz.addView(sv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        subExt = sv

        barraSync = LinearLayout(this)
        barraSync.orientation = LinearLayout.VERTICAL
        barraSync.setBackgroundColor(0xAA000000.toInt())
        barraSync.setPadding(dp(8), dp(4), dp(8), dp(6))
        barraSync.isClickable = true
        barraSync.visibility = View.GONE

        syncTv = txt("", 14f)
        barraSync.addView(syncTv)

        fun fila(vararg items: View): LinearLayout {
            val f = LinearLayout(this)
            f.orientation = LinearLayout.HORIZONTAL
            f.gravity = Gravity.CENTER
            for (v in items) {
                val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                lp.setMargins(dp(2), dp(2), dp(2), dp(2))
                f.addView(v, lp)
            }
            return f
        }

        val botonesPaso = ArrayList<View>()
        for (paso in longArrayOf(-500L, -100L, -50L, 50L, 100L, 500L)) {
            botonesPaso.add(miniBoton((if (paso > 0) "+" else "") + paso) { fijarDesfase(desfaseSubsMs + paso) })
        }
        barraSync.addView(fila(*botonesPaso.toTypedArray()))
        barraSync.addView(
            fila(
                miniBoton("◀ Línea") { irALinea(-1) },
                miniBoton("Línea ▶") { irALinea(1) },
                miniBoton("● AHORA") { fijarAhora() },
                miniBoton("0") { fijarDesfase(0L) },
                miniBoton("✕") { barraSync.visibility = View.GONE }
            )
        )
        val ayuda = txt("«Línea ▶» salta un poco antes de un diálogo. Pulsa «AHORA» justo cuando EMPIECES a oír esa frase.", 11f)
        ayuda.alpha = 0.75f
        barraSync.addView(ayuda)

        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
        lp.topMargin = dp(84)
        lp.rightMargin = dp(32)
        raiz.addView(barraSync, lp)
    }

    private fun abrirSync() {
        if (cuesExt.isEmpty()) {
            Toast.makeText(
                this,
                "La sincronización necesita un subtítulo cargado (archivo u OpenSubtitles). Los incrustados en el vídeo no se pueden desplazar con Media3: ábrelo con libVLC.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        cueObjetivo = -1L
        barraSync.visibility = View.VISIBLE
        pintarSync()
    }

    private fun pintarSync() {
        val linea = if (cueObjetivo >= 0 && cuesSync.isNotEmpty()) "  ·  línea ${cuesSync.indexOf(cueObjetivo) + 1}/${cuesSync.size}" else ""
        syncTv.text = "Desfase: " + (if (desfaseSubsMs > 0) "+" else "") + desfaseSubsMs + " ms" + linea
    }

    private fun fijarDesfase(ms: Long) {
        desfaseSubsMs = ms
        pintarSync()
        actualizarSubExterno()
    }

    /** Salta a un instante un poco anterior a la línea siguiente/anterior para poder oírla entera. */
    private fun irALinea(dir: Int) {
        val p = jugador ?: return
        if (cuesSync.isEmpty()) {
            aviso("Esta función necesita subtítulos externos")
            return
        }
        val t = p.currentPosition
        val idx = if (cueObjetivo >= 0) {
            cuesSync.indexOf(cueObjetivo) + dir
        } else if (dir > 0) {
            cuesSync.indexOfFirst { it + desfaseSubsMs > t + 300L }
        } else {
            cuesSync.indexOfLast { it + desfaseSubsMs < t - 1500L }
        }
        if (idx < 0 || idx >= cuesSync.size) {
            aviso("No hay más líneas")
            return
        }
        cueObjetivo = cuesSync[idx]
        p.seekTo((cueObjetivo + desfaseSubsMs - 1200L).coerceAtLeast(0L))
        p.play()
        pintarSync()
    }

    /** El usuario oye AHORA la línea objetivo: el desfase es la diferencia entre ese instante y el de su subtítulo. */
    private fun fijarAhora() {
        val p = jugador ?: return
        if (cueObjetivo < 0) {
            aviso("Pulsa «Línea ▶» primero")
            return
        }
        // -250 ms: el tiempo que tarda un dedo en reaccionar. Se afina con los botones ±.
        val nuevo = p.currentPosition - cueObjetivo - 250L
        fijarDesfase(nuevo)
        aviso("Desfase $nuevo ms")
    }

    /** Pinta la línea (o líneas solapadas) activa según la posición del vídeo y el desfase. */
    private fun actualizarSubExterno() {
        val sv = subExt ?: return
        val p = jugador
        val cues = cuesExt
        if (p == null || cues.isEmpty()) return
        val t = p.currentPosition - desfaseSubsMs
        var lo = 0
        var hi = cues.size - 1
        var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].ini <= t) { idx = mid; lo = mid + 1 } else hi = mid - 1
        }
        val activos = ArrayList<String>()
        var k = idx
        var n = 0
        while (k >= 0 && n < 4) {
            if (cues[k].fin > t) activos.add(0, cues[k].texto)
            k--
            n++
        }
        val texto = activos.joinToString("\n")
        if (texto == textoSubExt) return
        textoSubExt = texto
        sv.setCues(if (texto.isEmpty()) emptyList() else listOf(androidx.media3.common.text.Cue.Builder().setText(texto).build()))
    }

    /** Estilo con los mismos ajustes que usa libVLC (tamaño, color, fondo, contorno, negrita, altura), en las dos capas. */
    private fun aplicarEstiloSubs() {
        val color = 0xFF000000.toInt() or aj.subColor
        val fondo = ((aj.subFondo.coerceIn(0, 100) * 255) / 100) shl 24
        val borde = if (aj.subContorno > 0) CaptionStyleCompat.EDGE_TYPE_OUTLINE else CaptionStyleCompat.EDGE_TYPE_NONE
        val letra = if (aj.subNegrita) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val alto = vista.height.toFloat().coerceAtLeast(480f)
        for (sv in listOfNotNull(vista.subtitleView, subExt)) {
            sv.setStyle(CaptionStyleCompat(color, fondo, Color.TRANSPARENT, borde, Color.BLACK, letra))
            sv.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * aj.subTamano.coerceIn(50, 250) / 100f)
            sv.setBottomPaddingFraction(SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION + aj.subElevar / alto)
        }
    }

    // ---------------------------------------------------------------- subtítulos externos

    private fun elegirArchivoSubs() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        Gestor.lanzar(this, i, PEDIR_SUBTITULO)
    }

    override fun onActivityResult(codigo: Int, resultado: Int, datos: Intent?) {
        super.onActivityResult(codigo, resultado, datos)
        if (codigo != PEDIR_SUBTITULO || resultado != RESULT_OK) return
        val u = datos?.data ?: return
        Thread {
            try {
                var nombre = "subs"
                contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) nombre = c.getString(0) ?: nombre
                }
                val dir = File(cacheDir, "subs")
                dir.mkdirs()
                val f = File(dir, nombre.replace(Regex("[^A-Za-z0-9._ -]"), "_"))
                contentResolver.openInputStream(u)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                runOnUiThread { anadirSubtitulo(f) }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "No se pudo cargar: " + e.message, Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    /** Subtítulo nuevo (archivo u OpenSubtitles): se lee y se pinta en la capa propia. El vídeo no se toca. */
    private fun anadirSubtitulo(f: File) {
        val cues = Subs.leerCues(f)
        if (cues.isEmpty()) {
            Toast.makeText(this, "No se pudo leer ese archivo de subtítulos", Toast.LENGTH_LONG).show()
            return
        }
        cuesExt = cues
        cuesSync = cues.map { it.ini }
        cueObjetivo = -1L
        desfaseSubsMs = 0L
        textoSubExt = null
        desactivarTextoMedia3() // no se ven a la vez el subtítulo incrustado y el cargado
        actualizarSubExterno()
        Toast.makeText(this, "Subtítulos cargados (" + cues.size + " líneas)", Toast.LENGTH_SHORT).show()
    }

    private fun buscarSubsOnline() {
        if (aj.osApiKey.isEmpty()) {
            AlertDialog.Builder(this)
                .setMessage("Falta la API key de OpenSubtitles. Configúrala en Ajustes.")
                .setPositiveButton("Ajustes") { _, _ -> startActivity(Intent(this, AjustesActivity::class.java)) }
                .setNegativeButton("Cancelar", null)
                .show()
            return
        }
        val campo = EditText(this)
        campo.setText(Utiles.consultaSubs(titulo))
        campo.setSingleLine(true)
        val idioma = EditText(this)
        idioma.hint = "Idioma (es, en…)"
        idioma.setText(aj.subIdioma)
        idioma.setSingleLine(true)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        val m = (20 * resources.displayMetrics.density).toInt()
        col.setPadding(m, m / 2, m, 0)
        col.addView(campo)
        col.addView(idioma)
        AlertDialog.Builder(this)
            .setTitle("Buscar en OpenSubtitles")
            .setView(col)
            .setPositiveButton("Buscar") { _, _ ->
                val lang = idioma.text.toString().trim().lowercase()
                if (lang.isNotEmpty()) aj.subIdioma = lang
                ejecutarBusquedaSubs(campo.text.toString().trim(), lang)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun ejecutarBusquedaSubs(consulta: String, lang: String) {
        Toast.makeText(this, "Buscando subtítulos…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val res = OpenSubtitles.buscar(aj, consulta, lang, null).take(15)
                runOnUiThread {
                    if (res.isEmpty()) {
                        Toast.makeText(this, "Sin resultados", Toast.LENGTH_LONG).show()
                        return@runOnUiThread
                    }
                    val nombres = res.map { (if (it.porHash) "★ " else "") + it.idioma + " · " + it.nombre }.toTypedArray()
                    AlertDialog.Builder(this)
                        .setTitle("Subtítulos")
                        .setItems(nombres) { _, cual -> descargarSubs(res[cual]) }
                        .show()
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "OpenSubtitles: " + e.message, Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun descargarSubs(r: OpenSubtitles.Resultado) {
        Thread {
            try {
                val f = OpenSubtitles.descargar(aj, r, File(cacheDir, "subs"))
                runOnUiThread { anadirSubtitulo(f) }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "No se pudo descargar: " + e.message, Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun informacion() {
        val p = jugador ?: return
        val v = p.videoFormat
        val a = p.audioFormat
        val sb = StringBuilder()
        sb.append("Vídeo: ")
        if (v == null) sb.append("—") else {
            sb.append(v.sampleMimeType ?: "?").append("  ").append(v.width).append("×").append(v.height)
            if (v.frameRate > 0) sb.append("  ").append(String.format("%.2f", v.frameRate)).append(" fps")
            if (!v.codecs.isNullOrEmpty()) sb.append("\nPerfil: ").append(v.codecs)
        }
        sb.append("\nDecodificador: ").append(if (decodificadorVideo.isEmpty()) "—" else decodificadorVideo)
        sb.append("\n\nAudio: ")
        if (a == null) sb.append("—") else {
            sb.append(a.sampleMimeType ?: "?")
            if (a.channelCount > 0) sb.append("  ").append(a.channelCount).append(" canales")
            if (a.sampleRate > 0) sb.append("  ").append(a.sampleRate).append(" Hz")
        }
        if (v != null && !v.sampleMimeType.isNullOrEmpty()) {
            sb.append("\n\nDecodificadores para ").append(v.sampleMimeType).append(":\n").append(decodificadoresDe(v.sampleMimeType!!))
        }
        sb.append("\nAudio por software (FFmpeg): ").append(
            try { if (androidx.media3.decoder.ffmpeg.FfmpegLibrary.isAvailable()) "disponible" else "no disponible" }
            catch (e: Throwable) { "no disponible" }
        )
        sb.append("\nSuperficie: ").append(if (aj.exoTextura) "TextureView" else "SurfaceView")
        AlertDialog.Builder(this)
            .setTitle(titulo)
            .setMessage(sb.toString())
            .setPositiveButton("Cerrar", null)
            .show()
    }

    // ---------------------------------------------------------------- mando y pantalla

    /** Al mover el ratón se muestran los controles y el botón «Opciones». */
    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_HOVER_MOVE && ev.isFromSource(InputDevice.SOURCE_MOUSE)) {
            try {
                if (!vista.isControllerFullyVisible) vista.showController()
            } catch (e: Throwable) { /* nada */ }
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN &&
            (event.keyCode == KeyEvent.KEYCODE_MENU || event.keyCode == KeyEvent.KEYCODE_INFO)
        ) {
            if (event.repeatCount == 0) opciones()
            return true
        }
        // Mando sin botón MENÚ: mantener pulsado OK abre las opciones.
        if ((event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER) &&
            event.action == KeyEvent.ACTION_DOWN && event.repeatCount > 0
        ) {
            if (event.repeatCount == 1) opciones()
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
        return vista.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)
    }

    @Suppress("DEPRECATION")
    private fun inmersivo() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) inmersivo()
    }

    // ---------------------------------------------------------------- ciclo de vida

    override fun onStart() {
        super.onStart()
        h.removeCallbacks(tickSubs)
        h.post(tickSubs)
        if (estabaReproduciendo) jugador?.play()
    }

    override fun onStop() {
        h.removeCallbacks(tickSubs)
        estabaReproduciendo = jugador?.isPlaying == true
        jugador?.pause()
        guardarPos()
        super.onStop()
    }

    override fun onDestroy() {
        h.removeCallbacks(tickSubs)
        guardarPos()
        try { vista.player = null } catch (e: Throwable) { /* nada */ }
        jugador?.release()
        jugador = null
        if (esTorrent) {
            // Salir del reproductor (no girar la pantalla ni pasar a libVLC) detiene el torrent, igual que en libVLC.
            val sv = servicio
            if (isFinishing && !saliendoAVlc && sv != null) {
                if (sv.hayGuardadoPendiente()) sv.soloDescarga() else sv.detener()
            }
            try { unbindService(conexion) } catch (e: Exception) { /* nada */ }
        }
        super.onDestroy()
    }
}
