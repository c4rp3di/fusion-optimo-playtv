package com.optimo.play

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Decide qué motor reproduce cada fuente y abre [ExoActivity] (Media3/ExoPlayer) cuando toca.
 *
 * Media3 solo se usa para archivos y enlaces directos de vídeo (mp4, m4v, mkv, webm, mov, 3gp). Todo lo demás
 * (torrents, Mega, listas de canales, directos HLS/TS, AVI, audio y colas de música) sigue en libVLC, que es
 * quien tiene esas funciones. Si Media3 falla o no puede decodificar algo, ExoActivity vuelve sola a libVLC.
 */
object MotorMedia3 {

    /** Extra que obliga a PlayerActivity a usar libVLC (lo pone ExoActivity al volver atrás). */
    const val EXTRA_FORZAR_VLC = "forzar_vlc"

    /** Extra que obliga a usar Media3 aunque el ajuste diga libVLC (opción del menú ⋮ del reproductor libVLC). */
    const val EXTRA_FORZAR_MEDIA3 = "forzar_media3"

    /** Extra de PlayerActivity: ExoActivity no pudo con un torrent y pide seguir con libVLC (sin reabrir el torrent). */
    const val EXTRA_CONTINUAR_TORRENT_VLC = "continuar_torrent_vlc"

    /** ¿Media3 admite un archivo con este nombre (por su extensión)? Para los archivos de un torrent. */
    fun admiteNombre(nombre: String): Boolean = extension(nombre) in EXT_VIDEO

    private val EXT_VIDEO = setOf("mp4", "m4v", "mkv", "webm", "mov", "3gp")

    private fun extension(nombre: String): String =
        nombre.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('.', "").lowercase()

    /** ¿Puede Media3 reproducir esta fuente? [ignorarAjuste] = el usuario lo ha pedido expresamente. */
    fun puede(ctx: Context, f: Fuente, ignorarAjuste: Boolean = false): Boolean {
        if (!ignorarAjuste && Ajustes(ctx).motorVideo != 0) return false
        if (f.canalUrl != null) return false
        val uri = f.uri
        val u = uri.lowercase()
        if (u.startsWith("magnet:") || MegaEnlace.esMega(uri) || Utiles.esArchivoTorrent(uri)) return false
        if (u.startsWith(Biblioteca.PREFIJO)) return false
        return when {
            u.startsWith("http://") || u.startsWith("https://") || u.startsWith("file:") ->
                extension(uri) in EXT_VIDEO
            u.startsWith("content:") -> {
                val tipo = try { ctx.contentResolver.getType(Uri.parse(uri)) ?: "" } catch (e: Exception) { "" }
                if (tipo.startsWith("audio/") || tipo.contains("mpegurl", true) || tipo.contains("bittorrent", true) ||
                    tipo.contains("dash", true)
                ) false
                else extension(Utiles.nombreDe(ctx, uri)) in EXT_VIDEO
            }
            else -> false
        }
    }

    /** Abre la fuente en Media3. El permiso de lectura de un content:// viaja con el intent. */
    fun intent(ctx: Context, f: Fuente): Intent {
        val i = Intent(ctx, ExoActivity::class.java)
        i.action = Intent.ACTION_VIEW
        i.data = Uri.parse(f.uri)
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.putExtra("title", f.titulo)
        f.referer?.let { i.putExtra("referer", it) }
        f.ua?.let { i.putExtra("user_agent", it) }
        return i
    }
}
