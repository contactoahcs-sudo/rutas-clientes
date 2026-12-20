package com.rutasclientes.app

import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Spinner
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.rutasclientes.app.databinding.ActivityMainBinding
import com.rutasclientes.app.databinding.ItemRutaBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var b: ActivityMainBinding

    private val guardarRespaldo = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri ?: return@registerForActivityResult
        Toast.makeText(this, "Guardando respaldo con fotos…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { contentResolver.openOutputStream(uri)?.use { it.write(Almacen.respaldo(this@MainActivity).toByteArray()) } }.isSuccess
            }
            Toast.makeText(this@MainActivity, if (ok) "Respaldo guardado (rutas, prospectos y fotos)" else "No se pudo guardar el respaldo", Toast.LENGTH_LONG).show()
        }
    }
    private val abrirRespaldo = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@registerForActivityResult
        runCatching {
            val txt = contentResolver.openInputStream(uri)!!.bufferedReader().readText()
            Almacen.restaurar(this, txt)
        }.onSuccess { Toast.makeText(this, "Se restauraron $it rutas", Toast.LENGTH_LONG).show(); refrescar() }
            .onFailure { Toast.makeText(this, "Ese archivo no es un respaldo de Mis Rutas", Toast.LENGTH_LONG).show() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        // Pantalla completa: el degradado de la cabecera llega hasta arriba (bajo la hora y batería)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(b.root) { _, ins ->
            val sb = ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            b.cabecera.setPadding(0, sb.top, 0, b.cabecera.paddingBottom)
            b.lista.setPadding(0, b.lista.paddingTop, 0, (110 * resources.displayMetrics.density).toInt() + sb.bottom)
            (b.nueva.layoutParams as android.view.ViewGroup.MarginLayoutParams).bottomMargin = (20 * resources.displayMetrics.density).toInt() + sb.bottom
            ins
        }
        b.toolbar.title = ""
        b.toolbar.subtitle = "v${BuildConfig.VERSION_NAME}"
        b.toolbar.inflateMenu(R.menu.main)
        b.toolbar.overflowIcon?.setTint(android.graphics.Color.WHITE)
        b.fecha.text = SimpleDateFormat("EEEE d 'de' MMMM", Locale("es", "MX")).format(Date())
        b.toolbar.setOnMenuItemClickListener {
            when (it.itemId) {
                R.id.respaldo -> guardarRespaldo.launch("mis-rutas-" + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) + ".json")
                R.id.restaurar -> abrirRespaldo.launch(arrayOf("application/json", "text/*", "*/*"))
                R.id.actualizar -> buscarActualizacion(true)
                R.id.etiquetas -> Etiquetas.administrar(this)
                R.id.importarMaps -> pedirLinkMaps(null)
            }
            true
        }
        b.lista.layoutManager = LinearLayoutManager(this)
        b.nueva.setOnClickListener { dialogoRuta(null) }
        buscarActualizacion(false)
        manejarArchivoRecibido(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); manejarArchivoRecibido(intent)
    }

    /** Abre una ruta que mandaron desde otro teléfono con Mis Rutas (WhatsApp, Drive, correo…). */
    @Suppress("DEPRECATION")
    private fun manejarArchivoRecibido(intentRecibido: Intent?) {
        val i = intentRecibido ?: return
        // Link compartido desde Google Maps (Compartir lista → Mis Rutas)
        if (i.action == Intent.ACTION_SEND && i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) == null) {
            val link = GoogleMapsImport.buscarLink(i.getStringExtra(Intent.EXTRA_TEXT))
            i.action = null
            if (link != null) importarDeMaps(link) else Toast.makeText(this, "Eso no es un link de Google Maps", Toast.LENGTH_LONG).show()
            return
        }
        val uri: Uri = when (i.action) {
            Intent.ACTION_VIEW -> i.data
            Intent.ACTION_SEND -> i.getParcelableExtra(Intent.EXTRA_STREAM)
            else -> null
        } ?: return
        i.action = null   // no volver a importarlo al girar la pantalla
        val rutas = runCatching {
            Almacen.leerPaquete(this, contentResolver.openInputStream(uri)!!.bufferedReader().readText())
        }.getOrElse {
            Toast.makeText(this, "Ese archivo no es una ruta de Mis Rutas", Toast.LENGTH_LONG).show(); return
        }
        rutas.forEach { r -> preguntarRecibir(r) }
    }

    private fun preguntarRecibir(r: Ruta) {
        val nombre = if (r.id == Almacen.PROSPECTOS) "★ Prospectos" else r.nombre + if (r.dia > 0) " / ${Ruta.DIAS[r.dia]}" else ""
        val yaExiste = Almacen.ruta(this, r.id) != null && r.id != Almacen.PROSPECTOS
        val d = MaterialAlertDialogBuilder(this).setTitle("Ruta recibida")
            .setMessage("$nombre\n${r.paradas.size} clientes." + if (yaExiste) "\n\nYa tienes esta ruta. ¿Reemplazarla o guardar una copia?" else "")
            .setPositiveButton(if (yaExiste) "Reemplazar" else "Guardar") { _, _ -> guardarRecibida(r, false) }
            .setNegativeButton("Cancelar", null)
        if (yaExiste) d.setNeutralButton("Copia") { _, _ -> guardarRecibida(r, true) }
        d.show()
    }

    private fun guardarRecibida(r: Ruta, copia: Boolean) {
        val g = Almacen.recibir(this, r, copia)
        refrescar()
        startActivity(Intent(this, RutaActivity::class.java).putExtra("id", g.id))
    }

    override fun onResume() { super.onResume(); refrescar() }

    /** 1 = lunes … 7 = domingo */
    private fun diaHoy(): Int = ((Calendar.getInstance().get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1

    private var primeraVez = true

    private fun refrescar() {
        val hoy = diaHoy()
        Almacen.reiniciarTodasSiOtroDia(this)          // rutas de otra semana quedan en blanco para hoy
        val prosp = Almacen.prospectos(this)
        val rutas = Almacen.rutasDelDia(this).sortedWith(compareBy({ if (it.dia == hoy) 0 else 1 }, { if (it.dia == 0) 9 else it.dia }, { it.nombre })) + listOf(prosp)
        val deHoy = rutas.firstOrNull { it.dia == hoy && it.id != Almacen.PROSPECTOS }
        if (deHoy != null) {
            val hechas = deHoy.visitadas + deHoy.noVisitadas
            val total = deHoy.paradas.size
            b.hoy.text = "Hoy: ruta ${deHoy.nombre}"
            b.hoyDetalle.text = when {
                total == 0 -> "Sin clientes todavía · toca para agregar"
                hechas == 0 -> "$total clientes por visitar · toca para empezar"
                deHoy.pendientes == 0 -> "¡Terminada! ✓ ${deHoy.visitadas}  ✕ ${deHoy.noVisitadas}"
                else -> "✓ ${deHoy.visitadas}  ✕ ${deHoy.noVisitadas}  ·  faltan ${deHoy.pendientes}"
            }
            b.anilloHoy.max = maxOf(1, total)
            b.anilloHoy.setProgressCompat(hechas, true)
            b.porcentajeHoy.text = if (total > 0) "${hechas * 100 / total}%" else "–"
            b.tarjetaHoy.setOnClickListener { abrir(deHoy) }
        } else {
            b.hoy.text = "Hoy es ${Ruta.DIAS[hoy].lowercase(Locale("es", "MX"))}"
            b.hoyDetalle.text = "No tienes ruta para hoy · toca «Nueva ruta»"
            b.anilloHoy.setProgressCompat(0, false); b.porcentajeHoy.text = "–"
            b.tarjetaHoy.setOnClickListener { dialogoRuta(null) }
        }
        b.vacio.visibility = if (rutas.size <= 1) View.VISIBLE else View.GONE
        b.lista.adapter = Adaptador(rutas, hoy)
        if (primeraVez) { primeraVez = false; b.lista.scheduleLayoutAnimation() }
    }

    private fun abrir(r: Ruta) = startActivity(Intent(this, RutaActivity::class.java).putExtra("id", r.id))

    private inner class Adaptador(val rutas: List<Ruta>, val hoy: Int) : RecyclerView.Adapter<Adaptador.VH>() {
        inner class VH(val v: ItemRutaBinding) : RecyclerView.ViewHolder(v.root)
        override fun onCreateViewHolder(p: ViewGroup, t: Int) = VH(ItemRutaBinding.inflate(LayoutInflater.from(p.context), p, false))
        override fun getItemCount() = rutas.size
        override fun onBindViewHolder(h: VH, i: Int) {
            val r = rutas[i]
            h.v.root.setOnClickListener {
                startActivity(Intent(this@MainActivity, RutaActivity::class.java).putExtra("id", r.id))
            }
            h.v.ultima.visibility = View.GONE
            if (r.id == Almacen.PROSPECTOS) {
                h.v.insignia.text = "★"
                h.v.insignia.setBackgroundResource(R.drawable.cuadro); h.v.insignia.background.mutate().setTint(android.graphics.Color.parseColor("#AF52DE"))
                h.v.nombre.text = "Prospectos por convencer"
                h.v.detalle.text = if (r.paradas.isEmpty()) "Tiendas que aún no son clientes. Agrégalas desde el mapa con +"
                    else "${r.paradas.size} tiendas · ${r.paradas.sumOf { it.visitas }} visitas de seguimiento"
                h.v.avance.visibility = View.GONE
                h.v.root.setOnLongClickListener(null)
                return
            }
            h.v.avance.visibility = View.VISIBLE
            h.v.insignia.text = if (r.dia > 0) Ruta.DIAS[r.dia].take(3).uppercase(Locale("es", "MX")) else r.nombre.take(3)
            h.v.insignia.setBackgroundResource(if (r.dia == hoy) R.drawable.fondo_degradado else R.drawable.cuadro)
            h.v.nombre.text = r.nombre + if (r.dia > 0) " · ${Ruta.DIAS[r.dia]}" else ""
            h.v.detalle.text = (if (r.dia == hoy) "HOY · " else "") + "${r.paradas.size} clientes · ✓ ${r.visitadas} · ✕ ${r.noVisitadas} · faltan ${r.pendientes}"
            h.v.avance.max = maxOf(1, r.paradas.size)
            h.v.avance.setProgressCompat(r.visitadas + r.noVisitadas, true)
            r.recorridos.lastOrNull()?.let { u ->
                h.v.ultima.visibility = View.VISIBLE
                h.v.ultima.text = "Última vez ${Visitas.fecha(u.fecha)}: ✓ ${u.visitados}  ✕ ${u.noVisitados} de ${u.total}"
            }
            h.v.root.setOnLongClickListener { dialogoRuta(r); true }
        }
    }

    fun dialogoRuta(r: Ruta?) {
        val v = layoutInflater.inflate(R.layout.dialog_ruta, null)
        val nombre = v.findViewById<EditText>(R.id.nombre)
        val dia = v.findViewById<Spinner>(R.id.dia)
        dia.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, Ruta.DIAS)
        nombre.setText(r?.nombre ?: "")
        dia.setSelection(r?.dia ?: diaHoy())
        val d = MaterialAlertDialogBuilder(this)
            .setTitle(if (r == null) "Nueva ruta" else "Editar ruta")
            .setView(v)
            .setPositiveButton("Guardar") { _, _ ->
                val n = nombre.text.toString().trim().ifBlank { "Ruta" }
                if (r == null) Almacen.rutas(this).add(Ruta(nombre = n, dia = dia.selectedItemPosition))
                else { r.nombre = n; r.dia = dia.selectedItemPosition }
                Almacen.guardar(this); refrescar()
            }
            .setNegativeButton("Cancelar", null)
        if (r != null) d.setNeutralButton("Eliminar") { _, _ ->
            MaterialAlertDialogBuilder(this).setMessage("¿Eliminar la ruta ${r.nombre} con sus ${r.paradas.size} clientes?")
                .setPositiveButton("Eliminar") { _, _ -> Almacen.rutas(this).remove(r); Almacen.guardar(this); refrescar() }
                .setNegativeButton("Cancelar", null).show()
        }
        d.show()
    }

    // ---- importar desde un link de Google Maps (lista guardada o ruta con paradas) ----
    private fun pedirLinkMaps(inicial: String?) {
        val clip = runCatching {
            (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip
                ?.getItemAt(0)?.coerceToText(this)?.toString()
        }.getOrNull()
        val campo = EditText(this).apply {
            hint = "https://maps.app.goo.gl/…"
            setText(inicial ?: GoogleMapsImport.buscarLink(clip) ?: "")
        }
        val marco = android.widget.FrameLayout(this).apply {
            val m = (20 * resources.displayMetrics.density).toInt()
            setPadding(m, m / 2, m, 0); addView(campo)
        }
        MaterialAlertDialogBuilder(this).setTitle("Importar de Google Maps")
            .setMessage("Pega el link de la lista guardada (en Google Maps: Guardado → la lista → Compartir → Copiar link). " +
                "Los puntos quedan exactamente donde están en Google Maps.")
            .setView(marco)
            .setPositiveButton("Importar") { _, _ ->
                val link = GoogleMapsImport.buscarLink(campo.text.toString()) ?: campo.text.toString().trim()
                if (link.isBlank()) return@setPositiveButton
                importarDeMaps(link)
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun importarDeMaps(link: String) {
        Toast.makeText(this, "Leyendo la lista de Google Maps…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { GoogleMapsImport.importar(link) } }
            res.onSuccess { guardarImportada(it) }
                .onFailure {
                    MaterialAlertDialogBuilder(this@MainActivity).setTitle("No se pudo importar")
                        .setMessage((it.message ?: "Sin conexión") + "\n\nRevisa tu internet y que el link sea de una lista compartida.")
                        .setPositiveButton("Aceptar", null).show()
                }
        }
    }

    private fun guardarImportada(r: GoogleMapsImport.Resultado) {
        val v = layoutInflater.inflate(R.layout.dialog_ruta, null)
        val nombre = v.findViewById<EditText>(R.id.nombre)
        val dia = v.findViewById<Spinner>(R.id.dia)
        dia.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, Ruta.DIAS)
        nombre.setText(r.nombre)
        dia.setSelection(Ruta.DIAS.indexOfFirst { d -> r.nombre.contains(d, ignoreCase = true) && d != "Sin día" }.takeIf { it > 0 } ?: 0)
        MaterialAlertDialogBuilder(this).setTitle("${r.paradas.size} lugares encontrados")
            .setView(v)
            .setPositiveButton("Guardar ruta") { _, _ ->
                val nueva = Ruta(nombre = nombre.text.toString().trim().ifBlank { r.nombre }, dia = dia.selectedItemPosition,
                    paradas = r.paradas.toMutableList())
                Almacen.rutas(this).add(nueva); Almacen.guardar(this); refrescar()
                Toast.makeText(this, "Ruta guardada con ${r.paradas.size} clientes en el mismo orden de la lista", Toast.LENGTH_LONG).show()
                startActivity(Intent(this, RutaActivity::class.java).putExtra("id", nueva.id))
            }
            .setNegativeButton("Cancelar", null).show()
    }

    // ---- actualización de la app (mismo sistema que Wifi Manager) ----
    private fun buscarActualizacion(avisarSiNoHay: Boolean) {
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                try { Updater.check() } catch (e: Exception) { Updater.Result(false, 0, e.message ?: "Sin conexión") }
            }
            if (r.hayNueva) {
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("Nueva versión")
                    .setMessage("Hay una versión nueva (v${r.versionRemota}). ¿Descargar e instalar? Tus rutas no se borran.")
                    .setPositiveButton("Actualizar") { _, _ -> descargarEInstalar() }
                    .setNegativeButton("Ahora no", null).show()
            } else if (avisarSiNoHay) Toast.makeText(this@MainActivity, r.nota, Toast.LENGTH_SHORT).show()
        }
    }

    private fun descargarEInstalar() {
        Toast.makeText(this, "Descargando…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                try { Result.success(Updater.download(this@MainActivity)) } catch (e: Exception) { Result.failure(e) }
            }
            res.onSuccess { instalar(it) }
                .onFailure { Toast.makeText(this@MainActivity, "No se pudo descargar: ${it.message}", Toast.LENGTH_LONG).show() }
        }
    }

    private fun instalar(file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Permiso para actualizar")
                .setMessage("Activa \"Permitir de esta fuente\" para Mis Rutas y vuelve a tocar Buscar actualización.")
                .setPositiveButton("Abrir ajustes") { _, _ ->
                    startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                }
                .setNegativeButton("Cancelar", null).show()
            return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}
