package com.rutasclientes.app

import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.location.Geocoder
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.SupportMapFragment
import com.google.android.gms.maps.model.BitmapDescriptor
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.LatLngBounds
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.gms.maps.model.PolylineOptions
import com.google.android.material.snackbar.Snackbar
import com.rutasclientes.app.databinding.ActivityRutaBinding
import com.rutasclientes.app.databinding.ItemParadaBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.Locale

class RutaActivity : AppCompatActivity() {
    private lateinit var b: ActivityRutaBinding
    private lateinit var ruta: Ruta
    private var mapa: GoogleMap? = null
    private var miPos: LatLng? = null
    private var esperandoToque = false
    private var ubicando: Parada? = null
    private var moviendo: Parada? = null    // negocio cuyo punto se está corrigiendo
    private var filtro: String? = null      // id de etiqueta resaltada (las demás se ven tenues)
    private val esProspectos get() = ruta.id == Almacen.PROSPECTOS
    private val MORADO = Color.parseColor("#AF52DE")   // cliente que se está ubicando tocando el mapa
    private var primerEncuadre = true
    private val adaptador = Adaptador()
    private val ubic by lazy { LocationServices.getFusedLocationProviderClient(this) }

    private val callbackUbic = object : LocationCallback() {
        override fun onLocationResult(r: LocationResult) {
            r.lastLocation?.let { miPos = LatLng(it.latitude, it.longitude) }
        }
    }

