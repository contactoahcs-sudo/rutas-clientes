package com.rutasclientes.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class Estado { PENDIENTE, VISITADA, NO_VISITADA }

data class Parada(
    val id: String = UUID.randomUUID().toString(),
    var nombre: String,
    var lat: Double,
    var lng: Double,
    var direccion: String = "",
    var telefono: String = "",
    var nota: String = "",
    var estado: Estado = Estado.PENDIENTE,
    var marcadaEn: Long = 0L,
    var visitas: Int = 0,               // prospectos: cuántas veces se le ha visitado
    val etiquetas: MutableList<String> = mutableListOf(),   // ids de Etiqueta
    val historial: MutableList<Visita> = mutableListOf(),   // registro de visitas (cambios / comentarios)
) {
    /** false = cliente importado sin coordenadas: se ubica al llegar ("Ubicar aquí"). */
    val ubicada get() = !lat.isNaN() && !lng.isNaN()

    fun toJson() = JSONObject()
        .put("id", id).put("nombre", nombre)
        .apply { if (ubicada) put("lat", lat).put("lng", lng) }
        .put("direccion", direccion).put("telefono", telefono).put("nota", nota)
        .put("estado", estado.name).put("marcadaEn", marcadaEn).put("visitas", visitas)
        .put("etiquetas", JSONArray(etiquetas))
        .put("historial", JSONArray().apply { historial.forEach { put(it.toJson()) } })

    companion object {
        fun fromJson(o: JSONObject) = Parada(
            id = o.optString("id", UUID.randomUUID().toString()),
            nombre = o.optString("nombre"),
            lat = o.optDouble("lat"), lng = o.optDouble("lng"),
            direccion = o.optString("direccion"), telefono = o.optString("telefono"),
            nota = o.optString("nota"),
            estado = runCatching { Estado.valueOf(o.optString("estado")) }.getOrDefault(Estado.PENDIENTE),
            marcadaEn = o.optLong("marcadaEn"),
            visitas = o.optInt("visitas"),
            etiquetas = o.optJSONArray("etiquetas")?.let { a -> (0 until a.length()).map { a.getString(it) }.toMutableList() } ?: mutableListOf(),
            historial = o.optJSONArray("historial")?.let { a -> (0 until a.length()).map { Visita.fromJson(a.getJSONObject(it)) }.toMutableList() } ?: mutableListOf(),
        )
    }
}

/** Una línea del reporte del día: qué pasó con cada cliente. */
data class FilaReporte(
    val numero: Int, val nombre: String,
    val resultado: String,          // COMPRO | SIN_COMPRA | VISITADO | NO_VISITADA | SIN_MARCAR
    val motivo: String = "", val cambios: String = "", val detalle: String = "", val comentario: String = "",
) {
    fun toJson() = JSONObject().put("n", numero).put("nombre", nombre).put("resultado", resultado)
        .put("motivo", motivo).put("cambios", cambios).put("detalle", detalle).put("comentario", comentario)
    fun texto(): String {
        val r = when (resultado) {
            "COMPRO" -> "🛒 Compró"
            "SIN_COMPRA" -> "🙅 No compró" + if (motivo.isNotBlank()) " ($motivo)" else ""
            "VISITADO" -> "✓ Visitado"
            "NO_VISITADA" -> "✕ No visitado" + if (motivo.isNotBlank()) " ($motivo)" else ""
            else -> "· Sin marcar"
        }
        val extra = listOfNotNull(
            if (cambios == "SI") "cambios: " + detalle.ifBlank { "sí" } else null,
            comentario.takeIf { it.isNotBlank() })
        return "$numero. $nombre — $r" + if (extra.isNotEmpty()) " · " + extra.joinToString(" · ") else ""
    }
    companion object {
        fun fromJson(o: JSONObject) = FilaReporte(o.optInt("n"), o.optString("nombre"), o.optString("resultado"),
            o.optString("motivo"), o.optString("cambios"), o.optString("detalle"), o.optString("comentario"))
    }
}

