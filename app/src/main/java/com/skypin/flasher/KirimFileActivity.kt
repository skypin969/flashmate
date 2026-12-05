package com.skypin.flasher

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Path
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.DocumentsContract
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.IOException
import java.util.Locale

/** Tinggi kotak log di layar KIRIM FILE. Sama dengan ADB SIDELOAD. */
private const val KIRIM_LOG_HEIGHT_DP = 188

/** Folder tujuan di hp penerima. Sama dengan KA_TUJUAN di kirim_file_adb.sh. */
private const val KIRIM_TUJUAN = "/sdcard/Download"

/** Izin file di hp penerima (0644), sama dengan adb push. */
private const val KIRIM_MODE = 33188

/** Batas tunggu popup "Izinkan debugging USB" yang disetujui di hp penerima. */
private const val KIRIM_TUNGGU_MS = 30_000

/** Kode permintaan untuk hasil PILIH FILE. */
private const val REQ_KIRIM_PILIH = 4301

/**
 * Layar KIRIM FILE: kirim satu atau beberapa file dari hp ini ke hp penerima lewat kabel OTG.
 * Cara kirimnya sama seperti kirim_file_adb.sh: file masuk ke /sdcard/Download di hp penerima.
 * Pemeriksaan perangkat dan pesan gagal juga mengikuti skrip itu.
 */
class KirimFileActivity : FlasherBase() {

    /** Satu file yang dipilih user. [ukuran] dalam byte. */
    private class Berkas(val uri: Uri, val nama: String, val ukuran: Long)

    private val pilihan = ArrayList<Berkas>()

    /** true setelah CEK PERANGKAT ADB berhasil. Menjadi false jika hp penerima tidak terdeteksi lagi. */
    @Volatile private var siap = false

    /** Hasil kirim terakhir untuk baris keadaan di kartu pilih file. Kosong jika belum pernah kirim. */
    @Volatile private var ringkasan = ""

