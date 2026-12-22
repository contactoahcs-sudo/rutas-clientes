package com.rutasclientes.app

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.SupportMapFragment
import com.google.android.gms.maps.model.BitmapDescriptor
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.LatLngBounds
import com.google.android.gms.maps.model.MapColorScheme
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.gms.maps.model.PolylineOptions
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.rutasclientes.app.databinding.ActivityDiaBinding
import com.rutasclientes.app.databinding.ItemParadaBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * "Regresar el tiempo": ver una ruta como quedó un día anterior (quién se visitó, en qué orden,
 * quién faltó). Por defecto solo se ve, sin mover nada; con el botón Editar se puede corregir ese día.
 */
class DiaActivity : AppCompatActivity() {
    private lateinit var b: ActivityDiaBinding
    private lateinit var ruta: Ruta
    private var dia = 0L
    private var editando = false
    private var mapa: GoogleMap? = null
    private var encuadrar = true
    private val adaptador = Adaptador()
    private val es = Locale("es", "MX")

    /** Una fila de la lista: el cliente, su número en la ruta y lo que pasó ese día. */
    private data class Fila(val numero: Int, val p: Parada, val v: Visita?, val orden: Int)
    private var filas = listOf<Fila>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val r = Almacen.ruta(this, intent.getStringExtra("id") ?: "")
        if (r == null) { finish(); return }
        ruta = r
        b = ActivityDiaBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.toolbar.setNavigationOnClickListener { finish() }
        b.toolbar.title = ruta.nombre + if (ruta.dia > 0) " / ${Ruta.DIAS[ruta.dia]}" else ""

        val dias = Almacen.diasConActividad(ruta)
        if (dias.isEmpty()) {
            MaterialAlertDialogBuilder(this).setTitle("📅 Días anteriores")
                .setMessage("Todavía no hay días guardados en esta ruta.\n\nCada vez que marcas visitas queda el registro; al otro día (o al cerrar la ruta) aparece aquí.")
                .setPositiveButton("OK") { _, _ -> finish() }.setOnCancelListener { finish() }.show()
            return
        }
        val pedido = intent.getLongExtra("dia", 0L)
        dia = dias.firstOrNull { pedido != 0L && Almacen.mismoDia(it, pedido) } ?: dias.first()

        // Chips de fechas
        val fmtChip = SimpleDateFormat("EEE d MMM", es)
        dias.forEach { d ->
            b.fechas.addView(Chip(this).apply {
                id = View.generateViewId(); text = fmtChip.format(Date(d)).replaceFirstChar { it.uppercase() }
                isCheckable = true; isCheckedIconVisible = false; tag = d
                isChecked = d == dia
                setOnClickListener { if (dia != d) { dia = d; encuadrar = true; editando = false; pintar(animar = true) } }
            })
        }

        b.lista.layoutManager = LinearLayoutManager(this)
        b.lista.adapter = adaptador
        b.filtro.addOnButtonCheckedListener { _, _, checked -> if (checked) pintar(animar = true) }
        b.modo.setOnClickListener { alternarModo() }
        b.reporte.setOnClickListener { verReporte() }
        b.compartirFaltantes.setOnClickListener { mandarFaltantes() }