/** Reporte de un día de ruta cerrado (para ver día a día / semana a semana cómo va). */
data class Recorrido(val fecha: Long, val total: Int, val visitados: Int, val noVisitados: Int,
                     val filas: List<FilaReporte> = emptyList()) {
    val pendientes get() = (total - visitados - noVisitados).coerceAtLeast(0)
    val compraron get() = filas.count { it.resultado == "COMPRO" }
    val sinCompra get() = filas.count { it.resultado == "SIN_COMPRA" }
    fun toJson() = JSONObject().put("fecha", fecha).put("total", total).put("visitados", visitados).put("noVisitados", noVisitados)
        .put("filas", JSONArray().apply { filas.forEach { put(it.toJson()) } })

    /** Resumen de una línea. */
    fun resumen() = "✓ $visitados" + (if (filas.isNotEmpty()) " (🛒 $compraron compraron)" else "") + "  ✕ $noVisitados  · sin marcar $pendientes"

    /** Reporte completo para leer o mandar por WhatsApp. */
    fun reporte(nombreRuta: String): String {
        val f = java.text.SimpleDateFormat("EEEE d 'de' MMMM yyyy", java.util.Locale("es", "MX")).format(java.util.Date(fecha))
        val sb = StringBuilder("📋 Ruta $nombreRuta — $f\n\n")
        sb.append("Clientes: $total\n✓ Visitados: $visitados\n")
        if (filas.isNotEmpty()) sb.append("   🛒 Compraron: $compraron\n   🙅 No compraron: $sinCompra\n")
        sb.append("✕ No visitados: $noVisitados\n")
        val motivos = filas.filter { it.resultado == "NO_VISITADA" }.groupingBy { it.motivo.ifBlank { "sin motivo" } }.eachCount()
        motivos.forEach { (m, c) -> sb.append("   • $m: $c\n") }
        sb.append("· Sin marcar: $pendientes\n")
        val cambios = filas.count { it.cambios == "SI" }
        if (cambios > 0) sb.append("🔁 Pidieron cambios: $cambios\n")
        if (filas.isNotEmpty()) sb.append("\n").append(filas.joinToString("\n") { it.texto() })
        return sb.toString()
    }
    companion object {
        fun fromJson(o: JSONObject) = Recorrido(o.optLong("fecha"), o.optInt("total"), o.optInt("visitados"), o.optInt("noVisitados"),
            o.optJSONArray("filas")?.let { a -> (0 until a.length()).map { FilaReporte.fromJson(a.getJSONObject(it)) } } ?: emptyList())
    }
}

data class Ruta(
    val id: String = UUID.randomUUID().toString(),
    var nombre: String,
    var dia: Int,                       // 1 = lunes ... 7 = domingo, 0 = sin día
    val paradas: MutableList<Parada> = mutableListOf(),
    val recorridos: MutableList<Recorrido> = mutableListOf(),   // historial semana a semana
) {
    val visitadas get() = paradas.count { it.estado == Estado.VISITADA }
    val noVisitadas get() = paradas.count { it.estado == Estado.NO_VISITADA }
    val pendientes get() = paradas.count { it.estado == Estado.PENDIENTE }
    val sinUbicar get() = paradas.count { !it.ubicada }

    fun toJson() = JSONObject().put("id", id).put("nombre", nombre).put("dia", dia)
        .put("paradas", JSONArray().apply { paradas.forEach { put(it.toJson()) } })
        .put("recorridos", JSONArray().apply { recorridos.forEach { put(it.toJson()) } })

    companion object {
        val DIAS = listOf("Sin día", "Lunes", "Martes", "Miércoles", "Jueves", "Viernes", "Sábado", "Domingo")
        fun fromJson(o: JSONObject): Ruta {
            val arr = o.optJSONArray("paradas") ?: JSONArray()
            return Ruta(
                id = o.optString("id"), nombre = o.optString("nombre"), dia = o.optInt("dia"),
                paradas = (0 until arr.length()).map { Parada.fromJson(arr.getJSONObject(it)) }.toMutableList(),
                recorridos = o.optJSONArray("recorridos")?.let { a -> (0 until a.length()).map { Recorrido.fromJson(a.getJSONObject(it)) }.toMutableList() } ?: mutableListOf(),
            )
        }
    }
}

