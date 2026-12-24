package com.tertiaryinfotech.lahlahpdf.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.addJsonArray
import java.util.UUID
import kotlin.math.max

/** A saved handwritten signature: vector strokes, so it stays sharp at any size. Same JSON as the other LahLah PDF apps. */
data class Signature(
    val id: String,
    val name: String,
    /** Seconds since 2001-01-01T00:00:00Z (Apple reference date). */
    val createdAt: Double,
    /** Smoothed strokes in unit space: x and y in 0...1, origin top-left, y grows down. */
    val strokes: List<List<Pt>>,
    /** Width ÷ height of the signature box. */
    val aspectRatio: Float,
    val source: String = "phone",
) {
    val createdMillis: Long get() = APPLE_EPOCH_MS + (createdAt * 1000).toLong()

    fun toJson(): String = buildJsonObject {
        put("id", id)
        put("name", name)
        put("createdAt", createdAt)
        put("source", source)
        putJsonArray("strokes") {
            strokes.forEach { stroke -> addJsonArray { stroke.forEach { p -> addJsonArray { add(p.x); add(p.y) } } } }
        }
        put("aspectRatio", aspectRatio)
    }.toString()

    /**
     * An ink annotation showing the signature upright on screen, centred on [center] (page space),
     * [displayWidth] points wide, kept inside the page.
     */
    fun toInk(page: PageInfo, center: Pt, displayWidth: Float, color: Rgb = SIGNATURE_INK): InkAnn {
        val w = displayWidth
        val h = w / aspectRatio
        val frame = Box.of(listOf(Pt(0f, 0f), Pt(w, 0f), Pt(0f, h), Pt(w, h)).map { rotateCcw(it, page.rotation) })!!
        val v = page.view
        val bx = (center.x - frame.w / 2).coerceIn(v.x, max(v.x, v.right - frame.w))
        val by = (center.y - frame.h / 2).coerceIn(v.y, max(v.y, v.top - frame.h))
        val paths = strokes.map { s ->
            s.map { u ->
                val r = rotateCcw(Pt(u.x * w, (1 - u.y) * h), page.rotation)
                Pt(bx + r.x - frame.x, by + r.y - frame.y)
            }
        }
        return InkAnn(newId(), page.id, color, paths, (w * 0.012f).coerceIn(1f, 3f), 1f, signature = true)
    }

    companion object {
        const val APPLE_EPOCH_MS = 978_307_200_000L

        /** Builds a signature from raw strokes in any top-left-origin space. Null when nothing was drawn. */
        fun make(name: String, raw: List<List<Pt>>, now: Long = System.currentTimeMillis()): Signature? {
            val cleaned = raw.map { s -> thin(s.filter { it.x.isFinite() && it.y.isFinite() }, 1f) }.filter { it.isNotEmpty() }
            val box = Box.of(cleaned.flatten()) ?: return null
            val pad = max(box.w, box.h) * 0.05f + 2
            var width = box.w + 2 * pad
            var height = box.h + 2 * pad
            // Keep the box between 1:2 and 8:1 so a dot or a flat line still places sensibly.
            if (width / height > 8) height = width / 8
            if (width / height < 0.5f) width = height * 0.5f
            val ox = box.center.x - width / 2
            val oy = box.center.y - height / 2
            val strokes = cleaned.map { s -> smooth(s).map { Pt((it.x - ox) / width, (it.y - oy) / height) } }
            return Signature(UUID.randomUUID().toString().uppercase(), name.trim().ifEmpty { "Signature" },
                (now - APPLE_EPOCH_MS) / 1000.0, strokes, width / height)
        }

        fun parse(json: String): Signature? = runCatching {
            val o: JsonObject = Json.parseToJsonElement(json).jsonObject
            val aspect = o.getValue("aspectRatio").jsonPrimitive.float
            require(aspect > 0)
            Signature(
                id = o.getValue("id").jsonPrimitive.content,
                name = o.getValue("name").jsonPrimitive.content,
                createdAt = (o["createdAt"] as? JsonPrimitive)?.double ?: 0.0,
                strokes = o.getValue("strokes").jsonArray.map { s ->
                    s.jsonArray.map { p -> (p as JsonArray).let { Pt(it[0].jsonPrimitive.float, it[1].jsonPrimitive.float) } }
                },
                aspectRatio = aspect,
                source = (o["source"] as? JsonPrimitive)?.content ?: "phone",
            )
        }.getOrNull()
    }
}