    private lateinit var deviceLine: TextView
    private lateinit var guideSteps: LinearLayout
    private lateinit var pickNameLine: TextView
    private lateinit var pickStateLine: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Bar status transparan dan halaman digambar sampai atas layar, sama seperti ADB SIDELOAD
        window.statusBarColor = Color.TRANSPARENT
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        buildUi()
        renderGuide()
        applyState()
        refreshDevice()
    }

    override fun onResume() {
        super.onResume()
        refreshDevice()
    }

    override fun onBackPressed() {
        onBack()
    }

    /**
     * Susunan layar: tombol Kembali dan judul, nama hp penerima, kartu langkah, kartu pilih file
     * dengan tombol CEK PERANGKAT ADB di dalamnya, tombol JALANKAN, dan kotak log di bawah.
     */
    private fun buildUi() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(8))
            clipChildren = false
        }

        // Baris atas: tombol Kembali di kiri
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(adbBackButton { onBack() })
        }
        content.addView(topRow)

        // Judul bergradasi oranye, lalu nama hp penerima di bawahnya
        val titleBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        titleBlock.addView(textLine(tr("KIRIM FILE", "SEND FILE"), 22f, medium = true).apply {
            adbGradientText(this)
        })
        deviceLine = textLine("", 13f, color = AdbColor.SEC).apply {
            typeface = Fonts.semibold
            setPadding(0, dp(2), 0, 0)
        }
        titleBlock.addView(deviceLine)
        content.addView(titleBlock)

        // Kartu langkah: judul "Langkah di hp penerima", lalu empat langkah
        val guideCard = adbCard()
        val guideHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }
        guideHead.addView(
            View(this).apply { background = adbOrangeDot() },
            LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) }
        )
        guideHead.addView(
            textLine(tr("Langkah di hp penerima", "Steps on the receiving phone"), 13f, color = AdbColor.PEACH).apply {
                typeface = Fonts.semibold
            }
        )
        guideCard.addView(guideHead)
        guideSteps = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = lp()
            clipChildren = false
        }
        guideCard.addView(guideSteps)
        content.addView(adbFrame(guideCard, 24).apply { layoutParams = lp(top = 12) })

        // Kartu pilih file: baris PILIH FILE, lalu tombol CEK PERANGKAT ADB di dalam kartu yang sama
        val pickCard = adbCard()
        val pickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = adbRowBg(20)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            isClickable = true
            isFocusable = true
            setOnClickListener { pilihFile() }
        }
        val fileTile = FrameLayout(this).apply {
            background = adbOrangeTile(14)
            addView(
                PathIcon(this@KirimFileActivity, AdbColor.INK, 2f) { adbFileIconPath(it) },
                FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
            )
        }
        pickRow.addView(fileTile, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(12) })
        val pickText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pickText.addView(textLine(tr("PILIH FILE", "PICK FILE"), 15f, medium = true, color = AdbColor.TEXT))
        pickNameLine = textLine("", 12f, color = AdbColor.MUTED, mono = true).apply { setPadding(0, dp(2), 0, 0) }
        pickStateLine = textLine("", 12f, color = AdbColor.MUTED, mono = true).apply { setPadding(0, dp(2), 0, 0) }
        pickText.addView(pickNameLine)
        pickText.addView(pickStateLine)
        pickRow.addView(pickText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val glass = FrameLayout(this).apply {
            background = adbGlassCircle()
            addView(
                PathIcon(this@KirimFileActivity, AdbColor.PEACH, 2.4f) { adbChevronPath(it, left = false) },
                FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER)
            )
        }
        pickRow.addView(glass, LinearLayout.LayoutParams(dp(30), dp(30)))
        pickCard.addView(
            pickRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        pickCard.addView(
            adbGhostButton(tr("CEK PERANGKAT ADB", "CHECK ADB DEVICE")) { onCheck() },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(14) }
        )
        content.addView(adbFrame(pickCard, 24).apply { layoutParams = lp(top = 12) })

        // Tombol JALANKAN di luar kartu: oranye dengan kilau putih, tinggi 52 dp
        val sendFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
            addView(
                adbOrangeCta(tr("JALANKAN", "RUN")) { onSend() },
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(52))
            )
        }
        content.addView(sendFrame)

        // Halaman bisa digulir, lalu kotak log dengan tinggi tetap seperti ADB SIDELOAD
        val scroll = ScrollView(this).apply { addView(content) }
        val logFrame = FrameLayout(this).apply {
            addView(
                adbLogBox(),
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            )
            addView(adbBeam(20))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = adbBackground()
            // Latar ikut masuk ke area bar status HP, isi tetap di bawahnya
            setOnApplyWindowInsetsListener { v, insets ->
                v.setPadding(0, insets.systemWindowInsetTop, 0, 0)
                insets
            }
        }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(
            logFrame,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(KIRIM_LOG_HEIGHT_DP)).apply {
                topMargin = dp(8)
                marginStart = dp(16)
                marginEnd = dp(16)
                bottomMargin = dp(16)
            }
        )
        setContentView(root)
    }

    /** Isi kartu langkah: empat langkah, sesuai kirim_file_adb.sh. Langkah 3 dan 4 mengikuti kartu yang disetujui. */
    private fun renderGuide() {
        guideSteps.removeAllViews()
        val steps = guideLines()
        steps.forEachIndexed { i, teks ->
            if (i > 0) {
                guideSteps.addView(
                    View(this).apply { setBackgroundColor(AdbColor.DIVIDER) },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply { marginStart = dp(24) }
                )
            }
            guideSteps.addView(stepLine(i + 1, teks, first = i == 0, last = i == steps.lastIndex))
        }
    }

    /** Teks keempat langkah. Nomor langkah ada di lingkaran, jadi tidak ditulis di teks. Nama tombol ditebalkan. */
    private fun guideLines(): List<CharSequence> {
        val cek = tr("CEK PERANGKAT ADB", "CHECK ADB DEVICE")
        return listOf(
            stepText(tr("Aktifkan USB debugging (Opsi pengembang)", "Turn on USB debugging (Developer options)")),
            stepText(
                tr("Sambungkan kabel OTG (kabel data) dari hp penerima ke hp ini",
                    "Connect the OTG cable (data cable) from the receiving phone to this phone")
            ),
            stepText(
                tr("Pastikan, hp penerima nya harus yang mengisi daya",
                    "Make sure the receiving phone is the one being charged")
            ),
            stepText(
                tr("Tekan $cek, di hp penerima jika muncul popup \"Izinkan debugging USB\" pilih Oke.",
                    "Press $cek, on the receiving phone if the \"Allow USB debugging\" popup appears, choose OK."),
                cek
            )
        )
    }

    /** Satu langkah di kartu petunjuk: lingkaran nomor 16 dp dengan gaya tombol Kembali, lalu teks 10 sp tebal 700. */
    private fun stepLine(nomor: Int, teks: CharSequence, first: Boolean, last: Boolean): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(0, if (first) 0 else dp(4), 0, if (last) 0 else dp(4))
            layoutParams = lp()
            addView(
                FrameLayout(this@KirimFileActivity).apply {
                    background = adbGlassCircle()
                    addView(
                        textLine("$nomor", 11f, medium = true, color = Color.WHITE).apply { gravity = Gravity.CENTER },
                        FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
                    )
                },
                LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                    // Lingkaran nomor 1 turun 1 dp. Lingkaran lain mulai tepat di tepi atas barisnya
                    topMargin = if (first) dp(1) else 0
                    marginEnd = dp(8)
                }
            )
            addView(
                textLine("", 10f, medium = true, color = AdbColor.TEXT).apply {
                    text = teks
                    // Jarak antar baris: tinggi huruf 10 sp ditambah 1,6 dp, seperti line-height di mockup
                    setLineSpacing(1.6f * resources.displayMetrics.density, 1f)
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
        }

    /** Teks langkah. Nama tombol di [nama] ditulis tebal berwarna peach, seperti di mockup. */
    private fun stepText(teks: String, vararg nama: String): CharSequence {
        val sb = SpannableStringBuilder(teks)
        for (n in nama) {
            val at = teks.indexOf(n)
            if (at >= 0) sb.setSpan(AdbNameSpan(), at, at + n.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    /** Tulisan bergradasi oranye ke peach. Dipasang setelah teks diisi. */
    private fun adbGradientText(view: TextView) {
        view.post {
            val width = view.paint.measureText(view.text.toString())
            view.paint.shader = LinearGradient(
                0f, 0f, width, 0f,
                intArrayOf(AdbColor.ORANGE, AdbColor.PEACH), null, Shader.TileMode.CLAMP
            )
            view.invalidate()
        }
    }

    /** Isi kartu pilih file: nama file (atau daftar nama), lalu hasil kirim terakhir. */
    private fun applyState() {
        pickNameLine.text = when {
            pilihan.isEmpty() -> tr("Belum ada file dipilih", "No file picked yet")
            pilihan.size == 1 -> pilihan[0].nama
            else -> tr("${pilihan.size} file dipilih: ", "${pilihan.size} files picked: ") +
                pilihan.joinToString(", ") { it.nama }
        }
        pickStateLine.text = ringkasan.ifEmpty { tr("Belum dikirim", "Not sent yet") }
    }

    /** Mengatur status siap, lalu memperbarui nama hp penerima di layar. */
    private fun setSiap(v: Boolean) {
        siap = v
        runOnUiThread { refreshDevice() }
    }

    /**
     * Nama hp penerima dari USB, saja (tanpa codename). Jika hp tidak terdeteksi, tulisannya "Belum ada perangkat penerima".
     * Jika hp terdeteksi tapi namanya kosong, tulisannya "perangkat".
     */
    private fun refreshDevice() {
        val nama = adbDeviceName()
        if (nama == null) siap = false
        deviceLine.text = when {
            nama == null -> tr("Belum ada perangkat penerima", "No receiving device yet")
            nama.isBlank() -> tr("perangkat", "device")
            else -> nama
        }
    }

    /** PILIH FILE: file manager dengan pilihan banyak file dan semua jenis file, seperti PILIH FILE ZIP di ADB SIDELOAD. */
    private fun pilihFile() {
        if (busy) {
            log(tr("Tunggu proses berjalan selesai dulu.", "Wait for the running task to finish."))
            return
        }
        if (!siap) {
            log(tr("Tekan CEK PERANGKAT ADB dulu.", "Press CHECK ADB DEVICE first."))
            return
        }
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            },
            REQ_KIRIM_PILIH
        )
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_KIRIM_PILIH || resultCode != RESULT_OK || data == null) return
        // Pilih banyak file datang lewat ClipData, pilih satu file lewat data
        val uris = ArrayList<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i).uri?.let { uris.add(it) }
            }
        } else {
            data.data?.let { uris.add(it) }
        }
        if (uris.isEmpty()) return
        val baru = uris.map { uri ->
            val (nama, ukuran) = queryNameSize(uri)
            Berkas(uri, nama, ukuran)
        }
        pilihan.clear()
        pilihan.addAll(baru)
        ringkasan = ""
        runOnUiThread { applyState() }
    }

    /**
     * CEK PERANGKAT ADB, sama seperti ka_cek_perangkat di kirim_file_adb.sh. Jika hp penerima tidak terdeteksi,
     * tidak ada pesan apa pun, karena kartu langkah sudah menjelaskan bahwa hp penerima harus mengisi daya.
     */
    private fun onCheck() {
        if (adbDeviceName() == null) {
            setSiap(false)
            return
        }
        runTask(tr("CEK PERANGKAT ADB", "CHECK ADB DEVICE")) {
            val kunci = AdbKey.ambil(this)
            val terhubung = withAdb(retryOnPermission = { onCheck() }) { adb ->
                adb.connectAuth(kunci, KIRIM_TUNGGU_MS)
            }
            if (terhubung) {
                setSiap(true)
                log(tr("Perangkat penerima siap. Pilih file, lalu tekan JALANKAN.",
                    "Receiving device is ready. Pick a file, then press RUN."))
            } else {
                setSiap(false)
                log(tr("Izinkan USB debugging di hp penerima, lalu cek lagi.",
                    "Allow USB debugging on the receiving phone, then check again."))
            }
        }
    }

    /** JALANKAN: memeriksa hp penerima lagi sebelum mengirim, seperti ka_utama di kirim_file_adb.sh. */
    private fun onSend() {
        if (pilihan.isEmpty()) {
            log(tr("Pilih file dulu.", "Pick a file first."))
            return
        }
        if (!siap || adbDeviceName() == null) {
            setSiap(false)
            log(tr("Tekan CEK PERANGKAT ADB dulu.", "Press CHECK ADB DEVICE first."))
            return
        }
        val daftar = pilihan.toList()
        runTask(tr("KIRIM FILE", "SEND FILE")) {
            val kunci = AdbKey.ambil(this)
            withAdb(retryOnPermission = { onSend() }) { adb ->
                if (adb.connectAuth(kunci, KIRIM_TUNGGU_MS)) {
                    setSiap(true)
                    kirimSemua(adb, daftar)
                } else {
                    setSiap(false)
                    log(tr("Izinkan USB debugging di hp penerima, lalu coba lagi.",
                        "Allow USB debugging on the receiving phone, then try again."))
                }
            }
        }
    }

    /**
     * Mengirim semua file satu per satu, sama seperti ka_kirim_banyak di kirim_file_adb.sh.
     * Jika satu file gagal, lanjut ke file berikutnya. Hasil dicatat per file: OK atau !!.
     */
    private fun kirimSemua(adb: AdbSideload, daftar: List<Berkas>) {
        var ok = 0
        log(tr("Jangan cabut kabel OTG sampai layar ini selesai.",
            "Do not unplug the OTG cable until this screen finishes."))
        daftar.forEachIndexed { i, berkas ->
            log("[${i + 1}/${daftar.size}] " + tr("kirim", "send") + " " + berkas.nama)
            val mulai = SystemClock.uptimeMillis()
            var terakhir = 0L
            try {
                val aliran = contentResolver.openInputStream(berkas.uri)
                    ?: throw IOException(tr("Gagal membuka file.", "Failed to open the file."))
                aliran.use { isi ->
                    adb.pushFile("$KIRIM_TUJUAN/${berkas.nama}", KIRIM_MODE, queryMtime(berkas.uri), isi) { terkirim ->
                        val kini = SystemClock.uptimeMillis()
                        // Baris status diganti sekitar tiap 0,1 detik, seperti layar kirim di kirim_file_adb.sh
                        if (kini - terakhir >= 110L) {
                            terakhir = kini
                            logStatus(statusKirim(berkas, terkirim, kini - mulai))
                        }
                    }
                }
                clearStatus()
                ok++
                log("OK  " + berkas.nama)
            } catch (e: AdbPushException) {
                clearStatus()
                log("!!  " + berkas.nama)
                log(pesanGagal(e.alasan))
                if (e.alasan == AlasanGagal.PUTUS || e.alasan == AlasanGagal.BELUM_DIIZINKAN) setSiap(false)
            } catch (e: IOException) {
                clearStatus()
                log("!!  " + berkas.nama)
                log(tr("Gagal membaca file.", "Failed to read the file."))
            }
        }
        if (daftar.size == 1 && ok == 1) {
            log(tr("File berhasil dikirim.", "File sent successfully."))
        } else {
            log(tr("Selesai: $ok dari ${daftar.size} file berhasil dikirim.",
                "Done: $ok of ${daftar.size} files sent."))
        }
        log(tr("Lokasi di hp penerima: $KIRIM_TUJUAN/", "Location on the receiving phone: $KIRIM_TUJUAN/"))
        ringkasan = when {
            ok == daftar.size -> tr("Terkirim", "Sent")
            ok == 0 -> tr("Gagal dikirim", "Failed to send")
            else -> tr("$ok dari ${daftar.size} terkirim", "$ok of ${daftar.size} sent")
        }
        runOnUiThread { applyState() }
    }

    /** Baris status saat mengirim: jumlah terkirim, kecepatan rata-rata, dan waktu berjalan (mm:ss). */
    private fun statusKirim(berkas: Berkas, terkirim: Long, ms: Long): String {
        val detik = maxOf(ms, 1L) / 1000.0
        val kecepatan = String.format(Locale.ROOT, "%.1f", terkirim / detik / 1048576.0)
        val total = ms / 1000
        val waktu = String.format(Locale.ROOT, "%02d:%02d", total / 60, total % 60)
        return tr("Mengirim: ", "Sending: ") + fmtUkuran(terkirim) + tr(" dari ", " of ") +
            fmtUkuran(berkas.ukuran) + " · " + kecepatan + " MB/s · " + waktu
    }

    /** Ukuran dalam GB jika 1 GB atau lebih, selain itu dalam MB. */
    private fun fmtUkuran(bytes: Long): String =
        if (bytes >= 1073741824L) {
            String.format(Locale.ROOT, "%.1f GB", bytes / 1073741824.0)
        } else {
            String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0)
        }

    /** Pesan untuk satu file yang gagal, sesuai ka_pesan_gagal di kirim_file_adb.sh. */
    private fun pesanGagal(alasan: AlasanGagal): String = when (alasan) {
        AlasanGagal.PUTUS -> tr(
            "Sambungan ke hp penerima putus. Cek kabel OTG, lalu coba lagi.",
            "Connection to the receiving phone was lost. Check the OTG cable, then try again."
        )
        AlasanGagal.BELUM_DIIZINKAN -> tr(
            "Izinkan USB debugging di hp penerima, lalu coba lagi.",
            "Allow USB debugging on the receiving phone, then try again."
        )
        AlasanGagal.RUANG_PENUH -> tr(
            "Ruang penyimpanan di hp penerima tidak cukup.",
            "Not enough storage space on the receiving phone."
        )
        AlasanGagal.GAGAL -> tr(
            "Pengiriman gagal. Cek kabel OTG dan hp penerima, lalu coba lagi.",
            "Sending failed. Check the OTG cable and the receiving phone, then try again."
        )
    }

    /** Waktu ubah file dalam detik, dipakai untuk paket DONE. Jika tidak terbaca, pakai waktu sekarang. */
    private fun queryMtime(uri: Uri): Long {
        val ms = runCatching {
            contentResolver.query(
                uri,
                arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                null, null, null
            )?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
        }.getOrNull()
        return (ms ?: System.currentTimeMillis()) / 1000L
    }

    private fun onBack() {
        if (busy) {
            log(tr("Tunggu proses berjalan selesai dulu.", "Wait for the running task to finish."))
            return
        }
        finish()
    }

    // ---------- Elemen tampilan, sama seperti ADB SIDELOAD ----------

    /** Latar halaman: gradasi abu ke gelap, dengan cahaya oranye di kanan atas dan kiri bawah. */
    private fun adbBackground(): LayerDrawable {
        val base = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(AdbColor.BG_TOP, AdbColor.BG_BOTTOM)
        )
        return LayerDrawable(arrayOf<Drawable>(
            base,
            adbGlow(AdbColor.GLOW_STRONG, 1f, 0f, 300, 0),
            adbGlow(AdbColor.GLOW_SOFT, 0f, 1f, 260, 0)
        ))
    }

    /** Cahaya radial dari titik (cx, cy) yang memudar ke transparan. Posisi dalam pecahan dari ukuran kotak. */
    private fun adbGlow(color: Int, cx: Float, cy: Float, radiusDp: Int, cornerDp: Int): GradientDrawable =
        GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            colors = intArrayOf(color, color and 0x00FFFFFF)
            setGradientCenter(cx, cy)
            gradientRadius = dp(radiusDp).toFloat()
            cornerRadius = dp(cornerDp).toFloat()
        }

    /** Kartu oranye-putih: garis pinggir gradasi 2 dp, isi gelap, dan cahaya kiri atas. */
    private fun adbCardBg(radiusDp: Int): LayerDrawable {
        val innerDp = radiusDp - 2
        val border = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(AdbColor.ORANGE, AdbColor.PEACH_SOFT)
        ).apply { cornerRadius = dp(radiusDp).toFloat() }
        val fill = GradientDrawable().apply {
            setColor(AdbColor.CARD)
            cornerRadius = dp(innerDp).toFloat()
        }
        val glow = adbGlow(AdbColor.GLOW_CARD, 0f, 0f, 220, innerDp)
        val card = LayerDrawable(arrayOf<Drawable>(border, fill, glow))
        for (i in 1 until 3) card.setLayerInset(i, dp(2), dp(2), dp(2), dp(2))
        return card
    }

    /** Kartu utama halaman: isi vertikal dengan padding 14 dp. */
    private fun adbCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = adbCardBg(24)
        setPadding(dp(14), dp(14), dp(14), dp(14))
    }

    /** Kartu dibungkus dengan garis berjalan di tepinya. Garis tidak menangkap sentuhan. */
    private fun adbFrame(card: View, radiusDp: Int): FrameLayout = FrameLayout(this).apply {
        clipChildren = false
        addView(card, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        addView(adbBeam(radiusDp))
    }

    /** Garis berjalan di tepi kotak, ukurannya sama dengan kotak di bawahnya. Tidak menangkap sentuhan. */
    private fun adbBeam(radiusDp: Int): View = View(this).apply {
        background = AdbBeamDrawable(dp(radiusDp - 1).toFloat(), dp(2).toFloat(), dp(3).toFloat(), dp(2).toFloat())
        layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
    }

    /** Titik oranye kecil di depan judul bagian. */
    private fun adbOrangeDot(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.LEFT_RIGHT,
        intArrayOf(AdbColor.ORANGE, AdbColor.PEACH)
    ).apply { shape = GradientDrawable.OVAL }

    /** Kotak oranye solid untuk ikon di dalam baris pilih file. */
    private fun adbOrangeTile(radiusDp: Int): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(AdbColor.ORANGE, AdbColor.PEACH)).apply {
            cornerRadius = dp(radiusDp).toFloat()
        }

    /** Baris kaca: gradasi abu tua dengan garis pinggir tipis. */
    private fun adbRowBg(radiusDp: Int, stroke: Int = AdbColor.LINE_SOFT): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(AdbColor.SUB, AdbColor.SUB_END)).apply {
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(1), stroke)
        }

    /** Lingkaran kaca dengan garis pinggir peach, untuk tanda panah. */
    private fun adbGlassCircle(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        gradientType = GradientDrawable.RADIAL_GRADIENT
        colors = intArrayOf(Color.parseColor("#3DFFE2C2"), Color.parseColor("#0FFFFFFF"))
        setGradientCenter(0.3f, 0.24f)
        gradientRadius = dp(18).toFloat()
        setStroke(dp(1), AdbColor.CIRCLE_BORDER)
    }

    /** Tombol Kembali: kapsul gelap berisi lingkaran kaca dengan tanda <, lalu tulisan Kembali. */
    private fun adbBackButton(onClick: () -> Unit): LinearLayout {
        val circle = FrameLayout(this).apply {
            background = adbGlassCircle()
            addView(
                PathIcon(this@KirimFileActivity, Color.WHITE, 2.4f) { adbChevronPath(it, left = true) },
                FrameLayout.LayoutParams(dp(12), dp(12), Gravity.CENTER)
            )
        }
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = adbRowBg(12, AdbColor.BACK_BORDER)
            setPadding(dp(6), 0, dp(14), 0)
            addView(circle, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(8) })
            addView(textLine(tr("Kembali", "Back"), 14f, medium = true, color = AdbColor.TEXT))
        }
        pill.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34))
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            addView(pill)
            layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f)
        }
    }

    /** Tombol gelap dengan garis pinggir peach, sama seperti REBOOT PERANGKAT di FLASH FILE IMG. */
    private fun adbGhostButton(label: String, onClick: () -> Unit): TextView =
        textLine(label, 15f, color = AdbColor.TEXT).apply {
            typeface = Fonts.bold
            gravity = Gravity.CENTER
            background = RippleDrawable(
                ColorStateList.valueOf(Color.argb(60, 255, 255, 255)),
                adbRowBg(24, AdbColor.RING_BORDER),
                null
            )
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    /** Tombol oranye dengan kilau putih yang berjalan, sama seperti tombol JALANKAN di ADB SIDELOAD. */
    private fun adbOrangeCta(label: String, onClick: () -> Unit): FrameLayout {
        val cta = FrameLayout(this).apply {
            background = LayerDrawable(arrayOf<Drawable>(
                GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(AdbColor.ORANGE, AdbColor.PEACH)
                ).apply { cornerRadius = dp(26).toFloat() },
                GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Color.parseColor("#47FFFFFF"), Color.parseColor("#00FFFFFF"))
                ).apply { cornerRadius = dp(26).toFloat() }
            ))
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
        }
        val sheen = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.argb(0, 255, 255, 255), Color.argb(97, 255, 255, 255), Color.argb(0, 255, 255, 255))
            )
            layoutParams = FrameLayout.LayoutParams(dp(120), FrameLayout.LayoutParams.MATCH_PARENT)
            // Mulai dari luar kiri tombol, supaya tidak terlihat sekilas sebelum animasi jalan
            translationX = -dp(120).toFloat()
        }
        cta.addView(sheen)
        val labelRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            // Efek tekan tetap ada, tanpa latar sendiri agar kilau dan gradasi terlihat
            background = RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), null, null)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            // Ikon kilat di kiri dan kanan tulisan, jaraknya 9 dp dari tulisan
            addView(
                AdbBoltView(this@KirimFileActivity, AdbColor.INK),
                LinearLayout.LayoutParams(dp(10), dp(12)).apply { marginEnd = dp(9) }
            )
            addView(textLine(label, 16f, color = AdbColor.INK).apply {
                typeface = Fonts.bold
                letterSpacing = 0.1f
            })
            addView(
                AdbBoltView(this@KirimFileActivity, AdbColor.INK),
                LinearLayout.LayoutParams(dp(10), dp(12)).apply { marginStart = dp(9) }
            )
        }
        cta.addView(labelRow)
        // Kilau berjalan setelah lebar tombol diketahui
        cta.post {
            adbAnimate(sheen, 3200L) { pos ->
                sheen.translationX = -dp(120).toFloat() + (cta.width + dp(120)).toFloat() * pos
            }
        }
        return cta
    }

    /** Ikon file: dokumen dengan sudut terlipat, digambar dalam kotak 24 satuan. */
    private fun adbFileIconPath(s: Float): Path = Path().apply {
        moveTo(6f * s, 3f * s)
        lineTo(14f * s, 3f * s)
        lineTo(18f * s, 7f * s)
        lineTo(18f * s, 21f * s)
        lineTo(6f * s, 21f * s)
        close()
        moveTo(14f * s, 3f * s)
        lineTo(14f * s, 7f * s)
        lineTo(18f * s, 7f * s)
    }

    /** Tanda panah: kiri untuk Kembali, kanan untuk pilih file. Digambar dalam kotak 24 satuan. */
    private fun adbChevronPath(s: Float, left: Boolean): Path = Path().apply {
        if (left) {
            moveTo(14f * s, 7.5f * s)
            lineTo(10f * s, 12f * s)
            lineTo(14f * s, 16.5f * s)
        } else {
            moveTo(9f * s, 6f * s)
            lineTo(15f * s, 12f * s)
            lineTo(9f * s, 18f * s)
        }
    }

    /** Menggerakkan tampilan sesuai waktu nyata, sehingga geraknya rata. Berhenti sendiri saat tampilan lepas dari layar. */
    private fun adbAnimate(view: View, periodMs: Long, onFrame: (Float) -> Unit) {
        val startMs = SystemClock.uptimeMillis()
        view.postOnAnimation(object : Runnable {
            override fun run() {
                if (!view.isAttachedToWindow) return
                val position = ((SystemClock.uptimeMillis() - startMs) % periodMs).toFloat() / periodMs
                onFrame(position)
                view.postOnAnimation(this)
            }
        })
    }

    /** Kotak log: gradasi gelap dengan garis oranye, judul "Log" dengan titik oranye, lalu isi log. */
    private fun adbLogBox(): LinearLayout {
        val box = makeLog(fill = true)
        val title = box.getChildAt(0)
        box.removeViewAt(0)
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
            addView(
                View(this@KirimFileActivity).apply { background = adbOrangeDot() },
                LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) }
            )
            addView(title)
        }
        box.addView(head, 0)
        (title as? TextView)?.apply {
            setTextColor(AdbColor.PEACH)
            textSize = 13f
            typeface = Fonts.semibold
        }
        box.background = adbCardBg(20)
        box.setPadding(dp(14), dp(12), dp(14), dp(12))
        return box
    }
}