/** Guarda todas las rutas en un archivo JSON dentro del teléfono (sin internet). */
object Almacen {
    private const val ARCHIVO = "rutas.json"
    /** Lista especial: tiendas por convencer. No es una ruta del día. */
    const val PROSPECTOS = "__prospectos__"

    fun prospectos(ctx: Context): Ruta = ruta(ctx, PROSPECTOS)
        ?: Ruta(id = PROSPECTOS, nombre = "Prospectos", dia = 0).also { rutas(ctx).add(it); guardar(ctx) }

    /** Rutas de verdad (sin la lista de prospectos). */
    fun rutasDelDia(ctx: Context) = rutas(ctx).filter { it.id != PROSPECTOS }

    /** Pasa un prospecto a una ruta como cliente (al final). */
    fun hacerCliente(ctx: Context, p: Parada, destino: Ruta) {
        prospectos(ctx).paradas.remove(p)
        p.estado = Estado.PENDIENTE; p.marcadaEn = 0
        destino.paradas.add(p)
        guardar(ctx)
    }
    private var cache: MutableList<Ruta>? = null

    private fun file(ctx: Context) = File(ctx.filesDir, ARCHIVO)

    fun rutas(ctx: Context): MutableList<Ruta> {
        cache?.let { return it }
        val f = file(ctx)
        val lista = if (f.exists()) runCatching {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { Ruta.fromJson(arr.getJSONObject(it)) }.toMutableList()
        }.getOrElse { mutableListOf() } else mutableListOf()
        unirRepetidos(lista)
        cache = lista
        return lista
    }

    /**
     * Un cliente que se visita varios días está en varias rutas con el mismo id.
     * Aquí se hace que sea el MISMO objeto en todas (misma foto, etiquetas, historial, datos).
     */
    private fun unirRepetidos(lista: List<Ruta>) {
        val vistos = HashMap<String, Parada>()
        lista.forEach { r ->
            for (i in r.paradas.indices) {
                val p = r.paradas[i]
                val ya = vistos[p.id]
                if (ya == null) vistos[p.id] = p else r.paradas[i] = ya
            }
        }
    }

    /** Rutas (con día) en las que está este cliente. */
    fun rutasDe(ctx: Context, p: Parada) = rutasDelDia(ctx).filter { r -> r.paradas.any { it === p || it.id == p.id } }

    /** Días de la semana (1..7) en que se visita a este cliente. */
    fun diasDe(ctx: Context, p: Parada) = rutasDe(ctx, p).map { it.dia }.filter { it > 0 }.distinct().sorted()

    /** Agrega el cliente a la ruta de ese día (si no hay, la crea con el nombre del día). */
    fun agregarEnDia(ctx: Context, p: Parada, dia: Int): Ruta {
        val r = rutasDelDia(ctx).firstOrNull { it.dia == dia }
            ?: Ruta(nombre = Ruta.DIAS[dia], dia = dia).also { rutas(ctx).add(it) }
        if (r.paradas.none { it.id == p.id }) r.paradas.add(p)
        return r
    }

    fun quitarDeDia(ctx: Context, p: Parada, dia: Int) =
        rutasDelDia(ctx).filter { it.dia == dia }.forEach { r -> r.paradas.removeAll { it.id == p.id } }

    fun ruta(ctx: Context, id: String) = rutas(ctx).firstOrNull { it.id == id }

    // ---------- Reinicio de visitas (semana a semana) ----------
    private val fmtDia = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
    fun mismoDia(a: Long, b: Long) = fmtDia.format(java.util.Date(a)) == fmtDia.format(java.util.Date(b))

