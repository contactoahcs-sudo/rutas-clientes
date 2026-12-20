package com.rutasclientes.app

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

/**
 * Importa una ruta desde un link de Google Maps (lista guardada o indicaciones con varias paradas).
 *
 * Se usan las coordenadas EXACTAS que guarda Google Maps (las mismas del link): nunca se busca la
 * dirección ni se mueve el punto. El orden de las paradas es el mismo de la lista.
 */
object GoogleMapsImport {
    data class Resultado(val nombre: String, val paradas: List<Parada>)

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true).followSslRedirects(true)
        .build()

    private const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36"

    /** Saca el primer link de Google Maps de un texto (lo que se copia o se comparte desde Maps). */
    fun buscarLink(texto: String?): String? {
        texto ?: return null
        return Regex("""https?://[^\s]+""").findAll(texto).map { it.value.trimEnd('.', ',', ')') }
            .firstOrNull { esDeMaps(it) }
    }

    fun esDeMaps(url: String) = Regex("""(maps\.app\.goo\.gl|goo\.gl/maps|google\.[a-z.]+/maps|maps\.google\.)""").containsMatchIn(url)

    /** Hace todo: abre el link corto, detecta si es lista o indicaciones y regresa las paradas. Usa internet. */
    fun importar(link: String): Resultado {
        val url = expandir(link.trim())
        idDeLista(url)?.let { return leerLista(it) }
        val porIndicaciones = leerIndicaciones(url)
        if (porIndicaciones.paradas.isNotEmpty()) return porIndicaciones
        throw IllegalArgumentException("El link no trae una lista de lugares ni una ruta con paradas.\n" +
            "En Google Maps abre la lista guardada, toca Compartir y copia ese link.")
    }

    /** Sigue el link corto (maps.app.goo.gl) hasta el link largo de google.com/maps. */
    private fun expandir(link: String): String {
        val req = Request.Builder().url(link).header("User-Agent", UA).build()
        http.newCall(req).execute().use { r -> return URLDecoder.decode(r.request.url.toString(), "UTF-8") }
    }

    private fun idDeLista(url: String): String? =
        Regex("""placelists/list/([A-Za-z0-9_-]+)""").find(url)?.groupValues?.get(1)
            ?: Regex("""!11m\d+!2s([A-Za-z0-9_-]+)""").find(url)?.groupValues?.get(1)

    // ---------------- Listas guardadas ("Guardado" en Google Maps) ----------------
    private fun leerLista(id: String): Resultado {
        val pb = "!1m4!1s$id!2e1!3m1!1e1!2e2!3e2!4i500!16b1"
        val url = "https://www.google.com/maps/preview/entitylist/getlist?authuser=0&hl=es&gl=mx&pb=" +
            java.net.URLEncoder.encode(pb, "UTF-8")
        val txt = http.newCall(Request.Builder().url(url).header("User-Agent", UA).build()).execute().use { r ->
            require(r.isSuccessful) { "Google Maps no respondió (${r.code}). Revisa que la lista sea compartida." }
            r.body!!.string()
        }
        return interpretarLista(txt)
    }

    /** Separa el JSON que regresa Google Maps para una lista. Público para poder probarlo. */
    fun interpretarLista(respuesta: String): Resultado {
        val json = respuesta.substring(respuesta.indexOf('['))
        val lista = JSONArray(json).getJSONArray(0)
        val nombre = lista.optString(4).takeIf { it.isNotBlank() && it != "null" } ?: "Ruta de Google Maps"
        val items = lista.optJSONArray(8) ?: JSONArray()
        val paradas = ArrayList<Parada>()
        for (i in 0 until items.length()) {
            val it = items.optJSONArray(i) ?: continue
            val lugar = it.optJSONArray(1) ?: continue
            val coords = lugar.optJSONArray(5) ?: continue
            val lat = coords.optDouble(2); val lng = coords.optDouble(3)
            if (lat.isNaN() || lng.isNaN()) continue
            val titulo = texto(it, 2)
            val nota = texto(it, 3)
            val dir = listOf(texto(lugar, 4), texto(lugar, 2)).firstOrNull { it.isNotBlank() && !pareceCoordenada(it) } ?: ""
            paradas += armarParada(titulo, nota, dir, lat, lng, paradas.size + 1)
        }
        require(paradas.isNotEmpty()) { "La lista está vacía o es privada. En Google Maps ponla como compartida." }
        return Resultado(nombre, paradas)
    }

    // ---------------- Indicaciones con varias paradas (/maps/dir/...) ----------------
    private fun leerIndicaciones(url: String): Resultado {
        // En el link largo cada parada con punto exacto viene como !1d<longitud>!2d<latitud>
        val puntos = Regex("""!1d(-?\d+\.\d+)!2d(-?\d+\.\d+)""").findAll(url)
            .map { it.groupValues[2].toDouble() to it.groupValues[1].toDouble() }.toList()
        val nombres = Regex("""/maps/dir/([^@?]*)""").find(url)?.groupValues?.get(1)
            ?.split('/')?.map { it.replace('+', ' ').trim() }?.filter { it.isNotBlank() } ?: emptyList()
        val paradas = ArrayList<Parada>()
        if (puntos.isNotEmpty()) {
            puntos.forEachIndexed { i, (lat, lng) ->
                val n = nombres.getOrNull(i)?.takeIf { !pareceCoordenada(it) } ?: ""
                paradas += armarParada(n, "", n, lat, lng, i + 1)
            }
        } else {
            // Paradas escritas como "19.57,-97.00" en el mismo link
            nombres.mapNotNull { coordDeTexto(it) }.forEachIndexed { i, (lat, lng) ->
                paradas += armarParada("", "", "", lat, lng, i + 1)
            }
        }
        return Resultado("Ruta de Google Maps", paradas)
    }

    // ---------------- ayudas ----------------
    private fun texto(a: JSONArray, i: Int): String =
        if (a.isNull(i)) "" else a.optString(i).trim().takeIf { it != "null" } ?: ""

    private fun armarParada(titulo: String, nota: String, dir: String, lat: Double, lng: Double, n: Int): Parada {
        val tituloGenerico = titulo.isBlank() || pareceCoordenada(titulo) ||
            titulo.equals("Pin colocado", true) || titulo.equals("Dropped pin", true)
        val nombre: String
        var notaFinal = nota
        if (!tituloGenerico) nombre = titulo
        else if (nota.isNotBlank()) {
            // La nota de la lista trae el nombre de la tienda: se usa hasta el primer punto
            val corto = nota.substringBefore(". ").trim().trimEnd('.')
            nombre = if (corto.length in 1..60) corto else nota.take(60)
            if (nombre == nota.trim().trimEnd('.')) notaFinal = ""
        } else nombre = "Punto $n"
        return Parada(nombre = nombre, lat = lat, lng = lng, direccion = dir, nota = notaFinal)
    }

    private fun pareceCoordenada(s: String) =
        s.contains('°') || coordDeTexto(s) != null

    private fun coordDeTexto(s: String): Pair<Double, Double>? {
        val m = Regex("""^\s*(-?\d{1,2}\.\d+)\s*,\s*(-?\d{1,3}\.\d+)\s*$""").find(s) ?: return null
        return m.groupValues[1].toDouble() to m.groupValues[2].toDouble()
    }
}
