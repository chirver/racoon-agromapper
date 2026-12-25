package com.racoonair.mapper

/** Lee el listado de un FTP (formato «ls -l» de BusyBox o solo nombres). */
object FtpList {
    class Item(val name: String, val dir: Boolean, val size: Long) {
        val isTif get() = name.endsWith(".tif", true) || name.endsWith(".tiff", true)
    }
    // permisos · enlaces · dueño · grupo · tamaño · mes · día · hora/año · nombre
    private val LS = Regex("^([\\-dl])\\S{9}\\S*\\s+\\d+\\s+\\S+\\s+\\S+\\s+(\\d+)\\s+\\S+\\s+\\d+\\s+\\S+\\s+(.+)$")

    fun parse(raw: String?): List<Item> = (raw ?: "").split('\n').map { it.trim('\r', ' ') }
        .filter { it.isNotEmpty() && !it.startsWith("total ") }
        .map { l ->
            val m = LS.find(l)
            if (m != null) Item(m.groupValues[3].substringBefore(" -> "), m.groupValues[1] != "-", m.groupValues[2].toLong())
            else Item(l.substringAfterLast('/'), !l.contains('.'), -1)
        }.filter { it.name != "." && it.name != ".." }
}