    // ---------- Días anteriores (se arman con el registro de visitas de cada cliente) ----------
    /** Inicio del día (00:00) de una fecha. */
    fun inicioDia(t: Long): Long = java.util.Calendar.getInstance().apply {
        timeInMillis = t; set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** 1 = lunes … 7 = domingo */
    fun diaSemana(t: Long): Int = ((java.util.Calendar.getInstance().apply { timeInMillis = t }.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7) + 1

    /** Días en que hubo actividad en esta ruta (más reciente primero). Hoy solo aparece si ya se cerró la ruta. */
    fun diasConActividad(r: Ruta): List<Long> {
        val conteo = HashMap<Long, Int>()
        r.paradas.forEach { p -> p.historial.forEach { v -> val d = inicioDia(v.fecha); conteo[d] = (conteo[d] ?: 0) + 1 } }
        r.recorridos.forEach { conteo.putIfAbsent(inicioDia(it.fecha), 0) }
        val hoy = inicioDia(System.currentTimeMillis())
        val abiertaHoy = r.paradas.any { it.estado != Estado.PENDIENTE && mismoDia(it.marcadaEn, hoy) }
        return conteo.filter { (d, n) ->
            if (d == hoy && abiertaHoy) false
            else r.recorridos.any { mismoDia(it.fecha, d) } || r.dia == 0 || diaSemana(d) == r.dia || n >= 3
        }.keys.sortedDescending()
    }

    /** Lo que pasó con este cliente ese día (la última marca del día), o null si faltó. */
    fun visitaDelDia(p: Parada, dia: Long): Visita? = p.historial.lastOrNull { mismoDia(it.fecha, dia) }

    /** Reporte de un día armado con el registro de visitas (sirve también para días ya cerrados). */
    fun reporteHistorial(r: Ruta, dia: Long): Recorrido {
        val filas = r.paradas.mapIndexed { i, p ->
            val v = visitaDelDia(p, dia)
            val res = when {
                v == null -> "SIN_MARCAR"
                v.resultado == "NO_VISITADA" -> "NO_VISITADA"
                v.compro == "SI" -> "COMPRO"
                v.compro == "NO" -> "SIN_COMPRA"
                else -> "VISITADO"
            }
            FilaReporte(i + 1, p.nombre, res, v?.motivo ?: "", v?.cambios ?: "", v?.detalle ?: "",
                v?.comentario?.takeIf { res != "NO_VISITADA" || it != v.motivo } ?: "")
        }
        val guardado = r.recorridos.lastOrNull { mismoDia(it.fecha, dia) }
        return Recorrido(guardado?.fecha ?: (dia + 12 * 3600_000L), r.paradas.size,
            filas.count { it.resultado in listOf("COMPRO", "SIN_COMPRA", "VISITADO") },
            filas.count { it.resultado == "NO_VISITADA" }, filas)
    }

    /**
     * Corrige lo que pasó con un cliente un día anterior. [v] null = quitar la marca (faltó).
     * Si ese día ya tenía reporte guardado, se vuelve a armar.
     */
    fun editarDia(ctx: Context, r: Ruta, p: Parada, dia: Long, v: Visita?) {
        val previa = visitaDelDia(p, dia)
        p.historial.removeAll { mismoDia(it.fecha, dia) }
        if (v != null) {
            // misma hora que tenía; si no tenía, la hora actual pero en ese día
            val hora = previa?.fecha ?: (dia + (System.currentTimeMillis() - inicioDia(System.currentTimeMillis())))
            p.historial.add(v.copy(fecha = hora))
            p.historial.sortBy { it.fecha }
        }
        val i = r.recorridos.indexOfFirst { mismoDia(it.fecha, dia) }
        if (i >= 0) r.recorridos[i] = reporteHistorial(r, dia)
        guardar(ctx)
    }

    /** Reporte del día [fecha]: qué pasó con cada cliente según su marca y la visita registrada ese día. */
    fun reporteDe(r: Ruta, fecha: Long): Recorrido {
        val filas = r.paradas.mapIndexed { i, p ->
            val marcadaEseDia = p.estado != Estado.PENDIENTE && mismoDia(p.marcadaEn, fecha)
            val v = if (marcadaEseDia) p.historial.lastOrNull { mismoDia(it.fecha, fecha) } else null
            val res = when {
                !marcadaEseDia -> "SIN_MARCAR"
                p.estado == Estado.NO_VISITADA -> "NO_VISITADA"
                v?.compro == "SI" -> "COMPRO"
                v?.compro == "NO" -> "SIN_COMPRA"
                else -> "VISITADO"
            }
            FilaReporte(i + 1, p.nombre, res, v?.motivo ?: "", v?.cambios ?: "", v?.detalle ?: "",
                v?.comentario?.takeIf { res != "NO_VISITADA" || it != v.motivo } ?: "")
        }
        return Recorrido(fecha, r.paradas.size, filas.count { it.resultado in listOf("COMPRO", "SIN_COMPRA", "VISITADO") },
            filas.count { it.resultado == "NO_VISITADA" }, filas)
    }

    /** Guarda el reporte de hoy en el historial de la ruta (reemplaza el de hoy si ya había). */
    private fun anotarRecorrido(r: Ruta, fecha: Long) {
        val marcadas = r.paradas.filter { it.estado != Estado.PENDIENTE }
        if (marcadas.isEmpty()) return
        val rep = reporteDe(r, fecha)
        r.recorridos.removeAll { mismoDia(it.fecha, fecha) }
        r.recorridos.add(rep)
        r.recorridos.sortBy { it.fecha }
        while (r.recorridos.size > 104) r.recorridos.removeAt(0)   // ~2 años
    }

    /** Termina la ruta de hoy: guarda el resumen y deja todo listo (sin verdes) para la próxima vez. */
    fun finalizar(ctx: Context, r: Ruta): Recorrido? {
        anotarRecorrido(r, System.currentTimeMillis())
        r.paradas.forEach { it.estado = Estado.PENDIENTE; it.marcadaEn = 0 }
        guardar(ctx)
        return r.recorridos.lastOrNull()
    }

    /** Solo quita las marcas ✓ ✕ (sin guardar resumen). */
    fun reiniciar(ctx: Context, r: Ruta) {
        r.paradas.forEach { it.estado = Estado.PENDIENTE; it.marcadaEn = 0 }
        guardar(ctx)
    }

    /**
     * Si la ruta tiene marcas de un día anterior (ej. el sábado pasado), guarda su resumen
     * y la deja en blanco para hoy. El registro de cada cliente (historial) no se toca.
     * @return el resumen guardado, o null si no hubo nada que reiniciar.
     */
    fun reiniciarSiOtroDia(ctx: Context, r: Ruta): Recorrido? {
        if (r.id == PROSPECTOS) return null
        val ahora = System.currentTimeMillis()
        val viejas = r.paradas.filter { it.estado != Estado.PENDIENTE && !mismoDia(it.marcadaEn, ahora) }
        if (viejas.isEmpty()) return null
        val fecha = viejas.maxOf { it.marcadaEn }
        // Resumen de ese día solo con las marcas de ese día (un cliente de varios días pudo marcarse en otra ruta)
        val delDia = r.paradas.filter { it.estado != Estado.PENDIENTE && mismoDia(it.marcadaEn, fecha) }
        var resumen: Recorrido? = null
        if (r.recorridos.none { mismoDia(it.fecha, fecha) } && delDia.isNotEmpty()) {
            resumen = reporteDe(r, fecha)
            r.recorridos.add(resumen); r.recorridos.sortBy { it.fecha }
            while (r.recorridos.size > 104) r.recorridos.removeAt(0)
        }
        viejas.forEach { it.estado = Estado.PENDIENTE; it.marcadaEn = 0 }
        guardar(ctx)
        return resumen ?: r.recorridos.lastOrNull()
    }

    /** Al abrir la app: todas las rutas con marcas viejas quedan en blanco. */
    fun reiniciarTodasSiOtroDia(ctx: Context) = rutasDelDia(ctx).forEach { reiniciarSiOtroDia(ctx, it) }

    fun guardar(ctx: Context) {
        unirRepetidos(rutas(ctx))
        val arr = JSONArray().apply { rutas(ctx).forEach { put(it.toJson()) } }
        val tmp = File(ctx.filesDir, "$ARCHIVO.tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(file(ctx))
    }

    /** Respaldo completo (todas las rutas) como texto JSON. */
    /** Respaldo completo: todas las rutas, prospectos y fotos de fachada en un solo archivo. */
    fun respaldo(ctx: Context): String {
        val fotos = JSONObject()
        rutas(ctx).flatMap { it.paradas }.forEach { p -> Fotos.aTexto(ctx, p.id)?.let { fotos.put(p.id, it) } }
        return JSONObject().put("app", "MisRutas").put("formato", 2).put("respaldo", true)
            .put("rutas", JSONArray().apply { rutas(ctx).forEach { put(it.toJson()) } })
            .put("fotos", fotos).put("etiquetas", Etiquetas.aJson(ctx)).toString()
    }

    // ---------- Compartir rutas entre teléfonos con Mis Rutas ----------
    /** Archivo que se manda por WhatsApp/Drive; Mis Rutas lo reconoce por "app":"MisRutas". */
    fun paquete(ctx: Context, r: Ruta): String {
        val fotos = JSONObject()
        r.paradas.forEach { p -> Fotos.aTexto(ctx, p.id)?.let { fotos.put(p.id, it) } }
        return JSONObject().put("app", "MisRutas").put("formato", 2)
            .put("rutas", JSONArray().put(r.toJson())).put("fotos", fotos)
            .put("etiquetas", Etiquetas.aJson(ctx)).toString()
    }

    /** Lee un paquete compartido o un respaldo (y guarda sus fotos). Lanza error si no es de Mis Rutas. */
    fun leerPaquete(ctx: Context, texto: String): List<Ruta> {
        val t = texto.trim().removePrefix("\uFEFF")
        val arr = if (t.startsWith("[")) JSONArray(t) else {
            val o = JSONObject(t)
            require(o.optString("app") == "MisRutas") { "No es un archivo de Mis Rutas" }
            Etiquetas.mezclar(ctx, o.optJSONArray("etiquetas"))
            o.optJSONObject("fotos")?.let { f -> f.keys().forEach { id -> Fotos.desdeTexto(ctx, id, f.getString(id)) } }
            o.getJSONArray("rutas")
        }
        return (0 until arr.length()).map { Ruta.fromJson(arr.getJSONObject(it)) }
    }

    /**
     * Guarda una ruta recibida de otro teléfono. Las marcas ✓ ✕ se limpian.
     * @param comoCopia true = si ya existe, se guarda aparte en lugar de reemplazarla.
     */
    fun recibir(ctx: Context, r: Ruta, comoCopia: Boolean): Ruta {
        r.paradas.forEach { it.estado = Estado.PENDIENTE; it.marcadaEn = 0 }
        val lista = rutas(ctx)
        if (r.id == PROSPECTOS) {           // prospectos: se suman los que falten
            val mios = prospectos(ctx)
            r.paradas.filter { n -> mios.paradas.none { it.id == n.id } }.forEach { mios.paradas.add(it) }
            guardar(ctx); return mios
        }
        val final = if (comoCopia && lista.any { it.id == r.id })
            Ruta(nombre = r.nombre + " (recibida)", dia = r.dia, paradas = r.paradas) else r
        lista.removeAll { it.id == final.id }
        lista.add(final); guardar(ctx)
        return final
    }

    fun restaurar(ctx: Context, texto: String): Int {
        val nuevas = leerPaquete(ctx, texto)
        val lista = rutas(ctx)
        nuevas.forEach { n -> lista.removeAll { it.id == n.id }; lista.add(n) }
        guardar(ctx)
        return nuevas.size
    }
}