    private val pedirPermiso = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (tienePermiso()) activarUbicacion()
        else Toast.makeText(this, "Sin permiso de ubicación no puedo mostrar dónde estás", Toast.LENGTH_LONG).show()
    }

    private val importar = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { importarDe(it) } }
    // ---- fotos de fachada ----
    private var fotoPara: String? = null          // id del cliente/prospecto al que va la foto
    private var fotoTemporal: Uri? = null
    private val tomarFotoLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val u = fotoTemporal
        if (ok && u != null) guardarFoto(u)
    }
    private val elegirFotoLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { u -> u?.let { guardarFoto(it) } }

    private val exportar = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        uri ?: return@registerForActivityResult
        contentResolver.openOutputStream(uri)?.use { it.write(Archivos.csv(ruta).toByteArray()) }
        Toast.makeText(this, "Exportado. Se abre con Excel o Google Sheets.", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val r = Almacen.ruta(this, intent.getStringExtra("id") ?: "")
        if (r == null) { finish(); return }
        ruta = r
        b = ActivityRutaBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.toolbar.setNavigationOnClickListener { finish() }
        b.toolbar.inflateMenu(R.menu.ruta)
        b.toolbar.setOnMenuItemClickListener { menu(it.itemId); true }
        if (r.id == Almacen.PROSPECTOS) {
            listOf(R.id.nuevoDia, R.id.historialRuta).forEach { b.toolbar.menu.findItem(it)?.isVisible = false }
            b.cerrarRuta.visibility = View.GONE
        }
        b.cerrarRuta.setOnClickListener { it.vibrar(); cerrarRuta() }
        b.diasAnteriores.setOnClickListener { abrirDias() }
        if (r.id == Almacen.PROSPECTOS) b.diasAnteriores.visibility = View.GONE
        titulo()
        // Semana nueva: si las marcas son de otro día, se guardan en el historial y la ruta queda en blanco.
        val reinicio = Almacen.reiniciarSiOtroDia(this, ruta)
        if (reinicio != null) b.root.postDelayed({
            Snackbar.make(b.root, "↺ Visitas reiniciadas para hoy · La vez pasada (${Visitas.fecha(reinicio.fecha)}): ✓ ${reinicio.visitados}  ✕ ${reinicio.noVisitados}", Snackbar.LENGTH_LONG)
                .setAction("Ver ese día") { abrirDias(reinicio.fecha) }.show()
        }, 600)

        b.lista.layoutManager = LinearLayoutManager(this)
        b.lista.adapter = adaptador
        arrastrarParaReordenar()

        // Agregar puntos con un toque (debajo del mapa)
        b.btnAqui.setOnClickListener { it.vibrar(); guardarAqui() }
        b.btnTocar.setOnClickListener { it.vibrar(); alternarTocar() }
        b.btnBuscar.setOnClickListener { buscarDireccion() }
        b.cancelarMover.setOnClickListener { terminarMover() }
        b.guardarMover.setOnClickListener {
            val p = moviendo; val m = mapa
            if (p != null && m != null) { val pos = m.cameraPosition.target; terminarMover(); fijarUbicacion(p, pos); ofrecerDireccion(p, pos) }
        }
        b.optimizar.setOnClickListener { optimizar() }
        b.siguiente.setOnClickListener {
            val sig = ruta.paradas.firstOrNull { it.estado == Estado.PENDIENTE }
            if (sig == null) {
                if (ruta.visitadas + ruta.noVisitadas > 0) cerrarRuta(terminada = true)
                else Toast.makeText(this, "Agrega clientes con «Guardar aquí» o «Tocar mapa»", Toast.LENGTH_SHORT).show()
            } else navegar(sig)
        }

        (supportFragmentManager.findFragmentById(R.id.mapa) as SupportMapFragment).getMapAsync { m ->
            mapa = m
            m.setMapColorScheme(com.google.android.gms.maps.model.MapColorScheme.LIGHT)
            m.uiSettings.isZoomControlsEnabled = true
            m.uiSettings.isMapToolbarEnabled = false
            m.setOnMapLongClickListener { p -> nuevaParadaEn(p) }
            m.setOnMapClickListener { p ->
                if (moviendo != null) { m.animateCamera(CameraUpdateFactory.newLatLng(p)); return@setOnMapClickListener }
                if (!esperandoToque) return@setOnMapClickListener
                salirModoTocar()
                val u = ubicando
                if (u != null) { ubicando = null; fijarUbicacion(u, p) } else nuevaParadaEn(p)
            }
            m.setOnMarkerClickListener { mk ->
                when (val t = mk.tag) {
                    is Int -> { b.lista.smoothScrollToPosition(t); false }
                    is Parada -> { mk.showInfoWindow(); opcionesProspecto(t); true }
                    else -> false
                }
            }
            m.setInfoWindowAdapter(VentanaConFoto())
            m.setOnInfoWindowClickListener { mk ->
                val p = (mk.tag as? Parada) ?: (mk.tag as? Int)?.let { ruta.paradas.getOrNull(it) }
                p?.let { if (Fotos.tiene(this, it.id)) verFoto(it) else pedirFoto(it) }
            }
            m.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(19.5438, -96.9102), 13f)) // Xalapa
            if (tienePermiso()) activarUbicacion()
            else pedirPermiso.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            pintar()
        }
        pintar()
    }

    override fun onPause() { super.onPause(); ubic.removeLocationUpdates(callbackUbic) }
    override fun onResume() { super.onResume(); if (tienePermiso() && mapa != null) activarUbicacion() }

    private fun titulo() {
        if (esProspectos) { b.toolbar.title = "★ Prospectos por convencer"; return }
        b.toolbar.title = ruta.nombre + if (ruta.dia > 0) " / ${Ruta.DIAS[ruta.dia]}" else ""
    }

    private fun tienePermiso() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun activarUbicacion() {
        mapa?.isMyLocationEnabled = true
        ubic.lastLocation.addOnSuccessListener { it?.let { l -> if (miPos == null) miPos = LatLng(l.latitude, l.longitude) } }
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 5000).setMinUpdateDistanceMeters(5f).build()
        ubic.requestLocationUpdates(req, callbackUbic, Looper.getMainLooper())
    }

    @SuppressLint("MissingPermission")
    private fun conUbicacionActual(accion: (LatLng?) -> Unit) {
        if (!tienePermiso()) { accion(miPos); return }
        ubic.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
            .addOnSuccessListener { l -> if (l != null) miPos = LatLng(l.latitude, l.longitude); accion(miPos) }
            .addOnFailureListener { accion(miPos) }
    }

    // ---------------- mapa y lista ----------------
    private fun pintar() {
        adaptador.notifyDataSetChanged()
        val total = ruta.paradas.size
        if (esProspectos) {
            b.conteo.text = "★ $total prospectos  ·  ✓ = pasé hoy  ·  mantén presionado → ya es cliente"
            b.avance.visibility = View.GONE
        } else {
            b.conteo.text = resumenColores(total)
            b.avance.visibility = if (total > 0) View.VISIBLE else View.GONE
            b.avance.max = maxOf(1, total)
            b.avance.setProgressCompat(ruta.visitadas + ruta.noVisitadas, true)
        }
        val terminada = !esProspectos && total > 0 && ruta.pendientes == 0
        b.siguiente.text = if (terminada) "Cerrar ruta" else "Ir a la siguiente"
        b.siguiente.setIconResource(if (terminada) R.drawable.ic_bandera else R.drawable.ic_navegar)
        b.siguiente.backgroundTintList = android.content.res.ColorStateList.valueOf(
            ContextCompat.getColor(this, if (terminada) R.color.verde else R.color.texto))
        val m = mapa ?: return
        m.clear()
        // Prospectos (tiendas por convencer) en morado en el mapa de cada ruta
        if (!esProspectos) Almacen.prospectos(this).paradas.filter { it.ubicada && it !== moviendo }.forEach { p ->
            m.addMarker(MarkerOptions().position(LatLng(p.lat, p.lng)).title("★ ${p.nombre} (prospecto)")
                .snippet("Visitas: ${p.visitas}" + if (p.nota.isNotBlank()) " · ${p.nota}" else "")
                .icon(icono(0, Estado.PENDIENTE, prospecto = true)))?.tag = p
        }
        val puntos = ruta.paradas.filter { it.ubicada }.map { LatLng(it.lat, it.lng) }
        if (puntos.isEmpty()) return
        if (!esProspectos) m.addPolyline(PolylineOptions().addAll(puntos).color(Color.argb(150, 242, 140, 40)).width(6f))
        ruta.paradas.forEachIndexed { i, p ->
            if (p.ubicada && p !== moviendo) m.addMarker(MarkerOptions().position(LatLng(p.lat, p.lng)).title("${i + 1}. ${p.nombre}")
                .snippet(p.direccion.ifBlank { p.nota }).icon(icono(i + 1, p.estado, esProspectos))
                .alpha(if (filtro != null && filtro !in p.etiquetas) 0.25f else 1f))?.tag = i
        }
        if (primerEncuadre) {
            primerEncuadre = false
            b.root.post {
                runCatching {
                    if (puntos.size == 1) m.moveCamera(CameraUpdateFactory.newLatLngZoom(puntos[0], 16f))
                    else m.moveCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.builder().apply { puntos.forEach { include(it) } }.build(), 80))
                }
            }
        }
    }

    private fun color(e: Estado) = when (e) {
        Estado.PENDIENTE -> Color.parseColor("#2F6BFF")
        Estado.VISITADA -> Color.parseColor("#30C463")
        Estado.NO_VISITADA -> Color.parseColor("#FF453A")
    }

    /** "36 paradas  ✓ 12  ✕ 1  faltan 23  · 18.4 km" con cada número en su color. */
    private fun resumenColores(total: Int): CharSequence {
        val sb = android.text.SpannableStringBuilder()
        fun parte(t: String, c: Int? = null, negrita: Boolean = false) {
            val ini = sb.length; sb.append(t)
            if (c != null) sb.setSpan(android.text.style.ForegroundColorSpan(c), ini, sb.length, 0)
            if (negrita) sb.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), ini, sb.length, 0)
        }
        parte("$total paradas", negrita = true)
        parte("   ✓ ${ruta.visitadas}", color(Estado.VISITADA), true)
        parte("   ✕ ${ruta.noVisitadas}", color(Estado.NO_VISITADA), true)
        parte("   faltan ${ruta.pendientes}", color(Estado.PENDIENTE), true)
        if (ruta.sinUbicar > 0) parte("   📍 sin ubicar ${ruta.sinUbicar}", Color.parseColor("#FF9F0A"))
        if (total > 0) parte("   ·  ${"%.1f".format(Optimizador.longitudKm(ruta.paradas, null))} km", Color.parseColor("#6E6E73"))
        return sb
    }

    private fun View.vibrar() = performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)

    /** Animación "pop" del número cuando cambia de color. */
    private fun View.pop() {
        animate().cancel(); scaleX = 0.6f; scaleY = 0.6f
        animate().scaleX(1f).scaleY(1f).setDuration(420).setInterpolator(android.view.animation.OvershootInterpolator(3f)).start()
    }

    private fun icono(n: Int, e: Estado, prospecto: Boolean = false): BitmapDescriptor {
        val d = resources.displayMetrics.density
        val s = (38 * d).toInt()
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.argb(60, 0, 0, 0); c.drawCircle(s / 2f, s / 2f + d, s / 2f - d, p)      // sombra
        p.color = Color.WHITE; c.drawCircle(s / 2f, s / 2f, s / 2f - 2 * d, p)
        p.color = if (prospecto) MORADO else color(e); c.drawCircle(s / 2f, s / 2f, s / 2f - 4.5f * d, p)
        p.color = Color.WHITE; p.textSize = (if (n > 99) 11 else 14) * d; p.textAlign = Paint.Align.CENTER; p.isFakeBoldText = true
        c.drawText(if (prospecto && n == 0) "★" else n.toString(), s / 2f, s / 2f - (p.descent() + p.ascent()) / 2, p)
        return BitmapDescriptorFactory.fromBitmap(bmp)
    }

    private inner class Adaptador : RecyclerView.Adapter<Adaptador.VH>() {
        inner class VH(val v: ItemParadaBinding) : RecyclerView.ViewHolder(v.root)
        override fun onCreateViewHolder(p: ViewGroup, t: Int) = VH(ItemParadaBinding.inflate(LayoutInflater.from(p.context), p, false))
        override fun getItemCount() = ruta.paradas.size
        override fun onBindViewHolder(h: VH, i: Int) {
            val p = ruta.paradas[i]
            // El número NO cambia al marcar: solo cambia el color (azul → verde ✓ / rojo ✕)
            h.v.numero.text = (i + 1).toString()
            val col = if (esProspectos) MORADO else color(p.estado)
            h.v.numero.background.mutate().setTint(col)
            h.v.no.visibility = if (esProspectos) View.GONE else View.VISIBLE
            val marcada = !esProspectos && p.estado != Estado.PENDIENTE
            h.v.palomita.visibility = if (marcada) View.VISIBLE else View.GONE
            if (marcada) {
                h.v.palomita.setImageResource(if (p.estado == Estado.VISITADA) R.drawable.ic_check else R.drawable.ic_cerrar)
                h.v.palomita.background.mutate().setTint(if (p.estado == Estado.VISITADA) Color.parseColor("#1E9E4A") else Color.parseColor("#C62828"))
            }
            h.v.tarjeta.setCardBackgroundColor(when {
                esProspectos -> Color.WHITE
                p.estado == Estado.VISITADA -> Color.parseColor("#E8F8EE")
                p.estado == Estado.NO_VISITADA -> Color.parseColor("#FFECEB")
                else -> Color.WHITE
            })
            h.v.estadoTexto.visibility = if (marcada) View.VISIBLE else View.GONE
            if (marcada) {
                val hora = java.text.SimpleDateFormat("HH:mm", Locale.US).format(java.util.Date(p.marcadaEn))
                val v = p.historial.lastOrNull { Almacen.mismoDia(it.fecha, p.marcadaEn) }
                h.v.estadoTexto.text = when {
                    p.estado == Estado.NO_VISITADA -> "✕ " + (v?.motivo?.ifBlank { null } ?: "No visitado") + " · $hora"
                    v?.compro == "SI" -> "🛒 Compró · $hora"
                    v?.compro == "NO" -> "✓ Visitado, no compró" + (v.motivo.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "") + " · $hora"
                    else -> "✓ Visitado · $hora"
                }
                h.v.estadoTexto.setTextColor(when {
                    p.estado == Estado.NO_VISITADA -> Color.parseColor("#C62828")
                    v?.compro == "NO" -> Color.parseColor("#C77700")
                    else -> Color.parseColor("#1E9E4A")
                })
            }
            // Botón ✓ / ✕ relleno cuando está marcado
            fun boton(v: android.widget.ImageView, activo: Boolean, c: Int) {
                v.background.mutate().setTint(if (activo) c else Color.parseColor("#F2F3F8"))
                v.setColorFilter(if (activo) Color.WHITE else c)
            }
            boton(h.v.si, !esProspectos && p.estado == Estado.VISITADA, color(Estado.VISITADA))
            boton(h.v.no, p.estado == Estado.NO_VISITADA, color(Estado.NO_VISITADA))
            if (p.id == recienMarcado) {
                recienMarcado = null; h.v.numero.pop(); h.v.palomita.pop()
                h.v.palomita.rotation = -120f; h.v.palomita.animate().rotation(0f).setDuration(450).start()
                h.v.tarjeta.scaleX = 0.94f; h.v.tarjeta.scaleY = 0.94f
                h.v.tarjeta.animate().scaleX(1f).scaleY(1f).setDuration(500).setInterpolator(android.view.animation.OvershootInterpolator(2.5f)).start()
                (if (p.estado == Estado.VISITADA) h.v.si else h.v.no).pop()
            }
            Etiquetas.pintarEn(this@RutaActivity, h.v.etiquetas, p)
            val mini = Fotos.cargar(this@RutaActivity, p.id, 120)
            h.v.foto.setImageBitmap(mini)
            h.v.foto.visibility = if (mini != null) View.VISIBLE else View.GONE
            h.v.foto.setOnClickListener { verFoto(p) }
            h.v.nombre.text = p.nombre
            h.v.detalle.text = (if (p.ubicada) "" else "📍 SIN UBICAR: toca para ubicarlo · ") +
                (if (esProspectos) "Visitas: ${p.visitas}" + (if (p.marcadaEn > 0) " (última ${fecha(p.marcadaEn)})" else "") + " · " else "") +
                (if (!esProspectos) Almacen.diasDe(this@RutaActivity, p).takeIf { it.size > 1 }
                    ?.let { ds -> "📅 " + ds.joinToString("·") { Ruta.DIAS[it].take(3) } + " · " } ?: "" else "") +
                (if (!esProspectos) Visitas.ultima(p)?.let { "🔁 ${it.resumen()} · " } ?: "" else "") +
                listOf(p.direccion, p.telefono, p.nota).filter { it.isNotBlank() }.joinToString(" · ")
            h.v.detalle.visibility = if (h.v.detalle.text.isBlank()) View.GONE else View.VISIBLE
            h.v.root.alpha = if (filtro != null && filtro !in p.etiquetas) 0.3f else 1f
            h.v.etiquetas.setOnClickListener { Etiquetas.elegir(this@RutaActivity, p) { Almacen.guardar(this@RutaActivity); pintar() } }
            h.v.si.setOnClickListener { it.vibrar(); if (esProspectos) paseHoy(p) else marcar(p, Estado.VISITADA) }
            h.v.no.setOnClickListener { it.vibrar(); marcar(p, Estado.NO_VISITADA) }
            h.v.ir.setOnClickListener { navegar(p) }
            h.v.root.setOnClickListener {
                if (p.ubicada) mapa?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(p.lat, p.lng), 17f))
                else preguntarUbicacion(p)
            }
            h.v.root.setOnLongClickListener { opcionesParada(p); true }
            h.v.numero.setOnLongClickListener { moverConNumero(h); true } // mantener el número para arrastrar
        }
    }

    private fun fecha(t: Long) = java.text.SimpleDateFormat("d MMM", Locale("es", "MX")).format(java.util.Date(t))

    /** Prospecto: registra una visita de seguimiento. */
    private fun paseHoy(p: Parada) {
        p.visitas++; p.marcadaEn = System.currentTimeMillis()
        Almacen.guardar(this); pintar()
        Snackbar.make(b.root, "${p.nombre}: visita #${p.visitas} registrada", Snackbar.LENGTH_LONG)
            .setAction("Ya es cliente") { elegirRutaPara(p) }.show()
    }

    /** Opciones de un prospecto tocado en el mapa de una ruta. */
    private fun opcionesProspecto(p: Parada) {
        val tieneFoto = Fotos.tiene(this, p.id)
        val ops = arrayOf("✓ Pasé hoy (visitas: ${p.visitas})", "✅ Ya es cliente de esta ruta", "➤ Ir",
            if (tieneFoto) "🖼 Ver foto de la fachada" else "📷 Tomar foto de la fachada",
            "✏️ Editar nombre, dirección y datos", "📍 Mover el punto / corregir ubicación")
        MaterialAlertDialogBuilder(this).setTitle("★ ${p.nombre}").setItems(ops) { _, w ->
            when (w) {
                0 -> paseHoy(p)
                1 -> {
                    Almacen.hacerCliente(this, p, ruta); pintar()
                    Toast.makeText(this, "${p.nombre} ahora es cliente #${ruta.paradas.size} de esta ruta", Toast.LENGTH_LONG).show()
                }
                2 -> navegar(p)
                3 -> if (tieneFoto) verFoto(p) else pedirFoto(p)
                4 -> dialogoParada(p, false)
                5 -> preguntarUbicacion(p)
            }
        }.show()
    }

    /** Desde la lista de prospectos: elegir a qué ruta pasa como cliente. */
    private fun elegirRutaPara(p: Parada) {
        val rutas = Almacen.rutasDelDia(this)
        if (rutas.isEmpty()) { Toast.makeText(this, "Primero crea una ruta", Toast.LENGTH_SHORT).show(); return }
        val nombres = rutas.map { it.nombre + if (it.dia > 0) " / ${Ruta.DIAS[it.dia]}" else "" }.toTypedArray()
        MaterialAlertDialogBuilder(this).setTitle("¿A qué ruta pasa ${p.nombre}?").setItems(nombres) { _, w ->
            Almacen.hacerCliente(this, p, rutas[w]); pintar()
            Toast.makeText(this, "¡${p.nombre} ya es cliente de la ruta ${rutas[w].nombre}!", Toast.LENGTH_LONG).show()
        }.show()
    }

    private fun marcar(p: Parada, e: Estado) {
        if (p.estado == e) {   // tocar otra vez lo desmarca (y quita el registro de hoy)
            val hoy = java.text.SimpleDateFormat("yyyyMMdd", Locale.US)
            val ult = p.historial.lastOrNull()
            if (ult != null && hoy.format(java.util.Date(ult.fecha)) == hoy.format(java.util.Date()) &&
                ult.resultado == e.name) p.historial.removeAt(p.historial.size - 1)
            p.estado = Estado.PENDIENTE; p.marcadaEn = 0
            Almacen.guardar(this); pintar(); return
        }
        if (e == Estado.VISITADA) {
            Visitas.dialogo(this, p) { v -> v?.let { p.historial.add(it) }; aplicarMarca(p, e) }
            return
        }
        Visitas.motivoNoVisita(this, p) { v -> p.historial.add(v); aplicarMarca(p, e) }
    }

    private var recienMarcado: String? = null

    private fun aplicarMarca(p: Parada, e: Estado) {
        p.estado = e; p.marcadaEn = System.currentTimeMillis()
        recienMarcado = p.id
        Almacen.guardar(this); pintar()
        if (ruta.pendientes != 0) celebrar(e == Estado.VISITADA)
        if (ruta.pendientes == 0 && ruta.paradas.isNotEmpty()) { b.root.postDelayed({ rutaTerminada() }, 450); return }
        // Deja a la vista el siguiente pendiente (los números no se mueven)
        val sig = ruta.paradas.indexOfFirst { it.estado == Estado.PENDIENTE }
        if (sig >= 0) (b.lista.layoutManager as LinearLayoutManager).let { lm ->
            if (sig > lm.findLastCompletelyVisibleItemPosition() || sig < lm.findFirstVisibleItemPosition()) b.lista.smoothScrollToPosition(sig)
        }
    }

    /** Todos marcados: ofrece cerrar la ruta. */
    private fun rutaTerminada() {
        if (isFinishing) return
        celebrar(true, grande = true)
        b.root.postDelayed({ cerrarRuta(terminada = true) }, 900)
    }

    /**
     * Cerrar ruta: guarda el reporte de hoy (quién compró, quién no, motivos, cambios)
     * y deja la ruta limpia para volver a usarla otro día o la próxima semana.
     */
    private fun cerrarRuta(terminada: Boolean = false) {
        if (isFinishing || esProspectos) return
        if (ruta.visitadas + ruta.noVisitadas == 0) {
            Toast.makeText(this, "Aún no has marcado visitas en esta ruta", Toast.LENGTH_SHORT).show(); return
        }
        val rep = Almacen.reporteDe(ruta, System.currentTimeMillis())
        val msg = "✓ Visitados: ${rep.visitados}   (🛒 ${rep.compraron} compraron · 🙅 ${rep.sinCompra} no)\n" +
            "✕ No visitados: ${rep.noVisitados}\n" +
            (if (rep.pendientes > 0) "· Sin marcar: ${rep.pendientes}\n" else "") +
            "\nAl cerrar se guarda este reporte y la ruta queda limpia (sin verdes) para la próxima vez. Los clientes y sus números se quedan."
        MaterialAlertDialogBuilder(this).setTitle(if (terminada) "🏁 ¡Ruta completa! ¿La cierras?" else "🏁 Cerrar ruta de hoy")
            .setMessage(msg)
            .setPositiveButton("Cerrar ruta") { _, _ -> cerrarAhora() }
            .setNeutralButton("Ver reporte") { _, _ -> verReporte(rep, alCerrar = true) }
            .setNegativeButton(if (terminada) "Después" else "Cancelar", null).show()
    }

    private fun cerrarAhora() {
        val r = Almacen.finalizar(this, ruta) ?: return
        recienMarcado = null; primerEncuadre = false
        celebrar(true, grande = true)
        pintar(); b.lista.scheduleLayoutAnimation(); b.lista.scrollToPosition(0)
        Snackbar.make(b.root, "🏁 Ruta cerrada · reporte guardado (✓ ${r.visitados}  ✕ ${r.noVisitados})", Snackbar.LENGTH_LONG)
            .setAction("Ver el día") { abrirDias(r.fecha) }.show()
    }

    /** Días anteriores: ver la ruta como quedó ese día (solo ver o editar). */
    private fun abrirDias(dia: Long = 0L) =
        startActivity(Intent(this, DiaActivity::class.java).putExtra("id", ruta.id).putExtra("dia", dia))

    /** Muestra un reporte con opción de mandarlo por WhatsApp. */
    private fun verReporte(r: Recorrido, alCerrar: Boolean = false) {
        val texto = r.reporte(ruta.nombre + if (ruta.dia > 0) " / ${Ruta.DIAS[ruta.dia]}" else "")
        val d = MaterialAlertDialogBuilder(this).setTitle("📋 Reporte").setMessage(texto)
            .setNeutralButton("Compartir") { _, _ ->
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"; putExtra(Intent.EXTRA_TEXT, texto)
                }, "Mandar reporte"))
            }
        if (alCerrar) d.setPositiveButton("Cerrar ruta") { _, _ -> cerrarAhora() }.setNegativeButton("Volver", null)
        else d.setPositiveButton("Listo", null)
        d.show()
    }

    /** Reportes guardados de esta ruta, día por día. */
    private fun historialRuta() {
        if (ruta.recorridos.isEmpty()) {
            MaterialAlertDialogBuilder(this).setTitle("📊 Reportes")
                .setMessage("Aún no hay reportes.\nCuando toques «Cerrar ruta» (o abras la ruta otro día) se guarda aquí lo que pasó con cada cliente.")
                .setPositiveButton("OK", null).show(); return
        }
        val fmt = java.text.SimpleDateFormat("EEE d MMM yyyy", Locale("es", "MX"))
        val lista = ruta.recorridos.asReversed()
        val items = lista.map { r ->
            val pct = if (r.total > 0) r.visitados * 100 / r.total else 0
            "${fmt.format(java.util.Date(r.fecha))}  ·  $pct%\n${r.resumen()}"
        }.toTypedArray()
        MaterialAlertDialogBuilder(this).setTitle("📊 Reportes de ${ruta.nombre}")
            .setItems(items) { _, w -> verReporte(lista[w]) }
            .setPositiveButton("Cerrar", null).show()
    }

    /** Animación de festejo: círculo con palomita (o ✕) que aparece en el centro con confeti. */
    private fun celebrar(ok: Boolean, grande: Boolean = false) {
        val raiz = window.decorView as ViewGroup
        val d = resources.displayMetrics.density
        val tam = ((if (grande) 120 else 88) * d).toInt()
        val capa = android.widget.FrameLayout(this).apply { isClickable = false; isFocusable = false }
        raiz.addView(capa, ViewGroup.LayoutParams(-1, -1))
        val circulo = android.widget.ImageView(this).apply {
            setImageResource(if (ok) R.drawable.ic_check else R.drawable.ic_cerrar)
            setColorFilter(Color.WHITE)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                if (ok) { colors = intArrayOf(Color.parseColor("#4CD97B"), Color.parseColor("#1E9E4A")) } else setColor(Color.parseColor("#FF453A"))
            }
            val pad = tam / 4; setPadding(pad, pad, pad, pad)
            elevation = 16 * d; scaleX = 0f; scaleY = 0f; alpha = 0f
        }
        capa.addView(circulo, android.widget.FrameLayout.LayoutParams(tam, tam, android.view.Gravity.CENTER))
        circulo.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(380)
            .setInterpolator(android.view.animation.OvershootInterpolator(2.2f)).withEndAction {
                circulo.animate().scaleX(1.35f).scaleY(1.35f).alpha(0f).setStartDelay(if (grande) 500 else 260).setDuration(300).start()
            }.start()
        if (ok) {   // confeti
            val colores = intArrayOf(Color.parseColor("#30C463"), Color.parseColor("#2F6BFF"), Color.parseColor("#7B5CFF"),
                Color.parseColor("#FF9F0A"), Color.parseColor("#FF375F"), Color.parseColor("#FFD60A"))
            val n = if (grande) 34 else 18
            repeat(n) { k ->
                val s = ((5 + (k % 4) * 2) * d).toInt()
                val bolita = View(this).apply {
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = if (k % 3 == 0) android.graphics.drawable.GradientDrawable.RECTANGLE else android.graphics.drawable.GradientDrawable.OVAL
                        cornerRadius = 2 * d; setColor(colores[k % colores.size])
                    }
                }
                capa.addView(bolita, android.widget.FrameLayout.LayoutParams(s, s, android.view.Gravity.CENTER))
                val ang = Math.toRadians(360.0 * k / n + (k * 37 % 20))
                val dist = (if (grande) 190 else 130) * d * (0.6f + (k % 5) / 8f)
                bolita.animate().translationX((Math.cos(ang) * dist).toFloat()).translationY((Math.sin(ang) * dist).toFloat() + 40 * d)
                    .rotation(360f * (if (k % 2 == 0) 1 else -1)).alpha(0f).setStartDelay(120)
                    .setDuration(if (grande) 1100 else 800).setInterpolator(android.view.animation.DecelerateInterpolator(1.6f)).start()
            }
        }
        capa.postDelayed({ raiz.removeView(capa) }, if (grande) 1700 else 1200)
        if (android.os.Build.VERSION.SDK_INT >= 30) b.root.performHapticFeedback(if (ok) android.view.HapticFeedbackConstants.CONFIRM else android.view.HapticFeedbackConstants.REJECT)
        else b.root.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
    }

    private fun arrastrarParaReordenar() {
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun onMove(rv: RecyclerView, a: RecyclerView.ViewHolder, t: RecyclerView.ViewHolder): Boolean {
                Collections.swap(ruta.paradas, a.bindingAdapterPosition, t.bindingAdapterPosition)
                adaptador.notifyItemMoved(a.bindingAdapterPosition, t.bindingAdapterPosition); return true
            }
            override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {}
            override fun isLongPressDragEnabled() = false
            override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(rv, vh); Almacen.guardar(this@RutaActivity); pintar()
            }
        }).also { helper ->
            helper.attachToRecyclerView(b.lista)
            moverConNumero = { vh -> helper.startDrag(vh) }
        }
    }
    private var moverConNumero: (RecyclerView.ViewHolder) -> Unit = {}

    // ---------------- fotos de fachada ----------------
    private fun buscarParada(id: String) =
        ruta.paradas.firstOrNull { it.id == id } ?: Almacen.prospectos(this).paradas.firstOrNull { it.id == id }

    private fun pedirFoto(p: Parada) {
        fotoPara = p.id
        MaterialAlertDialogBuilder(this).setTitle("📷 Fachada de ${p.nombre}")
            .setItems(arrayOf("Tomar foto con la cámara", "Elegir de la galería")) { _, w ->
                if (w == 0) {
                    val dir = java.io.File(cacheDir, "camara").apply { mkdirs() }
                    val f = java.io.File(dir, "foto-${System.currentTimeMillis()}.jpg")
                    fotoTemporal = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
                    runCatching { tomarFotoLauncher.launch(fotoTemporal) }
                        .onFailure { Toast.makeText(this, "No encontré la cámara", Toast.LENGTH_SHORT).show() }
                } else elegirFotoLauncher.launch("image/*")
            }.show()
    }

    private fun guardarFoto(u: Uri) {
        val id = fotoPara ?: return
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { Fotos.guardarDesde(this@RutaActivity, u, id) }
            if (ok) {
                pintar()
                Toast.makeText(this@RutaActivity, "📷 Foto guardada" + (buscarParada(id)?.let { " para ${it.nombre}" } ?: ""), Toast.LENGTH_SHORT).show()
            } else Toast.makeText(this@RutaActivity, "No se pudo guardar la foto", Toast.LENGTH_SHORT).show()
        }
    }

    /** Foto grande de la fachada con opciones. */
    private fun verFoto(p: Parada) {
        val bmp = Fotos.cargar(this, p.id, 1080) ?: return pedirFoto(p)
        val img = android.widget.ImageView(this).apply {
            setImageBitmap(bmp); adjustViewBounds = true; scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        }
        MaterialAlertDialogBuilder(this).setTitle(p.nombre).setView(img)
            .setPositiveButton("Cerrar", null)
            .setNeutralButton("Cambiar foto") { _, _ -> pedirFoto(p) }
            .setNegativeButton("Quitar") { _, _ -> Fotos.borrar(this, p.id); pintar() }
            .show()
    }

    /** Ventanita del mapa: nombre, datos y la foto de la fachada si la tiene. */
    private inner class VentanaConFoto : GoogleMap.InfoWindowAdapter {
        override fun getInfoWindow(mk: com.google.android.gms.maps.model.Marker): View? = null
        override fun getInfoContents(mk: com.google.android.gms.maps.model.Marker): View {
            val p = (mk.tag as? Parada) ?: (mk.tag as? Int)?.let { ruta.paradas.getOrNull(it) }
            val d = resources.displayMetrics.density
            return android.widget.LinearLayout(this@RutaActivity).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                val foto = p?.let { Fotos.cargar(this@RutaActivity, it.id, 400) }
                if (foto != null) addView(android.widget.ImageView(this@RutaActivity).apply {
                    setImageBitmap(foto); scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                    layoutParams = android.widget.LinearLayout.LayoutParams((220 * d).toInt(), (140 * d).toInt())
                })
                addView(android.widget.TextView(this@RutaActivity).apply {
                    text = mk.title; setTextColor(Color.BLACK); setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setPadding(0, (4 * d).toInt(), 0, 0)
                })
                p?.let { Etiquetas.de(this@RutaActivity, it) }?.takeIf { it.isNotEmpty() }?.let { es ->
                    addView(android.widget.LinearLayout(this@RutaActivity).apply { es.forEach { e -> addView(Etiquetas.chip(this@RutaActivity, e)) } })
                }
                mk.snippet?.takeIf { it.isNotBlank() }?.let { s ->
                    addView(android.widget.TextView(this@RutaActivity).apply { text = s; setTextColor(Color.DKGRAY); maxWidth = (220 * d).toInt() })
                }
                addView(android.widget.TextView(this@RutaActivity).apply {
                    text = if (foto != null) "Toca para ver la foto grande" else "📷 Toca para agregar foto de la fachada"
                    setTextColor(Color.parseColor("#F28C28")); textSize = 12f
                })
            }
        }
    }

    private fun preguntarUbicacion(p: Parada) {
        MaterialAlertDialogBuilder(this).setTitle("📍 Ubicación de ${p.nombre}")
            .setItems(arrayOf("✋ Mover el punto arrastrando el mapa (preciso)", "📍 Estoy aquí (usar mi GPS)", "👆 Tocar el lugar en el mapa")) { _, w ->
                when (w) {
                    0 -> empezarMover(p)
                    1 -> conUbicacionActual { pos ->
                        if (pos == null) Toast.makeText(this, "Todavía no tengo tu ubicación. Revisa el GPS.", Toast.LENGTH_LONG).show()
                        else { fijarUbicacion(p, pos); ofrecerDireccion(p, pos) }
                    }
                    else -> { entrarModoTocar(p) }
                }
            }.setNegativeButton("Cancelar", null).show()
    }

    /** Modo mover: el pin queda fijo al centro y se arrastra el mapa debajo, cuantas veces haga falta. */
    private fun empezarMover(p: Parada) {
        val m = mapa ?: return
        moviendo = p
        val inicio = if (p.ubicada) LatLng(p.lat, p.lng) else (miPos ?: m.cameraPosition.target)
        m.animateCamera(CameraUpdateFactory.newLatLngZoom(inicio, 18f))
        b.textoMover.text = "Mueve el mapa con el dedo hasta que el 📍 quede sobre ${p.nombre}.\nPuedes acercar con dos dedos o tocar un lugar para saltar ahí."
        b.mira.visibility = View.VISIBLE; b.barraMover.visibility = View.VISIBLE
        b.optimizar.isEnabled = false; b.rapido.visibility = View.GONE; salirModoTocar()
        pintar()
    }

    private fun terminarMover() {
        moviendo = null
        b.mira.visibility = View.GONE; b.barraMover.visibility = View.GONE
        b.optimizar.isEnabled = true; b.rapido.visibility = View.VISIBLE
        pintar()
    }

    /** Tras mover el punto, ofrece poner la dirección de ese lugar (no se cambia sin preguntar). */
    @Suppress("DEPRECATION")
    private fun ofrecerDireccion(p: Parada, pos: LatLng) {
        lifecycleScope.launch {
            val dir = withContext(Dispatchers.IO) {
                runCatching { Geocoder(this@RutaActivity, Locale("es", "MX")).getFromLocation(pos.latitude, pos.longitude, 1)?.firstOrNull()?.getAddressLine(0) }.getOrNull()
            }?.replace(Regex(",\\s*(Ver\\.|Veracruz).*$"), "") ?: return@launch
            if (dir == p.direccion) return@launch
            MaterialAlertDialogBuilder(this@RutaActivity).setTitle("¿Actualizar la dirección?")
                .setMessage("Antes: ${p.direccion.ifBlank { "(sin dirección)" }}\n\nNueva: $dir")
                .setPositiveButton("Actualizar") { _, _ -> p.direccion = dir; Almacen.guardar(this@RutaActivity); pintar() }
                .setNegativeButton("Dejar como está", null).show()
        }
    }

    private fun fijarUbicacion(p: Parada, pos: LatLng) {
        p.lat = pos.latitude; p.lng = pos.longitude
        p.nota = p.nota.replace(Regex("\\s*\\(ubicación aproximada\\)"), "").trim()
        Almacen.guardar(this); pintar()
        Toast.makeText(this, "${p.nombre} quedó ubicado", Toast.LENGTH_SHORT).show()
    }

    private fun navegar(p: Parada) {
        if (!p.ubicada) {
            val q = Uri.encode("${p.nombre}, ${p.direccion.ifBlank { "Xalapa" }}")
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$q"))) }
            return
        }
        val g = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${p.lat},${p.lng}")).setPackage("com.google.android.apps.maps")
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:${p.lat},${p.lng}?q=${p.lat},${p.lng}(${Uri.encode(p.nombre)})"))
        runCatching { startActivity(g) }.recoverCatching { startActivity(geo) }
            .onFailure { Toast.makeText(this, "No encontré Google Maps ni Waze", Toast.LENGTH_SHORT).show() }
    }

    // ---------------- optimizar ----------------
    private fun optimizar() {
        if (ruta.paradas.size < 2) { Toast.makeText(this, "Agrega al menos 2 clientes", Toast.LENGTH_SHORT).show(); return }
        conUbicacionActual { pos ->
            val inicio = pos?.let { it.latitude to it.longitude }
            val hechas = ruta.paradas.filter { it.estado != Estado.PENDIENTE }
            val pendientes = ruta.paradas.filter { it.estado == Estado.PENDIENTE && it.ubicada }
            val sinUbicar = ruta.paradas.filter { it.estado == Estado.PENDIENTE && !it.ubicada }
            val antesKm = Optimizador.longitudKm(pendientes, inicio)
            val nuevas = Optimizador.optimizar(pendientes, inicio)
            val despuesKm = Optimizador.longitudKm(nuevas, inicio)
            val respaldo = ruta.paradas.toList()
            ruta.paradas.clear(); ruta.paradas.addAll(hechas + nuevas + sinUbicar)
            Almacen.guardar(this); pintar()
            val desde = if (inicio != null) "desde donde estás" else "sin tu ubicación"
            Snackbar.make(b.root, "Ruta optimizada $desde: ${"%.1f".format(antesKm)} → ${"%.1f".format(despuesKm)} km (línea recta)", Snackbar.LENGTH_LONG)
                .setAction("Deshacer") { ruta.paradas.clear(); ruta.paradas.addAll(respaldo); Almacen.guardar(this); pintar() }
                .show()
        }
    }

    // ---------------- agregar / editar ----------------
    /** "Guardar aquí": un toque guarda el punto con el GPS y solo pide el nombre. */
    private fun guardarAqui() {
        b.btnAqui.isEnabled = false; b.btnAqui.text = "Ubicando…"
        conUbicacionActual { p ->
            b.btnAqui.isEnabled = true; b.btnAqui.text = "Guardar aquí"
            if (p == null) Toast.makeText(this, "Todavía no tengo tu ubicación. Revisa que el GPS esté prendido.", Toast.LENGTH_LONG).show()
            else { mapa?.animateCamera(CameraUpdateFactory.newLatLngZoom(p, 17f)); nuevaParadaEn(p) }
        }
    }

    private fun alternarTocar() { if (esperandoToque) salirModoTocar() else entrarModoTocar(null) }

    /** Modo tocar: el siguiente toque en el mapa guarda el punto (o ubica al cliente [p]). */
    private fun entrarModoTocar(p: Parada?) {
        ubicando = p; esperandoToque = true
        b.ayudaMapa.text = if (p != null) "👆 Toca en el mapa dónde está ${p.nombre}" else "👆 Toca el mapa donde está el negocio"
        b.ayudaMapa.alpha = 0f; b.ayudaMapa.translationY = -20f; b.ayudaMapa.visibility = View.VISIBLE
        b.ayudaMapa.animate().alpha(1f).translationY(0f).setDuration(250).start()
        b.btnTocar.text = "Cancelar"; b.btnTocar.setIconResource(R.drawable.ic_cerrar)
    }

    private fun salirModoTocar() {
        esperandoToque = false
        if (b.ayudaMapa.visibility == View.VISIBLE)
            b.ayudaMapa.animate().alpha(0f).setDuration(180).withEndAction { b.ayudaMapa.visibility = View.GONE }.start()
        b.btnTocar.text = "Tocar mapa"; b.btnTocar.setIconResource(R.drawable.ic_tocar)
    }

    @Suppress("DEPRECATION")
    private fun buscarDireccion() {
        val et = EditText(this).apply { hint = "Calle y número, colonia"; setPadding(48, 32, 48, 32) }
        MaterialAlertDialogBuilder(this).setTitle("Buscar dirección").setView(et)
            .setPositiveButton("Buscar") { _, _ ->
                val q = et.text.toString().trim()
                if (q.isBlank()) return@setPositiveButton
                lifecycleScope.launch {
                    val r = withContext(Dispatchers.IO) {
                        runCatching { Geocoder(this@RutaActivity, Locale("es", "MX")).getFromLocationName("$q, Xalapa, Veracruz", 1)?.firstOrNull() }.getOrNull()
                    }
                    if (r == null) Toast.makeText(this@RutaActivity, "No encontré esa dirección. Prueba tocando el mapa.", Toast.LENGTH_LONG).show()
                    else {
                        val p = LatLng(r.latitude, r.longitude)
                        mapa?.animateCamera(CameraUpdateFactory.newLatLngZoom(p, 17f))
                        nuevaParadaEn(p, r.getAddressLine(0) ?: q)
                    }
                }
            }.setNegativeButton("Cancelar", null).show()
    }

    @Suppress("DEPRECATION")
    private fun nuevaParadaEn(p: LatLng, direccion: String? = null) {
        val nueva = Parada(nombre = "", lat = p.latitude, lng = p.longitude, direccion = direccion ?: "")
        if (direccion == null) lifecycleScope.launch {
            val dir = withContext(Dispatchers.IO) {
                runCatching { Geocoder(this@RutaActivity, Locale("es", "MX")).getFromLocation(p.latitude, p.longitude, 1)?.firstOrNull()?.getAddressLine(0) }.getOrNull()
            }
            dialogoParada(nueva, true, dir ?: "")
        } else dialogoParada(nueva, true, direccion)
    }

    private fun dialogoParada(p: Parada, esNueva: Boolean, dirSugerida: String = p.direccion) {
        val v = layoutInflater.inflate(R.layout.dialog_parada, null)
        val nom = v.findViewById<EditText>(R.id.nombre).apply { setText(p.nombre) }
        val dir = v.findViewById<EditText>(R.id.direccion).apply { setText(dirSugerida) }
        val tel = v.findViewById<EditText>(R.id.telefono).apply { setText(p.telefono) }
        val nota = v.findViewById<EditText>(R.id.nota).apply { setText(p.nota) }
        val tipo = v.findViewById<android.widget.RadioGroup>(R.id.tipo)
        val rCliente = v.findViewById<android.widget.RadioButton>(R.id.tipoCliente)
        if (esNueva && !esProspectos) rCliente.text = "Cliente de esta ruta (#${ruta.paradas.size + 1})"
        tipo.check(if (esProspectos) R.id.tipoProspecto else R.id.tipoCliente)
        if (!esNueva || esProspectos) tipo.visibility = View.GONE
        val dlg = MaterialAlertDialogBuilder(this).setTitle(if (esNueva) (if (esProspectos) "Nuevo prospecto" else "📍 Nuevo punto") else "Editar")
            .setView(v)
            .setPositiveButton("Guardar") { _, _ ->
                val comoProspecto = tipo.checkedRadioButtonId == R.id.tipoProspecto
                val destino = if (comoProspecto) Almacen.prospectos(this) else ruta
                p.nombre = nom.text.toString().trim().ifBlank { (if (comoProspecto) "Prospecto " else "Cliente ") + (destino.paradas.size + 1) }
                p.direccion = dir.text.toString().trim(); p.telefono = tel.text.toString().trim(); p.nota = nota.text.toString().trim()
                if (esNueva) destino.paradas.add(p)
                Almacen.guardar(this); pintar()
                if (esNueva && destino === ruta) b.lista.smoothScrollToPosition(ruta.paradas.size - 1)
                if (esNueva) Snackbar.make(b.root,
                    if (comoProspecto && !esProspectos) "★ ${p.nombre} guardado como prospecto" else "${p.nombre} guardado",
                    Snackbar.LENGTH_LONG).setAction("📷 Foto fachada") { pedirFoto(p) }.show()
            }
            .setNegativeButton("Cancelar", null).show()
        // Listo para escribir el nombre de una vez
        if (esNueva) {
            nom.requestFocus()
            dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        }
    }

    private fun opcionesParada(p: Parada) {
        val i = ruta.paradas.indexOf(p)
        val base = arrayOf("✏️ Editar nombre, dirección y datos", "📍 Mover el punto / corregir ubicación", "Cambiar número (orden)", "Llamar", "Eliminar",
            if (Fotos.tiene(this, p.id)) "🖼 Foto de la fachada" else "📷 Tomar foto de la fachada", "🏷 Etiquetas", "📋 Historial de visitas", "📅 Días de visita (frecuencia)")
        val ops = if (esProspectos) base + "✅ Ya es cliente → pasar a una ruta" else base + "★ Regresar a prospecto"
        MaterialAlertDialogBuilder(this).setTitle("${i + 1}. ${p.nombre}").setItems(ops) { _, w ->
            when (w) {
                5 -> if (Fotos.tiene(this, p.id)) verFoto(p) else pedirFoto(p)
                6 -> Etiquetas.elegir(this, p) { Almacen.guardar(this); pintar() }
                7 -> Visitas.historial(this, p)
                8 -> diasDeVisita(p)
                9 -> if (esProspectos) elegirRutaPara(p) else {
                    ruta.paradas.remove(p); p.estado = Estado.PENDIENTE; Almacen.prospectos(this).paradas.add(p)
                    Almacen.guardar(this); pintar()
                }
                0 -> dialogoParada(p, false)
                1 -> preguntarUbicacion(p)
                2 -> cambiarNumero(p)
                3 -> if (p.telefono.isNotBlank()) startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${p.telefono}")))
                     else Toast.makeText(this, "Este cliente no tiene teléfono", Toast.LENGTH_SHORT).show()
                4 -> MaterialAlertDialogBuilder(this).setMessage("¿Eliminar ${p.nombre}?")
                    .setPositiveButton("Eliminar") { _, _ ->
                        ruta.paradas.remove(p)
                        if (Almacen.rutas(this).none { r -> r.paradas.any { it.id == p.id } }) Fotos.borrar(this, p.id)
                        Almacen.guardar(this); pintar()
                    }
                    .setNegativeButton("Cancelar", null).show()
            }
        }.show()
    }

    /** Frecuencia: en qué días se visita a este cliente. Aparece en la ruta de cada día elegido. */
    private fun diasDeVisita(p: Parada) {
        if (esProspectos) { Toast.makeText(this, "Primero pásalo a cliente", Toast.LENGTH_SHORT).show(); return }
        val nombres = Ruta.DIAS.drop(1).toTypedArray()          // Lunes..Domingo (índice 0 = lunes)
        val actuales = Almacen.diasDe(this, p).toSet()
        val marcados = BooleanArray(7) { (it + 1) in actuales || (it + 1) == ruta.dia }
        MaterialAlertDialogBuilder(this).setTitle("📅 ¿Qué días visitas a ${p.nombre}?")
            .setMultiChoiceItems(nombres, marcados) { d, i, on ->
                if ((i + 1) == ruta.dia && !on) {    // el día de esta ruta no se quita aquí
                    marcados[i] = true; (d as AlertDialog).listView.setItemChecked(i, true)
                    Toast.makeText(this, "Está en esta ruta (${Ruta.DIAS[ruta.dia]}). Para quitarlo de aquí usa Eliminar.", Toast.LENGTH_LONG).show()
                } else marcados[i] = on
            }
            .setPositiveButton("Guardar") { _, _ ->
                val agregados = mutableListOf<String>()
                for (i in 0 until 7) {
                    val dia = i + 1
                    if (dia == ruta.dia) continue
                    if (marcados[i] && dia !in actuales) { val r = Almacen.agregarEnDia(this, p, dia); agregados.add("${r.nombre} (#${r.paradas.size})") }
                    if (!marcados[i] && dia in actuales) Almacen.quitarDeDia(this, p, dia)
                }
                Almacen.guardar(this); pintar()
                val dias = Almacen.diasDe(this, p).joinToString(", ") { Ruta.DIAS[it] }
                Toast.makeText(this, "${p.nombre}: se visita $dias" +
                    if (agregados.isNotEmpty()) "\nAgregado al final de: ${agregados.joinToString()}" else "", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun cambiarNumero(p: Parada) {
        val et = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText((ruta.paradas.indexOf(p) + 1).toString()); setPadding(48, 32, 48, 32)
        }
        MaterialAlertDialogBuilder(this).setTitle("Nuevo número para ${p.nombre}").setView(et)
            .setPositiveButton("Mover") { _, _ ->
                val n = (et.text.toString().toIntOrNull() ?: return@setPositiveButton).coerceIn(1, ruta.paradas.size)
                ruta.paradas.remove(p); ruta.paradas.add(n - 1, p); Almacen.guardar(this); pintar()
            }.setNegativeButton("Cancelar", null).show()
    }

    // ---------------- menú ----------------
    private fun menu(id: Int) {
        when (id) {
            R.id.nuevoDia -> MaterialAlertDialogBuilder(this).setTitle("↺ Reiniciar visitas")
                .setMessage("Se quitan las marcas ✓ y ✕ SIN guardar reporte. Los clientes, sus números y su historial se quedan.\n\nPara guardar el reporte de hoy usa el botón «Cerrar ruta».")
                .setPositiveButton("Reiniciar") { _, _ -> Almacen.reiniciar(this, ruta); pintar(); b.lista.scheduleLayoutAnimation() }
                .setNegativeButton("Cancelar", null).show()
            R.id.historialRuta -> abrirDias()
            R.id.compartir -> compartir()
            R.id.filtrar -> {
                val es = Etiquetas.todas(this)
                val nombres = (listOf("Todas (sin resaltar)") + es.map { "● ${it.texto} (${ruta.paradas.count { p -> it.id in p.etiquetas }})" }).toTypedArray()
                MaterialAlertDialogBuilder(this).setTitle("Resaltar clientes con…").setItems(nombres) { _, w ->
                    filtro = if (w == 0) null else es[w - 1].id
                    b.toolbar.subtitle = filtro?.let { id -> "🏷 " + es.first { it.id == id }.texto }
                    pintar()
                }.show()
            }
            R.id.importar -> importar.launch(arrayOf("text/*", "application/*", "*/*"))
            R.id.exportar -> exportar.launch("ruta-${ruta.nombre}-${Ruta.DIAS[ruta.dia]}.csv".replace(Regex("[^\\w.\\-]+"), "_"))
            R.id.renombrar -> {
                val et = EditText(this).apply { setText(ruta.nombre); setPadding(48, 32, 48, 32) }
                MaterialAlertDialogBuilder(this).setTitle("Nombre de la ruta").setView(et)
                    .setPositiveButton("Siguiente") { _, _ ->
                        ruta.nombre = et.text.toString().trim().ifBlank { ruta.nombre }
                        MaterialAlertDialogBuilder(this).setTitle("Día").setItems(Ruta.DIAS.toTypedArray()) { _, d ->
                            ruta.dia = d; Almacen.guardar(this); titulo()
                        }.show()
                        Almacen.guardar(this); titulo()
                    }.setNegativeButton("Cancelar", null).show()
            }
            R.id.eliminar -> MaterialAlertDialogBuilder(this).setMessage("¿Eliminar la ruta ${ruta.nombre} con sus ${ruta.paradas.size} clientes?")
                .setPositiveButton("Eliminar") { _, _ -> Almacen.rutas(this).remove(ruta); Almacen.guardar(this); finish() }
                .setNegativeButton("Cancelar", null).show()
        }
    }

    /** Manda la ruta como archivo que Mis Rutas abre en otro teléfono. */
    private fun compartir() {
        val dir = java.io.File(cacheDir, "compartir").apply { mkdirs() }
        val nombre = (if (esProspectos) "prospectos" else "ruta-${ruta.nombre}-${Ruta.DIAS[ruta.dia]}")
            .replace(Regex("[^\\w\\-]+"), "_") + ".misrutas.json"
        val f = java.io.File(dir, nombre).apply { writeText(Almacen.paquete(this@RutaActivity, ruta)) }
        val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
        val texto = "Ruta ${b.toolbar.title} (${ruta.paradas.size} clientes). Ábrela con la app Mis Rutas."
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri); putExtra(Intent.EXTRA_TEXT, texto)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Compartir ruta"))
    }

    private fun importarDe(uri: Uri) {
        val nombreArchivo = uri.lastPathSegment ?: ""
        val texto = runCatching { contentResolver.openInputStream(uri)!!.bufferedReader().readText() }.getOrNull()
        if (texto == null) { Toast.makeText(this, "No pude leer el archivo", Toast.LENGTH_SHORT).show(); return }
        if (texto.startsWith("PK")) {
            Toast.makeText(this, "Ese es un .xlsx: en Excel usa Guardar como → CSV y vuelve a importarlo", Toast.LENGTH_LONG).show(); return
        }
        val filas = Archivos.leer(texto, nombreArchivo)
        if (filas.isEmpty()) { Toast.makeText(this, "No encontré clientes en ese archivo", Toast.LENGTH_LONG).show(); return }
        MaterialAlertDialogBuilder(this).setTitle("Importar ${filas.size} clientes")
            .setMessage("¿Agregarlos al final de esta ruta o reemplazar los que ya tiene?")
            .setPositiveButton("Agregar") { _, _ -> procesarImport(filas, false) }
            .setNeutralButton("Reemplazar") { _, _ -> procesarImport(filas, true) }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun procesarImport(filas: List<Archivos.Fila>, reemplazar: Boolean) {
        val sinCoord = filas.count { it.lat == null && it.direccion.isNotBlank() }
        if (sinCoord > 0) Toast.makeText(this, "Buscando $sinCoord direcciones en el mapa…", Toast.LENGTH_LONG).show()
        lifecycleScope.launch {
            val (todas, sinUbicar) = withContext(Dispatchers.IO) { Archivos.aParadas(this@RutaActivity, filas) }
            if (reemplazar) ruta.paradas.clear()
            ruta.paradas.addAll(todas); primerEncuadre = true
            Almacen.guardar(this@RutaActivity); pintar()
            val msg = "Se agregaron ${todas.size} clientes." + if (sinUbicar.isNotEmpty())
                "\n\n${sinUbicar.size} quedaron SIN UBICAR. Cuando llegues a cada uno toca su nombre → \"Estoy aquí\" y queda guardado con tu GPS exacto:\n• " + sinUbicar.joinToString("\n• ") else ""
            MaterialAlertDialogBuilder(this@RutaActivity).setTitle("Importación").setMessage(msg).setPositiveButton("OK", null).show()
        }
    }
}
