package com.racoonair.mapper.mav

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * MAVLink v1/v2 mínimo: lectura (v1 y v2, sin firma) y escritura (v2) de los mensajes de [MavDefs].
 * Los campos van por nombre (como en pymavlink), así el código del enlace se lee igual que la especificación.
 */
internal enum class T(val size: Int) { U8(1), I8(1), CH(1), U16(2), I16(2), U32(4), I32(4), F32(4), U64(8), I64(8), F64(8) }

internal class F(val name: String, val type: T, val arrayLen: Int) {
    val bytes get() = type.size * maxOf(1, arrayLen)
}

internal class MsgDef(val id: Int, val name: String, val crcExtra: Int, val fields: List<F>) {
    val length = fields.sumOf { it.bytes }
}

/** Un mensaje recibido o por enviar. Los números van como Double/Long; los char[] como String; otros arrays como DoubleArray. */
class MavMsg(val id: Int, val name: String, val sysId: Int, val compId: Int, val f: Map<String, Any>) {
    fun d(k: String): Double = when (val v = f[k]) { is Number -> v.toDouble(); else -> 0.0 }
    fun i(k: String): Int = d(k).toInt()
    fun l(k: String): Long = when (val v = f[k]) { is Long -> v; is Number -> v.toLong(); else -> 0L }
    fun s(k: String): String = f[k] as? String ?: ""
    fun arr(k: String): DoubleArray = f[k] as? DoubleArray ?: DoubleArray(0)
    override fun toString() = "$name($sysId/$compId) $f"
}

object Mav {
    const val STX_V1 = 0xFE
    const val STX_V2 = 0xFD

    /** CRC-16/MCRF4XX (X.25) que usa MAVLink. */
    fun crc(buf: ByteArray, off: Int, len: Int, extra: Int): Int {
        var c = 0xFFFF
        fun acc(b: Int) {
            var t = (b xor (c and 0xFF)) and 0xFF
            t = (t xor (t shl 4)) and 0xFF
            c = ((c ushr 8) xor (t shl 8) xor (t shl 3) xor (t ushr 4)) and 0xFFFF
        }
        for (k in off until off + len) acc(buf[k].toInt() and 0xFF)
        acc(extra)
        return c
    }

    internal fun decodePayload(def: MsgDef, p: ByteArray, off: Int, len: Int): Map<String, Any> {
        // MAVLink 2 recorta los ceros del final: se rellena hasta la longitud completa.
        val full = ByteArray(maxOf(def.length, len))
        System.arraycopy(p, off, full, 0, len)
        val bb = ByteBuffer.wrap(full).order(ByteOrder.LITTLE_ENDIAN)
        val out = LinkedHashMap<String, Any>()
        for (fd in def.fields) {
            if (fd.type == T.CH && fd.arrayLen > 0) {
                val start = bb.position(); val raw = ByteArray(fd.arrayLen); bb.get(raw)
                val end = raw.indexOf(0).let { if (it < 0) raw.size else it }
                out[fd.name] = String(raw, 0, end, Charsets.US_ASCII); bb.position(start + fd.arrayLen); continue
            }
            fun one(): Number = when (fd.type) {
                T.U8, T.CH -> bb.get().toInt() and 0xFF
                T.I8 -> bb.get().toInt()
                T.U16 -> bb.short.toInt() and 0xFFFF
                T.I16 -> bb.short.toInt()
                T.U32 -> bb.int.toLong() and 0xFFFFFFFFL
                T.I32 -> bb.int
                T.F32 -> bb.float.toDouble()
                T.U64, T.I64 -> bb.long
                T.F64 -> bb.double
            }
            if (fd.arrayLen > 0) out[fd.name] = DoubleArray(fd.arrayLen) { one().toDouble() } else out[fd.name] = one()
        }
        return out
    }

    internal fun encodePayload(def: MsgDef, v: Map<String, Any>): ByteArray {
        val bb = ByteBuffer.allocate(def.length).order(ByteOrder.LITTLE_ENDIAN)
        for (fd in def.fields) {
            val x = v[fd.name]
            if (fd.type == T.CH && fd.arrayLen > 0) {
                val s = (x as? String ?: "").toByteArray(Charsets.US_ASCII)
                for (k in 0 until fd.arrayLen) bb.put(if (k < s.size) s[k] else 0); continue
            }
            fun put(n: Number) {
                when (fd.type) {
                    T.U8, T.I8, T.CH -> bb.put(n.toInt().toByte())
                    T.U16, T.I16 -> bb.putShort(n.toInt().toShort())
                    T.U32 -> bb.putInt(n.toLong().toInt())
                    T.I32 -> bb.putInt(n.toInt())
                    T.F32 -> bb.putFloat(n.toFloat())
                    T.U64, T.I64 -> bb.putLong(n.toLong())
                    T.F64 -> bb.putDouble(n.toDouble())
                }
            }
            if (fd.arrayLen > 0) {
                val a = x as? DoubleArray ?: DoubleArray(0)
                for (k in 0 until fd.arrayLen) put(if (k < a.size) a[k] else 0.0)
            } else put(x as? Number ?: 0)
        }
        // MAVLink 2: sin ceros finales (mínimo 1 byte).
        val arr = bb.array()
        var n = arr.size
        while (n > 1 && arr[n - 1].toInt() == 0) n--
        return arr.copyOf(n)
    }
}

