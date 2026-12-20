package com.rutasclientes.app

import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Registro de cada visita: si pidió cambios (producto caducado/dañado) o no, y comentarios. */
data class Visita(
    val fecha: Long = System.currentTimeMillis(),
    val resultado: String = "VISITADA",   // VISITADA | NO_VISITADA
    val cambios: String = "",             // NO | SI | "" (no se registró)
    val detalle: String = "",             // qué cambió (ej. "3 Danonino fresa caducados")
    val comentario: String = "",
    val compro: String = "",              // SI | NO | "" (no se registró)
    val motivo: String = "",              // por qué no compró / no se visitó (ej. "Estaba cerrado")
) {
    fun toJson() = JSONObject().put("fecha", fecha).put("resultado", resultado).put("cambios", cambios)
        .put("detalle", detalle).put("comentario", comentario).put("compro", compro).put("motivo", motivo)

    /** Una línea corta para la lista / el aviso. */
    fun resumen(): String {
        val f = Visitas.fecha(fecha)
        if (resultado == "NO_VISITADA") return "$f: ✕ no se visitó" + (motivo.ifBlank { comentario }).let { if (it.isNotBlank()) " ($it)" else "" }
        val compra = when (compro) {
            "SI" -> "🛒 compró · "
            "NO" -> "no compró" + (if (motivo.isNotBlank()) " ($motivo)" else "") + " · "
            else -> ""
        }
        val c = when (cambios) {
            "NO" -> "NO pidió cambios"
            "SI" -> "SÍ cambios" + if (detalle.isNotBlank()) ": $detalle" else ""
            else -> "visitado"
        }
        return "$f: $compra$c" + if (comentario.isNotBlank()) " · $comentario" else ""
    }

    companion object {
        fun fromJson(o: JSONObject) = Visita(o.optLong("fecha"), o.optString("resultado", "VISITADA"),
            o.optString("cambios"), o.optString("detalle"), o.optString("comentario"),
            o.optString("compro"), o.optString("motivo"))
    }
}

object Visitas {
    private val fmt = SimpleDateFormat("EEE d MMM", Locale("es", "MX"))
    private val fmtLargo = SimpleDateFormat("EEE d MMM yyyy, HH:mm", Locale("es", "MX"))
    fun fecha(t: Long): String = fmt.format(Date(t))

    fun ultima(p: Parada) = p.historial.lastOrNull()
    /** Última visita en la que SÍ se registró si pidió cambios o no. */
    fun ultimaConRespuesta(p: Parada) = p.historial.lastOrNull { it.cambios.isNotBlank() }

    val MOTIVOS_SIN_COMPRA = listOf("Tenía producto", "Sin dinero", "No estaba el encargado", "Lo pide otro día", "Otro")
    val MOTIVOS_NO_VISITA = listOf("🔒 Estaba cerrado", "⏱ No alcancé (tiempo)", "👤 No estaba el encargado", "🚫 No quiso atender", "🚧 No se pudo llegar", "✏️ Otro motivo…")

    /**
     * Pantalla al marcar ✓: ¿compró o no?, ¿pidió cambios?, comentario. Muestra lo que dijo la visita anterior.
     * @param alGuardar recibe la visita.
     */
    fun dialogo(ctx: Context, p: Parada, alGuardar: (Visita?) -> Unit) {
        val d = ctx.resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()
        val caja = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(px(22), px(6), px(22), 0) }
        fun titulo(t: String) = TextView(ctx).apply {
            text = t; textSize = 13f; setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#6E6E73")); setPadding(0, px(12), 0, px(4))
        }

