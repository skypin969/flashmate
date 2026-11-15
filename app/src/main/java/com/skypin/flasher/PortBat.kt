package com.skypin.flasher

/** Nama file .bat yang dikenal untuk paket FLASH ROM PORT. Nama lain tidak dicari, jadi paketnya ditolak. */
val PORT_BAT_NAMES = listOf("DragonX_Installer.bat", "flash_all.bat")

/**
 * Hasil pemeriksaan file .bat untuk satu menu.
 * - hasChoices: true kalau .bat punya pertanyaan (Ada pilihan), false kalau tidak (Tanpa pilihan).
 * - superFile: nama file super yang dibaca dari .bat, misalnya "images/super.img". Hanya terisi kalau langkahnya cocok.
 * - problem: alasan JALANKAN dimatikan. Null kalau .bat boleh dijalankan.
 */
data class PortBatCheck(
    val name: String,
    val codename: String?,
    val hasChoices: Boolean,
    val superFile: String?,
    val problem: String?
)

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

/*
 * Pembaca langkah .bat, dibuat tertutup (fail closed).
 * Baris kosong, echo, rem, ::, cd %~dp0, dan pause dilewati karena tidak mengubah HP.
 * Baris lain hanya diterima kalau cocok dengan daftar di bawah. Baris lain selain itu membuat paket ditolak.
 */

/** echo tidak boleh punya > < | &, supaya tidak bisa menyelipkan perintah lain. */
private val BENIGN_ECHO = Regex("@?echo\\b[^<>|&]*", RegexOption.IGNORE_CASE)
private val BENIGN_REM = Regex("rem(\\s.*)?|::.*", RegexOption.IGNORE_CASE)
private val BENIGN_EXACT = listOf("pause", "cd %~dp0", "set device=unknown")

/** Baris tetap DragonX malachite. Kuncinya huruf kecil, nilainya bentuk standar yang dibandingkan. */
private val EXACT_STEPS: Map<String, String> = mapOf(
    """for /f "tokens=2" %%d in ('bin\windows\fastboot.exe getvar product 2^>^&1 ^| findstr /l /b /c:"product:"') do set device=%%d""" to "DEVICE READ",
    """set fastboot=bin\windows\fastboot.exe""" to "SET fastboot bin/windows/fastboot.exe",
    "if not exist \"%fastboot%\" (" to "IF_NOT_EXIST fastboot",
    "if not exist \"%super_img_file%\" (" to "IF_NOT_EXIST super_img_file",
    "exit /b 1" to "EXIT 1",
    ")" to "CLOSE",
    ") else (" to "ELSE",
    "set /p wipe_choice=enter y or n:" to "ASK wipe_choice",
    "if not defined wipe_choice set wipe_choice=y" to "DEFAULT wipe_choice Y",
    "if /i \"%wipe_choice%\" == \"y\" (" to "IF wipe_choice y",
    "set /p root_choice=enter 1, 2, 3, or 4:" to "ASK root_choice",
    "if not defined root_choice set root_choice=4" to "DEFAULT root_choice ${PortRoot.NONE.number}",
    "if \"%wipe_required%\" == \"true\" (" to "IF wipe_required true",
    "if errorlevel 2 (" to "IF errorlevel 2",
    "choice /c rs /t 10 /d s /n >nul" to "CHOICE RS",
    "%fastboot% set_active a" to "FB set_active a",
    "%fastboot% flash super \"%super_img_file%\"" to "FB flash super VAR super_img_file",
    "%fastboot% flash init_boot %init_boot_image%" to "FB flash init_boot VAR init_boot_image",
    "%fastboot% reboot" to "FB reboot",
    "%fastboot% reboot recovery" to "FB reboot recovery"
)

/** Baris dengan nilai yang bisa berubah: nama super, nilai wipe, cabang root, dan langkah flash, erase, atau device. */
private val SUPER_SET = Regex("""set\s+super_img_file=(images\\[a-z0-9_.\-]+\.img)""", RegexOption.IGNORE_CASE)
private val DEVICE_IF = Regex("""if\s+["]%device%["]\s+neq\s+["]([a-z0-9_]+)["]\s+\(""", RegexOption.IGNORE_CASE)
private val ROOT_IF = Regex("""if\s+["]%root_choice%["]\s+==\s+["]([1-4])["]\s+\(""", RegexOption.IGNORE_CASE)
private val ROOT_ELSE_IF = Regex("""\)\s+else\s+if\s+["]%root_choice%["]\s+==\s+["]([1-4])["]\s+\(""", RegexOption.IGNORE_CASE)
private val WIPE_SET = Regex("""set\s+["]wipe_required=(true|false)["]""", RegexOption.IGNORE_CASE)
private val INIT_SET = Regex("""set\s+["]init_boot_image=(images\\[a-z0-9_.\-]+\.img)["]""", RegexOption.IGNORE_CASE)
private val FLASH = Regex("""%fastboot%\s+flash\s+([a-z0-9_]+)\s+(images\\[a-z0-9_.\-]+\.img)""", RegexOption.IGNORE_CASE)
private val ERASE = Regex("""%fastboot%\s+erase\s+(metadata|userdata|frp)""", RegexOption.IGNORE_CASE)