        (supportFragmentManager.findFragmentById(R.id.mapa) as SupportMapFragment).getMapAsync { m ->
            mapa = m
            m.setMapColorScheme(MapColorScheme.LIGHT)
            m.uiSettings.isMapToolbarEnabled = false
            m.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(19.5438, -96.9102), 13f))
            m.setOnMarkerClickListener { mk -> (mk.tag as? Int)?.let { i -> b.lista.smoothScrollToPosition(i) }; false }
            pintarMapa()
        }
        pintar(animar = false)
    }

    private fun alternarModo() {
        if (!editando) {
            MaterialAlertDialogBuilder(this).setTitle("✏️ Editar este día")
                .setMessage("Vas a poder cambiar las marcas de ${fechaLarga()} (visitado, no visitado o quitar la marca). " +
                    "La ruta de hoy no se toca. ¿Seguro?")
                .setPositiveButton("Editar") { _, _ -> editando = true; pintar(animar = false) }
                .setNegativeButton("Solo ver", null).show()
        } else { editando = false; pintar(animar = false) }
    }

    private fun fechaLarga() = SimpleDateFormat("EEEE d 'de' MMMM", es).format(Date(dia))

    // ---------------- datos del día ----------------
    private fun armarFilas(): List<Fila> {
        val base = ruta.paradas.mapIndexed { i, p -> i + 1 to p }
        val conVisita = base.map { (n, p) -> Triple(n, p, Almacen.visitaDelDia(p, dia)) }
        // orden en que se visitaron ese día (por la hora de la marca)
        val orden = conVisita.filter { it.third != null }.sortedBy { it.third!!.fecha }
            .mapIndexed { k, t -> t.second.id to k + 1 }.toMap()
        val todas = conVisita.map { (n, p, v) -> Fila(n, p, v, orden[p.id] ?: 0) }
        return when (b.filtro.checkedButtonId) {
            R.id.fOrden -> todas.filter { it.v != null }.sortedBy { it.orden }
            R.id.fFaltaron -> todas.filter { it.v == null || it.v.resultado == "NO_VISITADA" }
            else -> todas
        }
    }

    private fun pintar(animar: Boolean) {
        filas = armarFilas()
        val rep = Almacen.reporteHistorial(ruta, dia)
        val faltaron = rep.pendientes + rep.noVisitados
        b.toolbar.subtitle = fechaLarga().replaceFirstChar { it.uppercase() } + if (editando) " · editando" else " · solo ver"
        b.aviso.text = if (editando) "✏️ Editando ${fechaLarga()}" else "👁 Así quedó la ruta ese día"
        b.aviso.setBackgroundResource(R.drawable.fondo_vidrio)
        if (editando) b.aviso.background.mutate().setTint(Color.parseColor("#FFF4E0"))
        b.modo.text = if (editando) "Listo" else "Editar"
        b.modo.setIconResource(if (editando) R.drawable.ic_check else R.drawable.ic_editar)
        b.modo.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, if (editando) R.color.verde else R.color.azul))

        val sb = android.text.SpannableStringBuilder()
        fun parte(t: String, c: Int, negrita: Boolean = true) {
            val i = sb.length; sb.append(t)
            sb.setSpan(android.text.style.ForegroundColorSpan(c), i, sb.length, 0)
            if (negrita) sb.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), i, sb.length, 0)
        }
        parte("✓ ${rep.visitados} visitados", Color.parseColor("#1E9E4A"))
        if (rep.compraron + rep.sinCompra > 0) parte("  (🛒 ${rep.compraron})", Color.parseColor("#1E9E4A"), false)
        parte("   ✕ ${rep.noVisitados}", Color.parseColor("#C62828"))
        parte("   faltaron ${faltaron}", Color.parseColor("#C77700"))
        b.resumen.text = sb
        b.fFaltaron.text = "Faltaron ($faltaron)"
        b.compartirFaltantes.isEnabled = faltaron > 0

        adaptador.notifyDataSetChanged()
        if (animar) b.lista.scheduleLayoutAnimation()
        pintarMapa()
    }

    private fun colorDe(v: Visita?) = when {
        v == null -> Color.parseColor("#FF9F0A")                     // faltó
        v.resultado == "NO_VISITADA" -> Color.parseColor("#FF453A")
        else -> Color.parseColor("#30C463")
    }

    private fun pintarMapa() {
        val m = mapa ?: return
        m.clear()
        val todas = ruta.paradas.mapIndexed { i, p -> Triple(i, p, Almacen.visitaDelDia(p, dia)) }.filter { it.second.ubicada }
        if (todas.isEmpty()) return
        // Línea en el orden en que se visitaron ese día
        val recorrido = todas.filter { it.third != null && it.third!!.resultado != "NO_VISITADA" }.sortedBy { it.third!!.fecha }
            .map { LatLng(it.second.lat, it.second.lng) }
        if (recorrido.size > 1) m.addPolyline(PolylineOptions().addAll(recorrido).color(Color.argb(170, 47, 107, 255)).width(7f))
        todas.forEach { (i, p, v) ->
            m.addMarker(MarkerOptions().position(LatLng(p.lat, p.lng)).title("${i + 1}. ${p.nombre}")
                .snippet(textoEstado(v)).icon(icono(i + 1, colorDe(v))))?.tag = i
        }
        if (encuadrar) {
            encuadrar = false
            b.root.post {
                runCatching {
                    val pts = todas.map { LatLng(it.second.lat, it.second.lng) }
                    if (pts.size == 1) m.moveCamera(CameraUpdateFactory.newLatLngZoom(pts[0], 16f))
                    else m.moveCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.builder().apply { pts.forEach { include(it) } }.build(), 70))
                }
            }
        }
    }

    private fun icono(n: Int, c: Int): BitmapDescriptor {
        val d = resources.displayMetrics.density
        val s = (34 * d).toInt()
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.WHITE; cv.drawCircle(s / 2f, s / 2f, s / 2f - d, p)
        p.color = c; cv.drawCircle(s / 2f, s / 2f, s / 2f - 3.5f * d, p)
        p.color = Color.WHITE; p.textSize = (if (n > 99) 10 else 13) * d; p.textAlign = Paint.Align.CENTER; p.isFakeBoldText = true
        cv.drawText(n.toString(), s / 2f, s / 2f - (p.descent() + p.ascent()) / 2, p)
        return BitmapDescriptorFactory.fromBitmap(bmp)
    }

    private fun hora(t: Long) = SimpleDateFormat("HH:mm", Locale.US).format(Date(t))

    private fun textoEstado(v: Visita?): String = when {
        v == null -> "Faltó (no se marcó)"
        v.resultado == "NO_VISITADA" -> "✕ " + v.motivo.ifBlank { "No visitado" } + " · ${hora(v.fecha)}"
        v.compro == "SI" -> "🛒 Compró · ${hora(v.fecha)}"
        v.compro == "NO" -> "✓ Visitado, no compró" + (if (v.motivo.isNotBlank()) " (${v.motivo})" else "") + " · ${hora(v.fecha)}"
        else -> "✓ Visitado · ${hora(v.fecha)}"
    }

    // ---------------- lista ----------------
    private inner class Adaptador : RecyclerView.Adapter<Adaptador.VH>() {
        inner class VH(val v: ItemParadaBinding) : RecyclerView.ViewHolder(v.root)
        override fun onCreateViewHolder(p: ViewGroup, t: Int) = VH(ItemParadaBinding.inflate(LayoutInflater.from(p.context), p, false))
        override fun getItemCount() = filas.size
        override fun onBindViewHolder(h: VH, i: Int) {
            val f = filas[i]; val p = f.p; val v = f.v
            val visitado = v != null && v.resultado != "NO_VISITADA"
            h.v.numero.text = f.numero.toString()
            h.v.numero.background.mutate().setTint(colorDe(v))
            h.v.palomita.visibility = if (v != null) View.VISIBLE else View.GONE
            if (v != null) {
                h.v.palomita.setImageResource(if (visitado) R.drawable.ic_check else R.drawable.ic_cerrar)
                h.v.palomita.background.mutate().setTint(if (visitado) Color.parseColor("#1E9E4A") else Color.parseColor("#C62828"))
            }
            h.v.tarjeta.setCardBackgroundColor(when {
                v == null -> Color.parseColor("#FFF6E8")
                visitado -> Color.parseColor("#E8F8EE")
                else -> Color.parseColor("#FFECEB")
            })
            h.v.nombre.text = p.nombre
            h.v.estadoTexto.visibility = View.VISIBLE
            h.v.estadoTexto.text = (if (f.orden > 0) "${f.orden}º · " else "") + textoEstado(v)
            h.v.estadoTexto.setTextColor(when {
                v == null -> Color.parseColor("#C77700")
                !visitado -> Color.parseColor("#C62828")
                v.compro == "NO" -> Color.parseColor("#C77700")
                else -> Color.parseColor("#1E9E4A")
            })
            val extra = listOfNotNull(
                v?.takeIf { it.cambios == "SI" }?.let { "🔁 cambios: " + it.detalle.ifBlank { "sí" } },
                v?.comentario?.takeIf { it.isNotBlank() && it != v.motivo },
                p.direccion.takeIf { it.isNotBlank() })
            h.v.detalle.text = extra.joinToString(" · ")
            h.v.detalle.visibility = if (extra.isEmpty()) View.GONE else View.VISIBLE
            h.v.etiquetas.visibility = View.GONE
            val mini = Fotos.cargar(this@DiaActivity, p.id, 120)
            h.v.foto.setImageBitmap(mini); h.v.foto.visibility = if (mini != null) View.VISIBLE else View.GONE
            h.v.root.alpha = 1f

            // Solo ver: sin botones ✓ ✕ (nada se mueve). Editar: se pueden corregir.
            h.v.si.visibility = if (editando) View.VISIBLE else View.GONE
            h.v.no.visibility = if (editando) View.VISIBLE else View.GONE
            fun boton(b: android.widget.ImageView, activo: Boolean, c: Int) {
                b.background.mutate().setTint(if (activo) c else Color.parseColor("#F2F3F8"))
                b.setColorFilter(if (activo) Color.WHITE else c)
            }
            boton(h.v.si, visitado, Color.parseColor("#30C463"))
            boton(h.v.no, v?.resultado == "NO_VISITADA", Color.parseColor("#FF453A"))
            h.v.si.setOnClickListener { if (visitado) quitar(p) else Visitas.dialogo(this@DiaActivity, p) { nv -> guardar(p, nv ?: Visita()) } }
            h.v.no.setOnClickListener { if (v?.resultado == "NO_VISITADA") quitar(p) else Visitas.motivoNoVisita(this@DiaActivity, p) { nv -> guardar(p, nv) } }
            h.v.ir.setOnClickListener { navegar(p) }
            h.v.root.setOnClickListener {
                if (p.ubicada) mapa?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(p.lat, p.lng), 17f))
            }
            h.v.root.setOnLongClickListener { Visitas.historial(this@DiaActivity, p); true }
            h.v.numero.setOnLongClickListener(null)
        }
    }

    private fun guardar(p: Parada, v: Visita) {
        Almacen.editarDia(this, ruta, p, dia, v); pintar(animar = false)
        Toast.makeText(this, "Corregido: ${p.nombre}", Toast.LENGTH_SHORT).show()
    }

    private fun quitar(p: Parada) {
        MaterialAlertDialogBuilder(this).setMessage("¿Quitar la marca de ${p.nombre} de ese día? Quedará como que faltó.")
            .setPositiveButton("Quitar") { _, _ -> Almacen.editarDia(this, ruta, p, dia, null); pintar(animar = false) }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun navegar(p: Parada) {
        if (!p.ubicada) return
        val g = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("google.navigation:q=${p.lat},${p.lng}")).setPackage("com.google.android.apps.maps")
        runCatching { startActivity(g) }.onFailure {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("geo:${p.lat},${p.lng}?q=${p.lat},${p.lng}"))) }
        }
    }

    private fun nombreRuta() = ruta.nombre + if (ruta.dia > 0) " / ${Ruta.DIAS[ruta.dia]}" else ""

    private fun verReporte() {
        val texto = Almacen.reporteHistorial(ruta, dia).reporte(nombreRuta())
        MaterialAlertDialogBuilder(this).setTitle("📋 Reporte").setMessage(texto)
            .setNeutralButton("Compartir") { _, _ -> compartir(texto) }
            .setPositiveButton("Listo", null).show()
    }

    /** Lista de los que faltaron (o no se visitaron) ese día, para repasarlos otro día. */
    private fun mandarFaltantes() {
        val falt = ruta.paradas.mapIndexed { i, p -> Triple(i + 1, p, Almacen.visitaDelDia(p, dia)) }
            .filter { it.third == null || it.third!!.resultado == "NO_VISITADA" }
        if (falt.isEmpty()) return
        val texto = "📍 Faltaron en la ruta ${nombreRuta()} — ${fechaLarga()} (${falt.size}):\n\n" +
            falt.joinToString("\n") { (n, p, v) ->
                "$n. ${p.nombre}" + (if (v != null) " — ${v.motivo.ifBlank { "no visitado" }}" else "") +
                    (if (p.ubicada) "\n   https://maps.google.com/?q=${p.lat},${p.lng}" else "")
            }
        compartir(texto)
    }

    private fun compartir(texto: String) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"; putExtra(Intent.EXTRA_TEXT, texto)
        }, "Mandar"))
    }
}