        ultimaConRespuesta(p)?.let { prev ->
            val sinCambios = prev.cambios == "NO"
            caja.addView(TextView(ctx).apply {
                text = (if (sinCambios) "⚠ OJO: " else "ℹ Visita anterior: ") + prev.resumen() +
                    if (sinCambios) "\nSi hoy pide cambio de caducados, la vez pasada dijo que NO tenía." else ""
                setTextColor(if (sinCambios) Color.parseColor("#C62828") else Color.parseColor("#1C1C1E")); textSize = 13f
                setPadding(px(12), px(10), px(12), px(10))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 14 * d; setColor(if (sinCambios) Color.parseColor("#FFECEB") else Color.parseColor("#F2F3F8"))
                }
            })
        }

        // ¿Compró?
        fun botonOpcion(t: String) = com.google.android.material.button.MaterialButton(ctx, null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            id = View.generateViewId(); text = t; isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, px(52), 1f)
        }
        caja.addView(titulo("¿COMPRÓ?"))
        val grupoCompra = com.google.android.material.button.MaterialButtonToggleGroup(ctx).apply { isSingleSelection = true }
        val bSi = botonOpcion("🛒 Sí compró"); val bNo = botonOpcion("No compró")
        grupoCompra.addView(bSi); grupoCompra.addView(bNo)
        caja.addView(grupoCompra, LinearLayout.LayoutParams(-1, -2))
        fun chips(opciones: List<String>) = com.google.android.material.chip.ChipGroup(ctx).apply {
            isSingleSelection = true
            opciones.forEach { o -> addView(com.google.android.material.chip.Chip(ctx).apply { id = View.generateViewId(); text = o; isCheckable = true }) }
        }
        val motivos = chips(MOTIVOS_SIN_COMPRA).apply { visibility = View.GONE }
        caja.addView(motivos)
        grupoCompra.addOnButtonCheckedListener { _, id, checked ->
            if (id == bNo.id) motivos.visibility = if (checked) View.VISIBLE else View.GONE
        }

        caja.addView(titulo("¿PIDIÓ CAMBIOS (MERMA)?"))
        val grupoCambios = com.google.android.material.button.MaterialButtonToggleGroup(ctx).apply { isSingleSelection = true }
        val cNo = botonOpcion("No pidió"); val cSi = botonOpcion("Sí pidió")
        grupoCambios.addView(cNo); grupoCambios.addView(cSi)
        caja.addView(grupoCambios, LinearLayout.LayoutParams(-1, -2))
        val detalle = EditText(ctx).apply {
            hint = "¿Qué y cuánto? (ej. 4 Danonino fresa caducado)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            visibility = View.GONE
        }
        caja.addView(detalle)
        grupoCambios.addOnButtonCheckedListener { _, id, checked ->
            if (id == cSi.id) detalle.visibility = if (checked) View.VISIBLE else View.GONE
        }
        val comentario = EditText(ctx).apply {
            hint = "Comentario (pedido, encargado, acuerdo…)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        caja.addView(comentario, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })

        MaterialAlertDialogBuilder(ctx).setTitle("✓ Visita a ${p.nombre}")
            .setView(android.widget.ScrollView(ctx).apply { addView(caja) })
            .setPositiveButton("Guardar visita") { _, _ ->
                val compro = when (grupoCompra.checkedButtonId) { bSi.id -> "SI"; bNo.id -> "NO"; else -> "" }
                val motivo = if (compro == "NO") motivos.checkedChipId.takeIf { it != View.NO_ID }
                    ?.let { motivos.findViewById<com.google.android.material.chip.Chip>(it).text.toString() } ?: "" else ""
                val c = when (grupoCambios.checkedButtonId) { cNo.id -> "NO"; cSi.id -> "SI"; else -> "" }
                alGuardar(Visita(cambios = c, detalle = if (c == "SI") detalle.text.toString().trim() else "",
                    comentario = comentario.text.toString().trim(), compro = compro, motivo = motivo))
            }
            .setNeutralButton("Solo marcar") { _, _ -> alGuardar(Visita()) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /** ✕: un toque para decir por qué no se visitó. */
    fun motivoNoVisita(ctx: Context, p: Parada, alElegir: (Visita) -> Unit) {
        MaterialAlertDialogBuilder(ctx).setTitle("✕ ¿Por qué no se visitó ${p.nombre}?")
            .setItems(MOTIVOS_NO_VISITA.toTypedArray()) { _, w ->
                if (w == MOTIVOS_NO_VISITA.size - 1) {
                    val et = EditText(ctx).apply { hint = "Motivo"; setPadding(48, 32, 48, 32) }
                    MaterialAlertDialogBuilder(ctx).setTitle("Otro motivo").setView(et)
                        .setPositiveButton("Guardar") { _, _ -> alElegir(Visita(resultado = "NO_VISITADA", motivo = et.text.toString().trim().ifBlank { "Otro" })) }
                        .setNegativeButton("Cancelar", null).show()
                } else alElegir(Visita(resultado = "NO_VISITADA", motivo = MOTIVOS_NO_VISITA[w].substringAfter(" ")))
            }
            .setNegativeButton("Cancelar", null).show()
    }

    /** Historial completo de un cliente, con opción de mandarlo por WhatsApp como evidencia. */
    fun historial(ctx: Context, p: Parada) {
        val texto = if (p.historial.isEmpty()) "Aún no hay visitas registradas."
            else p.historial.asReversed().joinToString("\n\n") { v ->
                fmtLargo.format(Date(v.fecha)) + "\n" + v.resumen().substringAfter(": ")
            }
        MaterialAlertDialogBuilder(ctx).setTitle("📋 Visitas de ${p.nombre}").setMessage(texto)
            .setPositiveButton("Cerrar", null)
            .apply {
                if (p.historial.isNotEmpty()) setNeutralButton("Compartir") { _, _ ->
                    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, "Historial de visitas – ${p.nombre}\n\n$texto")
                    }, "Compartir historial"))
                }
            }.show()
    }
}