/** Satu langkah yang dikenali: nomor baris, teks asli, dan bentuk standarnya untuk dibandingkan. */
private class BatStep(val no: Int, val raw: String, val canon: String)

/** Hasil membaca .bat: langkah yang dikenali, nama super, dan baris pertama yang tidak dikenali (kalau ada). */
private class BatScan {
    val steps = ArrayList<BatStep>()
    var superFile: String? = null
    var unknown: BatStep? = null
}

private fun isBenign(line: String): Boolean =
    BENIGN_ECHO.matches(line) || BENIGN_REM.matches(line) || BENIGN_EXACT.any { line.equals(it, ignoreCase = true) }

/** Bentuk standar satu baris yang dikenali, atau null kalau baris tidak dikenali. */
private fun canonicalOf(line: String, scan: BatScan): String? {
    EXACT_STEPS[line.lowercase()]?.let { return it }
    SUPER_SET.matchEntire(line)?.let {
        scan.superFile = it.groupValues[1].replace('\\', '/')
        return "SET super_img_file <SUPER>"
    }
    DEVICE_IF.matchEntire(line)?.let { return "IF device neq ${it.groupValues[1].lowercase()}" }
    ROOT_IF.matchEntire(line)?.let { return "IF root_choice ${it.groupValues[1]}" }
    ROOT_ELSE_IF.matchEntire(line)?.let { return "ELSEIF root_choice ${it.groupValues[1]}" }
    WIPE_SET.matchEntire(line)?.let { return "SET wipe_required ${it.groupValues[1].lowercase()}" }
    INIT_SET.matchEntire(line)?.let { return "SET init_boot ${it.groupValues[1].replace('\\', '/')}" }
    FLASH.matchEntire(line)?.let {
        return "FB flash ${it.groupValues[1].lowercase()} ${it.groupValues[2].replace('\\', '/')}"
    }
    ERASE.matchEntire(line)?.let { return "FB erase ${it.groupValues[1].lowercase()}" }
    return null
}

/** Membaca semua baris .bat. Berhenti di baris tidak dikenali pertama. */
private fun scanBat(text: String): BatScan {
    val scan = BatScan()
    val lines = text.split("\n")
    for (i in lines.indices) {
        val line = lines[i].trim()
        if (line.isEmpty() || isBenign(line)) continue
        // Baris yang berakhir ^ menyambung ke baris berikutnya, jadi tidak bisa dibaca dengan aman
        val canon = if (line.endsWith("^")) null else canonicalOf(line, scan)
        if (canon == null) {
            scan.unknown = BatStep(i + 1, line, "")
            break
        }
        scan.steps.add(BatStep(i + 1, line, canon))
    }
    return scan
}

/**
 * Langkah DragonX malachite, urutannya sama dengan DragonX_Installer.bat.
 * Nama file super tidak ditulis di sini karena dibaca dari .bat, jadi dipakai tanda <SUPER>.
 */
private fun dragonxSteps(): List<String> {
    val s = ArrayList<String>()
    s.addAll(listOf("DEVICE READ", "IF device neq $PORT_PRODUCT", "EXIT 1", "CLOSE"))
    s.addAll(listOf("SET fastboot bin/windows/fastboot.exe", "IF_NOT_EXIST fastboot", "EXIT 1", "CLOSE"))
    s.addAll(listOf("SET super_img_file <SUPER>", "IF_NOT_EXIST super_img_file", "EXIT 1", "CLOSE"))
    s.addAll(
        listOf(
            "ASK wipe_choice", "DEFAULT wipe_choice Y", "IF wipe_choice y",
            "SET wipe_required true", "ELSE", "SET wipe_required false", "CLOSE"
        )
    )
    s.addAll(listOf("ASK root_choice", "DEFAULT root_choice ${PortRoot.NONE.number}"))
    s.addAll(listOf("IF root_choice ${PortRoot.KSU.number}", "SET init_boot ${PortRoot.KSU.file}"))
    s.addAll(listOf("ELSEIF root_choice ${PortRoot.KOW.number}", "SET init_boot ${PortRoot.KOW.file}"))
    s.addAll(listOf("ELSEIF root_choice ${PortRoot.MAGISK.number}", "SET init_boot ${PortRoot.MAGISK.file}"))
    s.addAll(listOf("ELSE", "SET init_boot ${PortRoot.NONE.file}", "CLOSE"))
    s.add("FB set_active a")
    for ((part, file) in PORT_PARTS) s.add("FB flash $part $file")
    s.add("FB flash super VAR super_img_file")
    s.add("FB flash init_boot VAR init_boot_image")
    s.addAll(listOf("IF wipe_required true", "FB erase metadata", "FB erase userdata", "FB erase frp", "CLOSE"))
    s.addAll(listOf("CHOICE RS", "IF errorlevel 2", "FB reboot", "ELSE", "FB reboot recovery", "CLOSE"))
    return s
}