/** Empaqueta mensajes MAVLink 2 desde la estación (sysid 255, compid 190 = MAV_COMP_ID_MISSIONPLANNER). */
class MavWriter(private val sysId: Int = 255, private val compId: Int = 190) {
    private var seq = 0
    @Synchronized
    fun pack(name: String, fields: Map<String, Any>): ByteArray {
        val def = MavDefs.byName[name] ?: throw IllegalArgumentException("MAVLink: mensaje desconocido $name")
        val p = Mav.encodePayload(def, fields)
        val out = ByteArray(10 + p.size + 2)
        out[0] = Mav.STX_V2.toByte(); out[1] = p.size.toByte(); out[2] = 0; out[3] = 0
        out[4] = (seq++ and 0xFF).toByte(); out[5] = sysId.toByte(); out[6] = compId.toByte()
        out[7] = (def.id and 0xFF).toByte(); out[8] = ((def.id shr 8) and 0xFF).toByte(); out[9] = ((def.id shr 16) and 0xFF).toByte()
        System.arraycopy(p, 0, out, 10, p.size)
        val c = Mav.crc(out, 1, 9 + p.size, def.crcExtra)
        out[10 + p.size] = (c and 0xFF).toByte(); out[11 + p.size] = ((c shr 8) and 0xFF).toByte()
        return out
    }
}

/**
 * Lee un flujo de bytes y saca mensajes MAVLink válidos (v1 o v2). Los mensajes que no conocemos se saltan
 * (no se puede comprobar su CRC sin su crc_extra) y los paquetes corruptos se descartan buscando el siguiente inicio.
 */
class MavParser(private val onMsg: (MavMsg) -> Unit) {
    private val buf = ByteArray(4096)
    private var n = 0
    var crcErrors = 0; private set
    var received = 0; private set

    fun feed(data: ByteArray, len: Int = data.size) {
        var k = 0
        while (k < len) {
            val take = minOf(len - k, buf.size - n)
            System.arraycopy(data, k, buf, n, take); n += take; k += take
            drain()
            if (n == buf.size) n = 0 // basura: no debería pasar
        }
    }

    private fun drain() {
        var pos = 0
        while (true) {
            while (pos < n && (buf[pos].toInt() and 0xFF) != Mav.STX_V2 && (buf[pos].toInt() and 0xFF) != Mav.STX_V1) pos++
            if (pos >= n) { n = 0; return }
            val v2 = (buf[pos].toInt() and 0xFF) == Mav.STX_V2
            val hdr = if (v2) 10 else 6
            if (n - pos < hdr) break
            val plen = buf[pos + 1].toInt() and 0xFF
            val incompat = if (v2) buf[pos + 2].toInt() and 0xFF else 0
            val sig = if (v2 && (incompat and 0x01) != 0) 13 else 0
            val total = hdr + plen + 2 + sig
            if (n - pos < total) break
            val msgId = if (v2) (buf[pos + 7].toInt() and 0xFF) or ((buf[pos + 8].toInt() and 0xFF) shl 8) or ((buf[pos + 9].toInt() and 0xFF) shl 16)
                        else buf[pos + 5].toInt() and 0xFF
            val def = MavDefs.all[msgId]
            if (def == null) { pos += total; continue }
            val c = Mav.crc(buf, pos + 1, hdr - 1 + plen, def.crcExtra)
            val got = (buf[pos + hdr + plen].toInt() and 0xFF) or ((buf[pos + hdr + plen + 1].toInt() and 0xFF) shl 8)
            if (c != got) { crcErrors++; pos += 1; continue }
            val sys = buf[pos + (if (v2) 5 else 3)].toInt() and 0xFF
            val comp = buf[pos + (if (v2) 6 else 4)].toInt() and 0xFF
            received++
            try { onMsg(MavMsg(def.id, def.name, sys, comp, Mav.decodePayload(def, buf, pos + hdr, plen))) } catch (_: Throwable) {}
            pos += total
        }
        if (pos > 0) { System.arraycopy(buf, pos, buf, 0, n - pos); n -= pos }
    }
}
