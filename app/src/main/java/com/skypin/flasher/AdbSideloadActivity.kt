package com.skypin.flasher

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import android.text.style.MetricAffectingSpan
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Locale

/** Tinggi kotak log di layar ADB SIDELOAD. Sama dengan FLASH FILE IMG. */
private const val ADB_LOG_HEIGHT_DP = 188

/** Layar ADB SIDELOAD: kirim satu file zip ke HP target yang ada di recovery (Apply from ADB). */
class AdbSideloadActivity : FlasherBase() {

    private var zipUri: Uri? = null
    private var zipName = ""
    private var zipSize = 0L

    /** Codename dari pesan koneksi ADB. Kosong jika tidak terbaca. */
    @Volatile private var peerCodename = ""

    /** false = sebelum kirim, true = sesudah kirim. */
    private var sent = false

    private lateinit var deviceLine: TextView
    private lateinit var guideFrame: FrameLayout
    private lateinit var guideTitle: TextView
    private lateinit var guideSteps: LinearLayout
    private lateinit var pickFrame: FrameLayout
    private lateinit var pickNameLine: TextView
    private lateinit var pickStateLine: TextView
    private lateinit var sendFrame: FrameLayout
    private lateinit var doneFrame: FrameLayout
    private lateinit var doneFileLine: TextView
    private lateinit var doneBoxTitle: TextView
    private lateinit var doneSteps: LinearLayout
    private lateinit var pickBottom: FrameLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Bar status transparan dan halaman digambar sampai atas layar, sama seperti FLASH FILE IMG
        window.statusBarColor = Color.TRANSPARENT
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        buildUi()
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
     * Susunan layar: tombol Kembali dan judul. Sebelum kirim: kartu langkah, kartu pilih file, tombol JALANKAN.
     * Sesudah kirim: kartu Zip Terkirim dan tombol PILIH ZIP BERIKUTNYA. Di bawah semuanya ada kotak log.
     */
    private fun buildUi() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(8))
            clipChildren = false
        }

        // Baris atas: tombol Kembali di kiri, seperti FLASH FILE IMG
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(adbBackButton { onBack() })
        }
        content.addView(topRow)

        // Judul bergradasi oranye, lalu nama perangkat di bawahnya
        val titleBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        titleBlock.addView(textLine("ADB SIDELOAD", 22f, medium = true).apply {
            adbGradientText(this)
        })
        deviceLine = textLine("", 13f, color = AdbColor.SEC).apply {
            typeface = Fonts.semibold
            setPadding(0, dp(2), 0, 0)
        }
        titleBlock.addView(deviceLine)
        content.addView(titleBlock)

        // Petunjuk, tampil sebelum kirim. Isinya ikut zip yang dipilih (lihat guideLines)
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
        guideTitle = textLine("", 13f, color = AdbColor.PEACH).apply { typeface = Fonts.semibold }
        guideHead.addView(guideTitle)
        guideCard.addView(guideHead)
        guideSteps = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = lp()
            clipChildren = false
        }
        guideCard.addView(guideSteps)
        guideFrame = adbFrame(guideCard, 24).apply { layoutParams = lp(top = 12) }
        content.addView(guideFrame)

        // Kartu pilih file: baris PILIH FILE ZIP dan CEK ADB SIDELOAD di dalam kartu yang sama
        val pickCard = adbCard()
        val pickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = adbRowBg(20)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            isClickable = true
            isFocusable = true
            setOnClickListener { pickZip() }
        }
        val fileTile = FrameLayout(this).apply {
            background = adbOrangeTile(14)
            addView(
                PathIcon(this@AdbSideloadActivity, AdbColor.INK, 2f) { adbFileIconPath(it) },
                FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
            )
        }
        pickRow.addView(fileTile, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(12) })
        val pickText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pickText.addView(textLine(tr("PILIH FILE ZIP", "PICK ZIP FILE"), 15f, medium = true, color = AdbColor.TEXT))
        pickNameLine = textLine("", 12f, color = AdbColor.MUTED, mono = true).apply { setPadding(0, dp(2), 0, 0) }
        pickStateLine = textLine("", 12f, color = AdbColor.MUTED, mono = true).apply { setPadding(0, dp(2), 0, 0) }
        pickText.addView(pickNameLine)
        pickText.addView(pickStateLine)
        pickRow.addView(pickText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val glass = FrameLayout(this).apply {
            background = adbGlassCircle()
            addView(
                PathIcon(this@AdbSideloadActivity, AdbColor.PEACH, 2.4f) { adbChevronPath(it, left = false) },
                FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER)
            )
        }
        pickRow.addView(glass, LinearLayout.LayoutParams(dp(30), dp(30)))
        pickCard.addView(
            pickRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        // CEK ADB SIDELOAD di dalam kartu yang sama, gayanya seperti tombol REBOOT PERANGKAT
        pickCard.addView(
            adbGhostButton(tr("CEK ADB SIDELOAD", "CHECK ADB SIDELOAD")) { onCheck() },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(14) }
        )
        pickFrame = adbFrame(pickCard, 24).apply { layoutParams = lp(top = 12) }
        content.addView(pickFrame)

        // Tombol JALANKAN di luar kartu: oranye dengan kilau putih, tinggi 52 dp
        sendFrame = FrameLayout(this).apply {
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

        // Sesudah kirim: kartu Zip Terkirim sesuai mockup yang disetujui, dengan kotak langkah di dalamnya
        val doneCard = adbCard().apply { setPadding(dp(18), dp(18), dp(18), dp(20)) }
        val doneHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(adbGlowDot(), LinearLayout.LayoutParams(dp(30), dp(28)).apply { marginStart = -dp(10) })
            addView(textLine(tr("Zip Terkirim", "Zip Sent"), 20f, medium = true, color = AdbColor.ORANGE))
        }
        doneCard.addView(doneHead, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(28)))
        doneCard.addView(warmLine(atas = 10))
        val doneFileRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, dp(12))
            addView(textLine(tr("File", "File"), 14f, color = AdbColor.SEC).apply { typeface = Fonts.medium })
            doneFileLine = textLine("", 12f, color = AdbColor.TEXT, mono = true).apply {
                gravity = Gravity.END
                textAlignment = View.TEXT_ALIGNMENT_VIEW_END
            }
            addView(doneFileLine, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(14)
            })
        }
        doneCard.addView(doneFileRow, lp())
        doneCard.addView(warmLine())
        val doneStatusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(12))
            addView(textLine(tr("Status", "Status"), 14f, color = AdbColor.SEC).apply { typeface = Fonts.medium })
            addView(
                textLine(tr("Selesai", "Done"), 15f, color = AdbColor.PEACH).apply {
                    typeface = Fonts.bold
                    gravity = Gravity.END
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_END
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(14) }
            )
        }
        doneCard.addView(doneStatusRow, lp())
        doneCard.addView(warmLine())
        // Kotak langkah: judul "Langkah di : perangkat", lalu baris sesuai jenis zip (diisi di renderDone)
        val doneBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = adbStepBox()
            setPadding(dp(17), dp(15), dp(17), dp(15))
        }
        doneBoxTitle = textLine("", 14f, medium = true, color = AdbColor.TEXT)
        doneBox.addView(doneBoxTitle, lp())
        doneSteps = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        doneBox.addView(doneSteps, lp())
        doneCard.addView(
            doneBox,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            }
        )
        doneFrame = adbFrame(doneCard, 24).apply { layoutParams = lp(top = 12) }
        content.addView(doneFrame)

        // Pilih zip berikutnya, sesudah kirim: tombol oranye seperti JALANKAN, dengan jarak 14 dp dari kartu
        pickBottom = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
            addView(
                adbOrangeCta(tr("PILIH ZIP BERIKUTNYA", "PICK NEXT ZIP")) { pickZip() },
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(52))
            )
        }
        content.addView(pickBottom)

        // Halaman: isi di atas bisa digulir, lalu kotak log dengan tinggi tetap seperti FLASH FILE IMG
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
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(ADB_LOG_HEIGHT_DP)).apply {
                topMargin = dp(8)
                marginStart = dp(16)
                marginEnd = dp(16)
                bottomMargin = dp(16)
            }
        )
        setContentView(root)
    }

    /**
     * Satu langkah di kartu petunjuk: lingkaran nomor 16 dp dengan gaya tombol Kembali, lalu teks 10 sp tebal 700.
     * Jarak atas dan bawah 4 dp, kecuali baris pertama (tanpa jarak atas) dan baris terakhir (tanpa jarak bawah).
     */
    private fun stepLine(nomor: Int, teks: CharSequence, first: Boolean, last: Boolean): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(0, if (first) 0 else dp(4), 0, if (last) 0 else dp(4))
            layoutParams = lp()
            addView(
                FrameLayout(this@AdbSideloadActivity).apply {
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

    /** Teks langkah. Nama tombol di [nama] ditulis tebal 800 berwarna peach, seperti di mockup. */
    private fun stepText(teks: String, vararg nama: String): CharSequence {
        val sb = SpannableStringBuilder(teks)
        for (n in nama) {
            val at = teks.indexOf(n)
            if (at >= 0) sb.setSpan(AdbNameSpan(), at, at + n.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    /**
     * Langkah sebelum kirim. Zip ROM pertama: factory reset di recovery, pasang kabel dengan pengisian daya terbalik, lalu Apply from ADB.
     * Zip MindTheGApps (putaran kedua): Apply from ADB lagi di HP target, lalu pilih Yes saat diminta.
     * Nomor langkah tidak ditulis di teks (nomornya ada di lingkaran). Nama tombol ditebalkan.
     */
    private fun guideLines(): List<CharSequence> {
        val cek = tr("CEK ADB SIDELOAD", "CHECK ADB SIDELOAD")
        val jalankan = tr("JALANKAN", "RUN")
        return if (isMindTheGApps(zipName)) {
            listOf(
                stepText(tr("Di ${deviceLabel()} (recovery), pilih Apply update → Apply from ADB",
                    "On ${deviceLabel()} (recovery), choose Apply update → Apply from ADB")),
                stepText(tr("Di sini, tekan $cek (setujui popup izin USB jika muncul), lalu $jalankan",
                    "Here, press $cek (approve the USB popup if it appears), then $jalankan"), cek, jalankan),
                stepText(tr("Saat di ${deviceLabel()} muncul \"Install anyway?\", pilih Yes",
                    "When ${deviceLabel()} shows \"Install anyway?\", choose Yes"))
            )
        } else {
            val pilih = tr("PILIH FILE ZIP", "PICK ZIP FILE")
            listOf(
                stepText(tr("Di recovery pilih: Factory reset, lalu konfirmasi (hanya untuk pemasangan rom pertama)",
                    "In recovery choose: Factory reset, then confirm (only for the first rom install)")),
                stepText(tr("Selanjutnya pasang kabel, ketuk notifikasi \"Mengisi daya perangkat ini\", lalu pilih: \"pengisian daya terbalik\".",
                    "Next connect the cable, tap the \"Charging this device\" notification, then choose: \"reverse charging\".")),
                stepText(tr("Lalu pilih: Apply update → Apply from ADB",
                    "Then choose: Apply update → Apply from ADB")),
                stepText(tr("Kembali ke sini, tekan $cek (setujui popup izin USB jika muncul), lalu $pilih, lalu $jalankan, lihat log di bawah.",
                    "Come back here, press $cek (approve the USB popup if it appears), then $pilih, then $jalankan, and check the log below."),
                    cek, pilih, jalankan)
            )
        }
    }

    /** Mengisi ulang petunjuk. Tiap langkah punya lingkaran nomor, dan antar langkah ada garis tipis mulai dari teks (24 dp). */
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

    /** Menampilkan bagian sebelum kirim atau sesudah kirim, sesuai keadaan [sent]. */
    private fun applyState() {
        val done = sent
        renderGuide()
        guideFrame.visibility = if (done) View.GONE else View.VISIBLE
        pickFrame.visibility = if (done) View.GONE else View.VISIBLE
        sendFrame.visibility = if (done) View.GONE else View.VISIBLE
        doneFrame.visibility = if (done) View.VISIBLE else View.GONE
        pickBottom.visibility = if (done) View.VISIBLE else View.GONE
        val name = if (zipUri == null) tr("Belum ada file dipilih", "No file picked yet") else zipName
        val state = if (done) tr("terkirim", "sent") else tr("Belum dikirim", "Not sent yet")
        doneFileLine.text = name
        pickNameLine.text = name
        pickStateLine.text = state
        renderDone()
    }

    private fun setSent(done: Boolean) {
        sent = done
        applyState()
    }

    /**
     * Nama untuk pesan dan tampilan: nama dari USB, ditambah codename jika terbaca.
     * Jika keduanya tidak terbaca, tulisannya "perangkat".
     */
    private fun deviceLabel(): String {
        val usbName = adbDeviceName()?.takeIf { it.isNotBlank() }
        val codename = peerCodename.takeIf { it.isNotBlank() }
        return when {
            usbName != null && codename != null ->
                if (usbName.contains(codename, ignoreCase = true)) usbName else "$usbName · $codename"
            usbName != null -> usbName
            codename != null -> codename
            else -> tr("perangkat", "device")
        }
    }

    private fun refreshDevice() {
        val deviceFound = adbDeviceName() != null
        if (!deviceFound) peerCodename = ""
        deviceLine.text = if (deviceFound) deviceLabel() else tr("Belum ada perangkat ADB", "No ADB device yet")
        guideTitle.text = tr("Langkah di ", "Steps on ") + deviceLabel()
        // Langkah MindTheGApps memakai codename, jadi ikut diperbarui setiap nama perangkat berubah
        renderGuide()
        renderDone()
    }

    private fun pickZip() {
        if (busy) {
            log(tr("Tunggu proses berjalan selesai dulu.", "Wait for the running task to finish."))
            return
        }
        pickFile(REQ_PICK_ZIP)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK_ZIP || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val (name, size) = queryNameSize(uri)
        zipUri = uri
        zipName = name
        zipSize = size
        if (!looksLikeZip(uri)) {
            log(tr("Peringatan: file ini tidak terbaca sebagai zip.", "Warning: this file does not look like a zip."))
        }
        runOnUiThread { setSent(false) }
    }

    /** Zip selalu diawali huruf PK. */
    private fun looksLikeZip(uri: Uri): Boolean {
        val head = ByteArray(4)
        val n = contentResolver.openInputStream(uri)?.use { it.read(head) } ?: 0
        return n >= 2 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte()
    }

    private fun onCheck() {
        runTask(tr("CEK ADB SIDELOAD", "CHECK ADB SIDELOAD")) {
            withAdb(retryOnPermission = { onCheck() }) { adb ->
                adb.connect()
                peerCodename = adb.codename
            }
            runOnUiThread { refreshDevice() }
            log(tr("Perangkat ADB siap. Pilih zip, lalu tekan JALANKAN.", "ADB device is ready. Pick a zip, then press RUN."))
        }
    }

    private fun onSend() {
        val uri = zipUri
        val size = zipSize
        val name = zipName
        if (uri == null || size <= 0L) {
            log(tr("Pilih file zip dulu.", "Pick a zip file first."))
            return
        }
        runTask(tr("KIRIM ZIP", "SEND ZIP")) {
            log("[1/1] " + tr("kirim", "send") + " " + name)
            var waitShown = false
            try {
                withAdb(retryOnPermission = { onSend() }) { adb ->
                    adb.connect()
                    peerCodename = adb.codename
                    runOnUiThread { refreshDevice() }
                    val label = deviceLabel()
                    logStatus(tr("Proses mengirim file ke $label", "Sending the file to $label"))

                    val pfd = contentResolver.openFileDescriptor(uri, "r")
                        ?: throw AdbException(tr("Gagal membuka file zip.", "Failed to open the zip file."))
                    pfd.use { fd ->
                        val ch = FileInputStream(fd.fileDescriptor).channel
                        adb.sideloadCepat(size, { off, dst, len -> readAt(ch, off, dst, len) }) { sentBytes ->
                            // Tanpa persen. Setelah blok terakhir terkirim, tampilkan tahap menunggu Poco
                            if (sentBytes >= size && !waitShown) {
                                waitShown = true
                                logStatus(waitTextFor(name, label))
                            }
                        }
                    }

                    // Zip sudah selesai dikirim. Hasil pemasangan hanya terlihat di layar perangkat, jadi log memberi tahu langkah berikutnya
                    logStatus(finishTextFor(name, label))
                }
            } finally {
                clearStatus()
            }
            runOnUiThread { setSent(true) }
        }
    }

    /**
     * Baris langkah di kotak Zip Terkirim, sesuai jenis zip (lihat mockup yang disetujui).
     * MindTheGApps: satu baris. GApps bawaan di dalam ROM: pilih No saat ditanya. Zip ROM lainnya: tiga baris,
     * dan baris terakhir menyorot PILIH ZIP BERIKUTNYA.
     */
    private fun doneRowsFor(file: String): List<CharSequence> {
        val f = file.lowercase(Locale.ROOT)
        return when {
            isMindTheGApps(file) -> listOf(doneLine("", "Reboot system now"))
            f.contains("gapps") -> listOf(
                doneLine(tr("Jika ditanya install paket tambahan :", "If asked to install additional packages :"), tr("pilih No", "choose No")),
                doneLine(tr("Lalu :", "Then :"), tr("reboot system now", "reboot system now"))
            )
            else -> listOf(
                doneLine(tr("Tanpa MindTheGApps :", "Without MindTheGApps :"), tr("reboot system now", "reboot system now")),
                doneLine(tr("Pasang MindTheGApps :", "Install MindTheGApps :"), tr("Advanced → Reboot to recovery", "Advanced → Reboot to recovery")),
                doneLine(tr("Di sini :", "Here :"), tr("PILIH ZIP BERIKUTNYA", "PICK NEXT ZIP"), sorot = true)
            )
        }
    }

    /**
     * Satu baris langkah: [label] lalu [isi], seperti dua potongan di mockup. Spasi diganti spasi tak putus,
     * jadi label dan isi tidak terpotong di tengah dan baris hanya pindah di antara keduanya.
     * Jika [sorot] true, isi diberi warna peach dengan ketebalan yang sama.
     */
    private fun doneLine(label: String, isi: String, sorot: Boolean = false): CharSequence {
        val awal = if (label.isEmpty()) "" else label.replace(' ', '\u00A0') + " "
        val teks = awal + isi.replace(' ', '\u00A0')
        return SpannableStringBuilder(teks).apply {
            if (sorot) setSpan(ForegroundColorSpan(AdbColor.PEACH), awal.length, teks.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** Mengisi kotak langkah di kartu Zip Terkirim: judul dengan nama perangkat, lalu tiap baris dipisah garis tipis. */
    private fun renderDone() {
        doneBoxTitle.text = tr("Langkah di : ", "Steps on : ") + deviceLabel()
        doneSteps.removeAllViews()
        doneRowsFor(zipName).forEach { teks ->
            doneSteps.addView(warmLine(atas = 10, bawah = 10))
            doneSteps.addView(textLine("", 14f, medium = true, color = AdbColor.TEXT).apply { text = teks }, lp())
        }
    }

    /** MindTheGApps: GApps terpisah. Di layar perangkat muncul "Install anyway?" dan pilihannya harus Yes. */
    private fun isMindTheGApps(file: String): Boolean =
        file.lowercase(Locale.ROOT).contains("mindthegapps")

    /**
     * Teks log saat zip sudah terkirim dan perangkat sedang memasang (belum ada tanda selesai).
     * Log menjelaskan pilihan di layar perangkat, sesuai jenis zip.
     */
    private fun waitTextFor(file: String, label: String): String =
        if (isMindTheGApps(file)) {
            tr(
                "menunggu $label memproses file... Jika di layar $label muncul \"Install anyway?\", No atau Yes, pilih Yes. Jika di layar $label tidak memunculkan \"Install anyway?\", No atau Yes, tapi di layar $label langsung muncul tulisan \"Install completed with status 0\", langsung Reboot system now.",
                "waiting for $label to process the file... If $label shows \"Install anyway?\", No or Yes, choose Yes. If $label does not show \"Install anyway?\", No or Yes, but $label immediately shows \"Install completed with status 0\", then go straight to Reboot system now."
            )
        } else {
            tr(
                "menunggu $label memproses file... Jika di layar $label muncul pilihan Yes atau No, pilih No.",
                "waiting for $label to process the file... If $label shows a Yes or No choice, choose No."
            )
        }

    /** Teks log setelah zip selesai dikirim. Hanya menyebut langkah berikutnya, tidak menunggu tulisan di layar. */
    private fun finishTextFor(file: String, label: String): String =
        if (isMindTheGApps(file)) {
            tr(
                "MindTheGApps sudah terkirim. Pastikan di layar $label ada tulisan \"Install completed with status 0\", lalu ikuti langkah di $label di atas.",
                "MindTheGApps has been sent. Make sure the $label screen shows \"Install completed with status 0\", then follow the steps on $label above."
            )
        } else {
            tr(
                "Zip sudah terkirim. Pastikan di layar $label ada tulisan \"Install completed with status 0\", lalu ikuti langkah di $label di atas.",
                "Zip has been sent. Make sure the $label screen shows \"Install completed with status 0\", then follow the steps on $label above."
            )
        }

    /** Membaca [len] byte dari posisi [offset] file. Mengembalikan jumlah byte yang terbaca. */
    private fun readAt(ch: FileChannel, offset: Long, dst: ByteArray, len: Int): Int {
        val bb = ByteBuffer.wrap(dst, 0, len)
        var pos = offset
        while (bb.hasRemaining()) {
            val n = ch.read(bb, pos)
            if (n < 0) break
            pos += n
        }
        return bb.position()
    }

    private fun onBack() {
        if (busy) {
            log(tr("Tunggu proses berjalan selesai dulu.", "Wait for the running task to finish."))
            return
        }
        finish()
    }

    // ---------- Elemen tampilan, sama seperti FLASH FILE IMG ----------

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

    /** Titik oranye dengan cahaya tipis di sekelilingnya, seperti titik judul kartu di mockup. */
    private fun adbGlowDot(): FrameLayout = FrameLayout(this).apply {
        background = GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            colors = intArrayOf(AdbColor.GLOW_DOT, AdbColor.GLOW_DOT and 0x00FFFFFF)
            gradientRadius = dp(14).toFloat()
        }
        addView(
            View(this@AdbSideloadActivity).apply { background = adbOrangeDot() },
            FrameLayout.LayoutParams(dp(10), dp(10), Gravity.CENTER)
        )
    }

    /** Kotak langkah di kartu Zip Terkirim: isi gelap, garis pinggir hangat 1 dp, sudut 24 dp. */
    private fun adbStepBox(): GradientDrawable = GradientDrawable().apply {
        setColor(AdbColor.STEP_FILL)
        cornerRadius = dp(24).toFloat()
        setStroke(dp(1), AdbColor.STEP_BORDER)
    }

    /** Garis tipis hangat, seperti garis pemisah di mockup: 1 dp dengan jarak atas dan bawah. */
    private fun warmLine(atas: Int = 0, bawah: Int = 0): View = View(this).apply {
        setBackgroundColor(AdbColor.WARM_LINE)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
            topMargin = dp(atas)
            bottomMargin = dp(bawah)
        }
    }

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
                PathIcon(this@AdbSideloadActivity, Color.WHITE, 2.4f) { adbChevronPath(it, left = true) },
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

    /** Tombol oranye dengan kilau putih yang berjalan, sama seperti tombol FLASH FILE. Tulisan di tengah, dengan ikon kilat di kiri dan kanan. */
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
                AdbBoltView(this@AdbSideloadActivity, AdbColor.INK),
                LinearLayout.LayoutParams(dp(10), dp(12)).apply { marginEnd = dp(9) }
            )
            addView(textLine(label, 16f, color = AdbColor.INK).apply {
                typeface = Fonts.bold
                letterSpacing = 0.1f
            })
            addView(
                AdbBoltView(this@AdbSideloadActivity, AdbColor.INK),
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
                View(this@AdbSideloadActivity).apply { background = adbOrangeDot() },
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

/** Warna layar ADB SIDELOAD. Salinan dari warna FLASH FILE IMG, nilainya sama. */
internal object AdbColor {
    val ORANGE: Int = Color.parseColor("#FF6900")
    val PEACH: Int = Color.parseColor("#FFB36B")
    val PEACH_SOFT: Int = Color.parseColor("#40FFB36B")
    val INK: Int = Color.parseColor("#0A0F1A")
    val BG_TOP: Int = Color.parseColor("#3F424B")
    val BG_BOTTOM: Int = Color.parseColor("#1E2128")
    val CARD: Int = Color.parseColor("#2A2E37")
    val SUB: Int = Color.parseColor("#373A43")
    val SUB_END: Int = Color.parseColor("#2E323B")
    val LINE_SOFT: Int = Color.parseColor("#17FFFFFF")
    val DIVIDER: Int = Color.parseColor("#12FFFFFF")
    val TEXT: Int = Color.parseColor("#E8EAF0")
    val SEC: Int = Color.parseColor("#B9BFCC")
    val MUTED: Int = Color.parseColor("#A0A7B5")
    val GLOW_STRONG: Int = Color.parseColor("#6BFF6900")
    val GLOW_SOFT: Int = Color.parseColor("#29FF6900")
    val GLOW_CARD: Int = Color.parseColor("#3DFF6900")
    val RING_BORDER: Int = Color.parseColor("#8CFFCDA0")
    val BACK_BORDER: Int = Color.parseColor("#4DFFCDA0")
    val CIRCLE_BORDER: Int = Color.parseColor("#CCFFCDA0")
    val GLOW_DOT: Int = Color.parseColor("#CCFF6900")
    val WARM_LINE: Int = Color.parseColor("#24FFCDA0")
    val STEP_FILL: Int = Color.parseColor("#252930")
    val STEP_BORDER: Int = Color.parseColor("#33FFCDA0")
}

/**
 * Ikon kilat garis tipis untuk tombol JALANKAN, sama dengan opsi I di mockup.
 * Kotaknya 10 x 12 dp dengan gambar di tengah: tinggi tinta 11,5 dp (sama dengan tinggi huruf), garis 1,0 dp,
 * dan naik 0,75 dp supaya sejajar dengan huruf.
 */
internal class AdbBoltView(context: Context, private val ink: Int) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        color = ink
    }
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val garis = 1.0f * d                       // tebal garis dalam px
        val skala = (11.5f * d - garis) / 20f     // px untuk setiap satuan gambar; kilat setinggi 20 satuan
        val cx = width / 2f
        val cy = height / 2f - 0.75f * d          // pusat gambar, naik 0,75 dp
        paint.strokeWidth = garis
        // Titik kilat dalam satuan gambar; pusat kilat ada di (12, 12)
        val xs = floatArrayOf(13f, 3f, 12f, 11f, 21f, 12f)
        val ys = floatArrayOf(2f, 14f, 14f, 22f, 10f, 10f)
        path.rewind()
        for (i in xs.indices) {
            val x = cx + (xs[i] - 12f) * skala
            val y = cy + (ys[i] - 12f) * skala
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        canvas.drawPath(path, paint)
    }
}

/** Nama tombol di teks langkah: tulisan 800 berwarna peach, seperti di mockup. */
internal class AdbNameSpan : MetricAffectingSpan() {
    override fun updateDrawState(tp: TextPaint) {
        paintName(tp)
    }

    override fun updateMeasureState(tp: TextPaint) {
        paintName(tp)
    }

    private fun paintName(tp: TextPaint) {
        tp.typeface = Fonts.bold
        tp.color = AdbColor.PEACH
    }
}

/**
 * Cahaya yang berjalan mengelilingi garis tepi kartu. Salinan dari FlashBeamDrawable di FLASH FILE IMG.
 * Cahaya bergerak dengan jarak yang sama di setiap titik garis, jadi kecepatannya tetap di lengkungan dan di sisi lurus.
 */
internal class AdbBeamDrawable(
    private val radius: Float,
    private val lineWidth: Float,
    private val glowWidth: Float,
    private val glowBlur: Float
) : Drawable() {

    /** Potongan garis dengan satu warna. uFrom dan uTo adalah jarak di belakang kepala. */
    private class Piece(val uFrom: Float, val uTo: Float, val color: Int)

    companion object {
        // Satu putaran: 5 detik
        private const val PERIOD_MS = 5000L
        // Panjang sinar di depan kepala dan panjang ekor, sebagai bagian dari keliling
        private const val AHEAD = 0.02f
        private const val TAIL = 0.11f
        // Bagian ekor yang masih terang: 40% dari panjang ekor
        private const val RAMP = 0.044f
        private const val CORE_PIECES = 32
        private const val GLOW_PIECES = 8
        // Sinar luar memakai alpha 140 (sekitar 0,55)
        private const val GLOW_ALPHA = 0.549f
    }

    private val rect = RectF()
    private val path = Path()
    private val measure = PathMeasure()
    private val piece = Path()
    private var length = 0f
    private val corePieces = ArrayList<Piece>()
    private val glowPieces = ArrayList<Piece>()
    private val startMs = SystemClock.uptimeMillis()

    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = lineWidth
        strokeCap = Paint.Cap.BUTT
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = glowWidth
        strokeCap = Paint.Cap.BUTT
        maskFilter = BlurMaskFilter(glowBlur, BlurMaskFilter.Blur.NORMAL)
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        if (bounds.width() <= 0 || bounds.height() <= 0) {
            length = 0f
            return
        }
        // Garis digambar di tengah lebarnya, supaya pas di atas garis tepi kartu
        rect.set(bounds)
        rect.inset(lineWidth / 2f, lineWidth / 2f)
        path.reset()
        path.addRoundRect(rect, radius, radius, Path.Direction.CW)
        measure.setPath(path, true)
        length = measure.length
        corePieces.clear()
        glowPieces.clear()
        buildPieces(corePieces, CORE_PIECES, 1f)
        buildPieces(glowPieces, GLOW_PIECES, GLOW_ALPHA)
    }

    /** Membagi sinar menjadi potongan kecil, masing-masing dengan warnanya sendiri. */
    private fun buildPieces(list: MutableList<Piece>, count: Int, alphaMul: Float) {
        val from = -AHEAD * length
        val step = (TAIL * length - from) / count
        for (k in 0 until count) {
            val u0 = from + step * k
            val u1 = u0 + step
            val c = colorAt((u0 + u1) / 2f)
            val a = (Color.alpha(c) * alphaMul).toInt()
            list.add(Piece(u0, u1, Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))))
        }
    }

    /** Warna sinar pada jarak u dari kepala. Nilai u negatif berarti di depan kepala. */
    private fun colorAt(u: Float): Int {
        val ramp = RAMP * length
        val tail = TAIL * length
        return when {
            u < 0f -> {
                val t = Math.min(1f, -u / (AHEAD * length))
                Color.argb(alphaByte(1f - t), 255, 236, 214)
            }
            u < ramp -> {
                val t = u / ramp
                Color.argb(alphaByte(1f - 0.412f * t), 255, (236f - 131f * t).toInt(), (214f - 214f * t).toInt())
            }
            else -> {
                val t = Math.min(1f, (u - ramp) / (tail - ramp))
                Color.argb(alphaByte(0.588f * (1f - t)), 255, 105, 0)
            }
        }
    }

    private fun alphaByte(a: Float): Int = (a.coerceIn(0f, 1f) * 255f).toInt()

    override fun draw(canvas: Canvas) {
        if (length <= 0f) return
        val elapsed = (SystemClock.uptimeMillis() - startMs) % PERIOD_MS
        // Posisi kepala dalam jarak: satu putaran penuh = satu keliling, jadi kecepatannya sama di mana pun
        val head = elapsed.toFloat() * length / PERIOD_MS
        for (p in glowPieces) drawPiece(canvas, p, head, glowPaint)
        for (p in corePieces) drawPiece(canvas, p, head, corePaint)
        // Minta gambar berikutnya, supaya cahaya terus berjalan
        invalidateSelf()
    }

    private fun drawPiece(canvas: Canvas, p: Piece, head: Float, paint: Paint) {
        piece.reset()
        addArc(head - p.uTo, head - p.uFrom)
        paint.color = p.color
        canvas.drawPath(piece, paint)
    }

    /** Menambahkan potongan garis dari jarak a sampai b. Bila melewati titik awal, potongannya dibagi dua. */
    private fun addArc(a: Float, b: Float) {
        var s = a % length
        if (s < 0f) s += length
        val e = s + (b - a)
        if (e <= length) {
            measure.getSegment(s, e, piece, true)
        } else {
            measure.getSegment(s, length, piece, true)
            measure.getSegment(0f, e - length, piece, false)
        }
    }

    override fun setAlpha(alpha: Int) {
        corePaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        corePaint.colorFilter = colorFilter
        glowPaint.colorFilter = colorFilter
    }

    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