/** Nama cara kerja untuk pesan: "Ada pilihan" atau "Tanpa pilihan". */
private fun modeName(withChoices: Boolean): String =
    if (withChoices) tr("Ada pilihan", "With choices") else tr("Tanpa pilihan", "No choices")

/**
 * Memeriksa file .bat paket untuk satu menu. [withChoices] = true untuk menu ADA PILIHAN, false untuk TANPA PILIHAN.
 * Urutannya: file ada, kode perangkat cocok, cara kerja cocok dengan menu, lalu langkah cocok dengan DragonX malachite.
 * Menu TANPA PILIHAN belum punya daftar langkah yang disetujui, jadi selalu ditolak di langkah terakhir.
 */
fun checkPortBat(src: RomSource, withChoices: Boolean): PortBatCheck {
    val fileName = findPortBat(src) ?: return PortBatCheck(
        name = "",
        codename = null,
        hasChoices = false,
        superFile = null,
        problem = tr(
            "File .bat paket tidak ditemukan, atau ada lebih dari satu. Nama yang dikenal: ${PORT_BAT_NAMES.joinToString(" atau ")}.",
            "The package .bat file was not found, or there is more than one. Known names: ${PORT_BAT_NAMES.joinToString(" or ")}."
        )
    )
    // Tanda urutan byte (BOM) di awal file dibuang supaya baris pertama tetap terbaca
    val text = (src.readText(fileName) ?: "").removePrefix("\uFEFF")
    val codename = NEQ_CODE.find(text)?.groupValues?.getOrNull(1)
        ?: PRODUCT_CODE.find(text)?.groupValues?.getOrNull(1)
    val hasChoices = HAS_CHOICES.containsMatchIn(text)
    fun fail(problem: String) = PortBatCheck(fileName, codename, hasChoices, null, problem)

    val code = codename ?: return fail(
        tr("Kode perangkat di $fileName tidak terbaca.", "The device code in $fileName could not be read.")
    )
    if (code != PORT_PRODUCT) return fail(
        tr(
            "$fileName untuk perangkat \"$code\", bukan $PORT_PRODUCT (${marketName(PORT_PRODUCT)}).",
            "$fileName is for device \"$code\", not $PORT_PRODUCT (${marketName(PORT_PRODUCT)})."
        )
    )
    if (hasChoices != withChoices) {
        val mode = modeName(hasChoices)
        return fail(
            tr(
                "Cara kerja file .bat di folder ini: $mode. Pilih menu $mode untuk file ini.",
                "The .bat file here works as: $mode. Choose the menu \"$mode\" for this file."
            )
        )
    }
    if (!withChoices) return fail(
        tr(
            "$fileName cara kerjanya Tanpa pilihan. Langkah untuk jenis ini belum disetujui di FLASH ROM PORT, jadi belum bisa dijalankan.",
            "$fileName works with no choices. Steps for this kind of file are not approved in FLASH ROM PORT yet, so it cannot run."
        )
    )

    val scan = scanBat(text)
    val unknown = scan.unknown
    if (unknown != null) return fail(
        tr(
            "$fileName punya baris yang tidak dikenali di baris ${unknown.no}: ${unknown.raw}. Paket ditolak supaya aman.",
            "$fileName has a line that is not known, at line ${unknown.no}: ${unknown.raw}. The package is rejected to stay safe."
        )
    )
    val superFile = scan.superFile ?: return fail(
        tr("Nama file super di $fileName tidak terbaca.", "The super file name in $fileName could not be read.")
    )
    val expected = dragonxSteps()
    for (i in 0 until maxOf(expected.size, scan.steps.size)) {
        val want = expected.getOrNull(i)
        val got = scan.steps.getOrNull(i)
        if (got == null) return fail(
            tr(
                "Langkah di $fileName kurang dari DragonX malachite yang dikenal. Paket ditolak.",
                "$fileName has fewer steps than the known DragonX malachite steps. The package is rejected."
            )
        )
        if (want != got.canon) return fail(
            tr(
                "Langkah di $fileName tidak sama dengan DragonX malachite yang dikenal, mulai dari baris ${got.no}: ${got.raw}. Paket ditolak.",
                "Steps in $fileName do not match the known DragonX malachite steps, starting at line ${got.no}: ${got.raw}. The package is rejected."
            )
        )
    }
    return PortBatCheck(fileName, code, hasChoices, superFile, null)
}
