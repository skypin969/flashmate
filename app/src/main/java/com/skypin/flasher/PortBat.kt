package com.skypin.flasher

/** Nama file .bat yang dikenal untuk paket FLASH ROM PORT. Nama lain tidak dicari, jadi paketnya ditolak. */
val PORT_BAT_NAMES = listOf("DragonX_Installer.bat", "flash_all.bat")

/** Isi penting dari satu file .bat: kode perangkat yang diminta, dan ada tidaknya pertanyaan ke pengguna. */
data class PortBatInfo(val name: String, val codename: String?, val hasChoices: Boolean)

/** Baris pengecekan kode perangkat: "neq" (DragonX) atau "product:" lewat findstr (Krish, XinUI). */
private val NEQ_CODE = Regex("neq\\s+\"([a-z0-9_]+)\"", RegexOption.IGNORE_CASE)
private val PRODUCT_CODE = Regex("product:\\s*\\*?\\s*([a-z0-9_]+)", RegexOption.IGNORE_CASE)

/** Pertanyaan ke pengguna: "set /p" atau "choice". Tanpa keduanya, .bat berjalan tanpa pilihan. */
private val HAS_CHOICES = Regex("set\\s+/p\\b|\\bchoice\\s", RegexOption.IGNORE_CASE)

/** Mencari file .bat paket dari daftar nama yang dikenal. Null kalau tidak ada, atau kalau ada lebih dari satu. */
fun findPortBat(src: RomSource): String? {
    val found = PORT_BAT_NAMES.filter { src.exists(it) }
    return if (found.size == 1) found[0] else null
}

/** Membaca kode perangkat dan ada tidaknya pertanyaan dari isi file .bat. */
fun readPortBat(src: RomSource, name: String): PortBatInfo {
    val text = src.readText(name).orEmpty()
    val codename = NEQ_CODE.find(text)?.groupValues?.getOrNull(1)
        ?: PRODUCT_CODE.find(text)?.groupValues?.getOrNull(1)
    return PortBatInfo(name, codename, HAS_CHOICES.containsMatchIn(text))
}

/**
 * Alasan paket tidak boleh dijalankan menurut file .bat-nya, atau null kalau sudah cocok.
 * Dibuat tertutup: kalau ada yang tidak terbaca, paket ditolak.
 */
fun checkPortBat(src: RomSource): String? {
    val name = findPortBat(src) ?: return tr(
        "File .bat paket tidak ditemukan, atau ada lebih dari satu. Nama yang dikenal: ${PORT_BAT_NAMES.joinToString(" atau ")}.",
        "The package .bat file was not found, or there is more than one. Known names: ${PORT_BAT_NAMES.joinToString(" or ")}."
    )
    val info = readPortBat(src, name)
    val code = info.codename ?: return tr(
        "Kode perangkat di $name tidak terbaca.",
        "The device code in $name could not be read."
    )
    if (code != PORT_PRODUCT) return tr(
        "$name untuk perangkat \"$code\", bukan $PORT_PRODUCT (${marketName(PORT_PRODUCT)}).",
        "$name is for device \"$code\", not $PORT_PRODUCT (${marketName(PORT_PRODUCT)})."
    )
    if (!info.hasChoices) return tr(
        "$name cara kerjanya Tanpa pilihan (tidak ada pertanyaan di .bat). Menu Tanpa pilihan belum ada di FLASH ROM PORT.",
        "$name works as no-choice (no questions in the .bat). The no-choice menu is not in FLASH ROM PORT yet."
    )
    return null
}
