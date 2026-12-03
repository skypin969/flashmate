package com.skypin.flasher

import android.content.Context
import android.animation.Animator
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
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.cos
import kotlin.math.sin

/** Tinggi kotak log di halaman ROM, sama dengan LOG_HEIGHT_DP di FlasherBase. */
private const val ROM_LOG_HEIGHT_DP = 188

/** Warna halaman ROM. Nilainya diambil dari mockup oranye-putih yang sudah disetujui. */
private object RomColor {
    val ORANGE: Int = Color.parseColor("#FF6900")
    val PEACH: Int = Color.parseColor("#FFB36B")
    val PEACH_LIGHT: Int = Color.parseColor("#FFD9A8")
    val PEACH_SOFT: Int = Color.parseColor("#40FFB36B")
    val INK: Int = Color.parseColor("#0A0F1A")
    val BG_TOP: Int = Color.parseColor("#3F424B")
    val BG_BOTTOM: Int = Color.parseColor("#1E2128")
    val CARD: Int = Color.parseColor("#2A2E37")
    val SUB: Int = Color.parseColor("#373A43")
    val SUB_END: Int = Color.parseColor("#2E323B")
    val BORDER: Int = Color.parseColor("#3F4450")
    val LINE_SOFT: Int = Color.parseColor("#17FFFFFF")
    val DIVIDER: Int = Color.parseColor("#12FFFFFF")
    val TEXT: Int = Color.parseColor("#E8EAF0")
    val SEC: Int = Color.parseColor("#B9BFCC")
    val MUTED: Int = Color.parseColor("#A0A7B5")
    val WARN: Int = Color.parseColor("#F5CD7A")
    val WARN_BG: Int = Color.parseColor("#4A3D1C")
    val WARN_SOFT: Int = Color.parseColor("#1AF5CD7A")
    val GLOW_STRONG: Int = Color.parseColor("#6BFF6900")
    val GLOW_SOFT: Int = Color.parseColor("#29FF6900")
    val GLOW_CARD: Int = Color.parseColor("#3DFF6900")
    val GLOW_TILE: Int = Color.parseColor("#47FF6900")
    val GLOW_WARN_TILE: Int = Color.parseColor("#38F5CD7A")
    val RING_BORDER: Int = Color.parseColor("#8CFFCDA0")
    val RING_WARN: Int = Color.parseColor("#8CF5CD7A")
    val BACK_BORDER: Int = Color.parseColor("#4DFFCDA0")
    val CIRCLE_BORDER: Int = Color.parseColor("#CCFFCDA0")
}

/**
 * Halaman Flash fastboot ROM: pilih folder paket ROM yang sudah diekstrak, script flash_all.sh dipilih otomatis,
 * isi file diperiksa otomatis, lalu jalankan.
 */
class FlashRomActivity : FlasherBase() {

    @Volatile private var romSource: RomSource? = null
    @Volatile private var romName = ""
    /** "flash_all.sh" jika ada di paket. Null jika tidak ada. */
    @Volatile private var romScript: String? = null
    /** True jika pemeriksaan menemukan file korup atau hilang. JALANKAN dimatikan. */
    @Volatile private var checkBlocked = false
    /** True jika rencana (mode uji atau flash asli) menemukan kesalahan. JALANKAN dimatikan sampai folder dipilih lagi. */
    @Volatile private var planBlocked = false
    /** True setelah halaman ditutup, supaya pemeriksaan yang sedang berjalan berhenti. */
    @Volatile private var closing = false

    private lateinit var romInfo: TextView
    private lateinit var missingText: TextView
    private lateinit var scriptRow: LinearLayout
    private lateinit var runBtn: Button
    private lateinit var runFrame: FrameLayout
    private lateinit var checkCard: LinearLayout
    private lateinit var progressBox: LinearLayout
    private lateinit var progressHead: TextView
    private lateinit var progressBar: LinearLayout
    private lateinit var progressFill: View
    private lateinit var progressRest: View
    private lateinit var progressDetail: TextView
    private lateinit var resultBox: LinearLayout
    private lateinit var ujiLabel: TextView
    private lateinit var gearBtn: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Bar status dibuat transparan dan halaman digambar sampai ke atas layar
        window.statusBarColor = Color.TRANSPARENT
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        refreshUjiLabel()
    }

    /** Tulisan MODE UJI di samping tombol pojok kanan atas selalu tampil. Status on/off ada di popup pengaturan. */
    private fun refreshUjiLabel() {
        ujiLabel.visibility = View.VISIBLE
    }

    // ---------- Tampilan halaman ROM: oranye-putih, sama dengan layar awal ----------

    /** Palet khusus halaman ini. Halaman lain tetap memakai palet aslinya. */
    private val romPalette = Palette(
        bg = RomColor.BG_TOP,
        card = RomColor.CARD,
        sub = RomColor.SUB,
        text = RomColor.TEXT,
        sec = RomColor.SEC,
        muted = RomColor.MUTED,
        border = RomColor.BORDER,
        accent = RomColor.PEACH,
        onAccent = RomColor.INK,
        soft = RomColor.SUB,
        ok = RomColor.SUB,
        okText = RomColor.PEACH,
        warnBg = RomColor.WARN_BG,
        warnText = RomColor.WARN,
        danger = NeonTheme.DANGER,
        onDanger = NeonTheme.ON_DANGER,
        tgSoft = RomColor.SUB,
        tgIcon = RomColor.PEACH,
        ghSoft = RomColor.SUB,
        ghIcon = RomColor.PEACH
    )

    /** Animasi tombol JALANKAN dan garis tepi. Dihentikan saat layar ditutup. */
    private val romAnimators = ArrayList<Animator>()

    private fun pal(): Palette = romPalette

    /** Latar halaman: gradasi abu ke gelap, dengan cahaya oranye di kanan atas dan kiri bawah. */
    private fun romBackground(): LayerDrawable {
        val base = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(RomColor.BG_TOP, RomColor.BG_BOTTOM)
        )
        return LayerDrawable(arrayOf<Drawable>(
            base,
            radialGlow(RomColor.GLOW_STRONG, 1f, 0f, 300, 0),
            radialGlow(RomColor.GLOW_SOFT, 0f, 1f, 260, 0)
        ))
    }

    /** Cahaya radial dari titik (cx, cy) yang memudar ke transparan. Posisi dalam pecahan dari ukuran kotak. */
    private fun radialGlow(color: Int, cx: Float, cy: Float, radiusDp: Int, cornerDp: Int): GradientDrawable =
        GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            colors = intArrayOf(color, color and 0x00FFFFFF)
            setGradientCenter(cx, cy)
            gradientRadius = dp(radiusDp).toFloat()
            cornerRadius = dp(cornerDp).toFloat()
        }

    /** Kartu oranye-putih: garis pinggir gradasi (jika [ring]), isi gelap, dan cahaya kiri atas. */
    private fun romCard(radiusDp: Int, ring: Boolean): LayerDrawable {
        val inset = if (ring) dp(2) else 0
        val innerDp = if (ring) radiusDp - 2 else radiusDp
        val layers = mutableListOf<Drawable>()
        if (ring) {
            layers.add(
                GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(RomColor.ORANGE, RomColor.PEACH_SOFT)
                ).apply { cornerRadius = dp(radiusDp).toFloat() }
            )
        }
        layers.add(GradientDrawable().apply {
            setColor(RomColor.CARD)
            cornerRadius = dp(innerDp).toFloat()
        })
        layers.add(radialGlow(RomColor.GLOW_CARD, 0f, 0f, 220, innerDp))
        val card = LayerDrawable(layers.toTypedArray())
        for (i in 1 until layers.size) card.setLayerInset(i, inset, inset, inset, inset)
        return card
    }

    /** Kotak kaca kecil: isi gelap, garis pinggir [border], dan cahaya [glow] di kiri atas. */
    private fun romTile(radiusDp: Int, border: Int, glow: Int): LayerDrawable {
        val base = GradientDrawable().apply {
            setColor(RomColor.CARD)
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(1), border)
        }
        val tile = LayerDrawable(arrayOf<Drawable>(base, radialGlow(glow, 0f, 0f, 60, radiusDp - 1)))
        tile.setLayerInset(1, dp(1), dp(1), dp(1), dp(1))
        return tile
    }

    /** Kotak oranye solid untuk ikon di dalam kartu dan popup. */
    private fun romOrangeTile(radiusDp: Int): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(RomColor.ORANGE, RomColor.PEACH)).apply {
            cornerRadius = dp(radiusDp).toFloat()
        }

    /** Baris kaca: gradasi abu tua dengan garis pinggir tipis. */
    private fun romRowBg(radiusDp: Int, stroke: Int = RomColor.LINE_SOFT): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(RomColor.SUB, RomColor.SUB_END)).apply {
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(1), stroke)
        }

    /** Lingkaran kaca dengan garis pinggir peach, untuk tanda panah. */
    private fun glassCircle(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        gradientType = GradientDrawable.RADIAL_GRADIENT
        colors = intArrayOf(Color.parseColor("#3DFFE2C2"), Color.parseColor("#0FFFFFFF"))
        setGradientCenter(0.3f, 0.24f)
        gradientRadius = dp(18).toFloat()
        setStroke(dp(1), RomColor.CIRCLE_BORDER)
    }

    /** Tulisan bergradasi oranye ke [to]. Dipasang setelah teks diisi. */
    private fun romGradientText(view: TextView, to: Int = RomColor.PEACH) {
        view.post {
            val width = view.paint.measureText(view.text.toString())
            view.paint.shader = LinearGradient(
                0f, 0f, width, 0f,
                intArrayOf(RomColor.ORANGE, to), null, Shader.TileMode.CLAMP
            )
            view.invalidate()
        }
    }

    /** Keterangan kecil di dalam kartu, tebal 600. */
    private fun romCaption(s: String, color: Int = RomColor.SEC): TextView =
        textLine(s, 12f, color = color).apply { typeface = Fonts.semibold }

    /** Kotak keterangan dengan latar lembut dan teks berwarna. */
    private fun romNote(text: String, color: Int, fill: Int, stroke: Int?, topDp: Int): TextView =
        textLine(text, 12f, color = color).apply {
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(fill)
                cornerRadius = dp(14).toFloat()
                if (stroke != null) setStroke(dp(1), stroke)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(topDp) }
        }

    /**
     * Popup kecil di bawah tombol pengaturan: saklar Mode uji dan penjelasannya.
     * Mode uji hanya berubah saat pengguna mengetuk saklar ini. Aplikasi tidak pernah mengubahnya sendiri.
     */
    private fun showUjiPopup() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = romCard(24, ring = true)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
        }
        row.addView(
            FrameLayout(this).apply {
                background = romOrangeTile(12)
                addView(
                    PathIcon(this@FlashRomActivity, RomColor.INK, 2f) { gearPath(it) },
                    FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)
                )
            },
            LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(12) }
        )
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(textLine(tr("Mode uji", "Test mode"), 15f, medium = true, color = RomColor.TEXT))
        val state = textLine("", 12f, medium = true).apply {
            setPadding(dp(10), dp(2), dp(10), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        }
        textCol.addView(state)
        row.addView(textCol)
        val toggle = NeonToggle(this).apply {
            isChecked = FlashSettings.dryRun(this@FlashRomActivity)
            // Klik ditangani oleh baris, supaya nilai selalu disimpan
            isClickable = false
        }
        row.addView(toggle)
        fun showState(on: Boolean) {
            state.text = if (on) tr("aktif", "on") else tr("nonaktif", "off")
            state.setTextColor(if (on) RomColor.PEACH else RomColor.WARN)
            state.background = GradientDrawable().apply {
                setColor(if (on) Color.parseColor("#24FF6900") else RomColor.WARN_SOFT)
                cornerRadius = dp(999).toFloat()
            }
        }
        showState(toggle.isChecked)
        row.setOnClickListener {
            if (busy) {
                log(tr("Tunggu proses berjalan selesai dulu.", "Wait for the running task to finish."))
                return@setOnClickListener
            }
            val on = !toggle.isChecked
            toggle.isChecked = on
            FlashSettings.setDryRun(this@FlashRomActivity, on)
            showState(on)
            refreshUjiLabel()
        }
        content.addView(row)
        content.addView(romNote(
            tr("aktif: JALANKAN hanya memeriksa dan menulis langkah di log. tidak ada data yang dikirim ke hp target.",
                "on: RUN only checks and writes the steps to the log. no data is sent to the target phone."),
            RomColor.SEC, Color.parseColor("#0AFFFFFF"), RomColor.DIVIDER, 12
        ))
        content.addView(romNote(
            tr("nonaktif: flash sungguhan. semua data di hp target dihapus.",
                "off: real flash. all data on the target phone is erased."),
            RomColor.WARN, RomColor.WARN_SOFT, null, 8
        ))

        val popup = PopupWindow(content, dp(290), LinearLayout.LayoutParams.WRAP_CONTENT, true)
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.isOutsideTouchable = true
        popup.elevation = dp(8).toFloat()
        popup.showAsDropDown(gearBtn, 0, dp(6), Gravity.END)
    }

    /**
     * Popup urutan aman: muncul saat tombol peringatan ditekan.
     * Isinya tidak tampil di layar utama, supaya halaman tetap lega.
     */
    private fun showWarnPopup(anchor: View) {
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = romCard(24, ring = true)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(
            FrameLayout(this).apply {
                background = romOrangeTile(12)
                addView(
                    PathIcon(this@FlashRomActivity, RomColor.INK, 2f) { warnPath(it) },
                    FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)
                )
            },
            LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(12) }
        )
        head.addView(textLine(tr("urutan yang aman:", "safe order:"), 15f, medium = true, color = RomColor.PEACH))
        body.addView(head)

        // Setiap langkah dipisah garis tipis, teksnya sama dengan sebelumnya
        val steps = tr(
            "1. tunggu pemeriksaan file selesai, otomatis setelah pilih folder\n" +
                "2. aktifkan MODE UJI lewat ikon pengaturan di kanan atas, lalu JALANKAN. Mode uji hanya membaca HP target dan menyusun rencana, tidak mengirim data\n" +
                "3. baca CATATAN dan daftar langkah di log. Kalau ada yang diblokir, perbaiki dulu\n" +
                "4. matikan MODE UJI, lalu JALANKAN lagi untuk flash sungguhan",
            "1. wait for the file check to finish, it runs automatically after you choose the folder\n" +
                "2. turn on TEST MODE with the settings icon at the top right, then RUN. Test mode only reads the target phone and builds a plan, it sends no data\n" +
                "3. read CATATAN and the step list in the log. If something is blocked, fix it first\n" +
                "4. turn TEST MODE off, then RUN again for the real flash"
        )
        for (step in steps.split("\n")) {
            body.addView(
                View(this).apply { setBackgroundColor(RomColor.DIVIDER) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply { topMargin = dp(7) }
            )
            body.addView(textLine(step, 12f, color = RomColor.TEXT).apply { setPadding(0, dp(7), 0, dp(7)) })
        }
        body.addView(romNote(
            tr("jika CATATAN menulis daftar CRC tidak dikirim, flash tetap jalan dengan batas kiriman HP. Isi file sudah diperiksa sebelum flash, tetapi tidak diperiksa lagi saat dikirim.",
                "if CATATAN says the CRC list is not sent, the flash still runs with the phone's send limit. The files were checked before the flash, but not checked again while they are sent."),
            RomColor.WARN, RomColor.WARN_SOFT, null, 10
        ))
        body.addView(romNote(
            tr("flash bisa menghapus data, jadi backup dulu. Selama flash, layar HP yang menjalankan aplikasi ini tidak boleh mati atau terkunci dan juga jangan menekan tombol apapun.",
                "flashing can erase data, so back up first. During the flash, the screen of the phone running this app must not turn off or lock, and do not press any button."),
            RomColor.WARN, RomColor.WARN_SOFT, null, 8
        ))

        val popup = PopupWindow(body, dp(310), LinearLayout.LayoutParams.WRAP_CONTENT, true)
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.isOutsideTouchable = true
        popup.elevation = dp(8).toFloat()
        popup.showAsDropDown(anchor, 0, dp(6), Gravity.END)
    }

    /** Baris hasil cocok: kotak oranye berisi tanda centang, judul, dan keterangan. */
    private fun okRow(head: String, sub: String?): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = romRowBg(16)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        row.addView(
            FrameLayout(this).apply {
                background = romOrangeTile(10)
                addView(
                    PathIcon(this@FlashRomActivity, RomColor.INK, 2.2f) { checkPath(it) },
                    FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)
                )
            },
            LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(10) }
        )
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(textLine(head, 14f, medium = true, color = RomColor.PEACH))
        if (sub != null) col.addView(textLine(sub, 12f, color = RomColor.MUTED))
        row.addView(col)
        return row
    }

    override fun onDestroy() {
        closing = true
        romAnimators.forEach { it.cancel() }
        romAnimators.clear()
        super.onDestroy()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQ_PICK_TREE -> loadRomFolder(uri)
        }
    }

    private fun pickRomFolder() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_PICK_TREE)
    }

    /** Baca folder, pilih script, lalu langsung periksa isi file. */
    private fun loadRomFolder(tree: Uri) {
        runTask(tr("Baca dan periksa folder ROM", "Read and check ROM folder")) {
            runCatching { contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val src = SafRomSource(contentResolver, tree)
            setRom(src, tree.lastPathSegment ?: "folder")
            val script = romScript
            if (script != null) checkRom(src, script)
        }
    }

    /** Memilih flash_all.sh otomatis. JALANKAN tetap mati sampai pemeriksaan file selesai. */
    private fun setRom(src: RomSource, name: String) {
        // Script flash_all_except_data_storage.sh tidak dipakai di aplikasi ini, jadi disembunyikan
        val scripts = listScripts(src).filter { it != "flash_all_except_data_storage.sh" }
        val script = if ("flash_all.sh" in scripts) "flash_all.sh" else null
        romSource = src
        romName = name
        romScript = script
        checkBlocked = false
        planBlocked = false
        val msg = if (script == null) {
            tr("Paket: $name\nTidak ada script flash (flash_all.sh) di paket ini.",
                "Package: $name\nNo flash script (flash_all.sh) in this package.")
        } else {
            tr("Paket: $name\nScript dipilih otomatis: flash_all.sh",
                "Package: $name\nScript chosen automatically: flash_all.sh")
        }
        runOnUiThread {
            romInfo.text = tr("Paket: $name", "Package: $name")
            missingText.visibility = if (script == null) View.VISIBLE else View.GONE
            scriptRow.visibility = if (script != null) View.VISIBLE else View.GONE
            setRunEnabled(false)
            if (script == null) {
                checkCard.visibility = View.GONE
            } else {
                checkCard.visibility = View.VISIBLE
                resultBox.visibility = View.GONE
                progressBox.visibility = View.VISIBLE
                progressHead.text = tr("memeriksa file", "checking files")
                progressDetail.text = ""
                setCheckProgress(0)
            }
        }
        log(msg.replace("\n", " | "))
    }

    /** Memeriksa isi semua file paket dengan daftar pembanding dari paket itu sendiri. Dipanggil di dalam tugas latar. */
    private fun checkRom(src: RomSource, script: String) {
        log(tr("Periksa file ROM. Ini bisa memakan waktu beberapa menit.",
            "Checking ROM files. This can take a few minutes."))
        val result = try {
            verifyRom(src, script, { closing }, { pr -> runOnUiThread { showProgress(pr) } }) { m -> log(m) }
        } catch (e: CheckCancelled) {
            return
        }
        checkBlocked = result.blocked
        runOnUiThread { showResult(result) }
    }

    private fun setRunEnabled(on: Boolean) {
        runBtn.isEnabled = on
        runFrame.alpha = if (on) 1f else 0.4f
    }

    private fun setCheckProgress(percent: Int) {
        val pct = percent.coerceIn(0, 100)
        (progressFill.layoutParams as LinearLayout.LayoutParams).weight = pct.toFloat()
        (progressRest.layoutParams as LinearLayout.LayoutParams).weight = (100 - pct).toFloat()
        progressBar.requestLayout()
    }

    private fun showProgress(pr: CheckProgress) {
        progressHead.text = tr("memeriksa ${pr.index} dari ${pr.total} file", "checking ${pr.index} of ${pr.total} files")
        progressDetail.text = tr("${pr.file} · ${human(pr.fileDone)} dari ${human(pr.fileSize)}",
            "${pr.file} · ${human(pr.fileDone)} of ${human(pr.fileSize)}")
        setCheckProgress(if (pr.allTotal > 0L) (pr.allDone * 100L / pr.allTotal).toInt() else 0)
    }

    /** Satu baris hasil: titik warna, judul, keterangan, dan daftar nama file. */
    private fun resultRow(color: Int, head: String, sub: String?, names: List<String>): LinearLayout {
        val p = pal()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        row.addView(View(this).apply {
            background = rounded(color, 4, null)
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                topMargin = dp(5)
                marginEnd = dp(8)
            }
        })
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(textLine(head, 14f, medium = true, color = color))
        if (sub != null) col.addView(textLine(sub, 12f, color = p.muted))
        if (names.isNotEmpty()) {
            val shown = names.take(8).toMutableList()
            if (names.size > 8) shown.add(tr("dan ${names.size - 8} file lain", "and ${names.size - 8} more files"))
            col.addView(textLine(shown.joinToString("\n"), 12f, color = p.text, mono = true).apply {
                setPadding(0, dp(4), 0, 0)
            })
        }
        row.addView(col)
        return row
    }

    /**
     * Menampilkan hasil pemeriksaan. JALANKAN hanya menyala jika tidak ada file korup atau hilang.
     * Warna merah dan kuning hanya dipakai untuk masalah. File tanpa pembanding ditulis kecil dan abu-abu.
     */
    private fun showResult(r: RomCheckResult) {
        val p = pal()
        val ok = r.of(FileVerdict.OK)
        val corrupt = r.of(FileVerdict.CORRUPT)
        val missing = r.of(FileVerdict.MISSING)
        val unknown = r.of(FileVerdict.UNKNOWN)
        val total = r.items.size
        val clean = corrupt.isEmpty() && missing.isEmpty()
        val redo = tr("ekstrak ulang file .tgz, lalu pilih folder lagi", "extract the .tgz again, then choose the folder again")

        resultBox.removeAllViews()
        if (corrupt.isNotEmpty()) {
            resultBox.addView(resultRow(
                p.danger,
                tr("${corrupt.size} file korup", "${corrupt.size} corrupt files"),
                redo,
                corrupt.map { it.file }
            ))
        }
        if (missing.isNotEmpty()) {
            resultBox.addView(resultRow(
                p.danger,
                tr("${missing.size} file hilang", "${missing.size} missing files"),
                redo,
                missing.map { it.file }
            ))
        }
        if (ok.isNotEmpty()) {
            val head = when {
                ok.size == total -> tr("$total dari $total file cocok", "$total of $total files match")
                clean -> tr("${ok.size} file cocok, tidak ada file korup", "${ok.size} files match, no corrupt files")
                else -> tr("${ok.size} file cocok", "${ok.size} files match")
            }
            val sub = if (ok.size == total) {
                tr("isi semua file sama dengan daftar dari paket", "all file contents match the package's list")
            } else {
                null
            }
            resultBox.addView(okRow(head, sub))
        }
        if (unknown.isNotEmpty()) {
            if (!r.hasLists) {
                // Paket tanpa daftar sama sekali: ini perlu terlihat jelas
                resultBox.addView(resultRow(
                    p.warnText,
                    tr("isi file tidak bisa dipastikan", "file contents could not be confirmed"),
                    tr("paket ini tidak punya daftar pembanding", "this package has no reference list"),
                    emptyList()
                ))
            } else {
                val shown = unknown.map { it.file }.take(8).toMutableList()
                if (unknown.size > 8) shown.add(tr("dan ${unknown.size - 8} file lain", "and ${unknown.size - 8} more files"))
                resultBox.addView(textLine(
                    tr("${unknown.size} file tanpa pembanding: ", "${unknown.size} files without a reference: ") +
                        shown.joinToString(", "),
                    12f,
                    color = p.muted
                ).apply { setPadding(dp(16), dp(6), 0, 0) })
            }
        }
        progressBox.visibility = View.GONE
        resultBox.visibility = View.VISIBLE
        setRunEnabled(romScript != null && !r.blocked)
    }

    /** Alur JALANKAN: cek perangkat, buat rencana dari flash_all.sh, tulis langkahnya ke log, lalu jalankan. */
    private fun onRunRom() {
        val t = requireTarget() ?: return
        val src = romSource
        val script = romScript
        if (src == null || script == null) {
            alert(tr("Pilih paket ROM yang berisi flash_all.sh dulu.",
                "Choose a ROM package that contains flash_all.sh first."))
            return
        }
        if (checkBlocked) {
            alert(tr("Ada file korup atau hilang di paket ini. Ekstrak ulang file .tgz, lalu pilih folder lagi.",
                "This package has corrupt or missing files. Extract the .tgz again, then choose the folder again."))
            return
        }
        if (planBlocked) {
            alert(tr("Mode uji menemukan kesalahan di paket ini, jadi JALANKAN dimatikan. Baca isi log, lalu pilih folder ROM lagi.",
                "Test mode found errors in this package, so RUN is turned off. Read the log, then choose the ROM folder again."))
            return
        }
        val dry = FlashSettings.dryRun(this)
        val msg = if (dry) {
            tr("Mode uji: tidak ada data yang dikirim ke perangkat. Lanjutkan?",
                "Test mode: no data is sent to the device. Continue?")
        } else {
            tr("PERINGATAN: flash asli akan menghapus semua data di ${t.product} (${t.serial}) " +
                "dan menimpa semua partisi yang sudah diubah. Lanjutkan?",
                "WARNING: real flash will erase all data on ${t.product} (${t.serial}) " +
                    "and overwrite every changed partition. Continue?")
        }
        confirm(msg) {
            runTask(if (dry) tr("Mode uji ROM", "ROM test mode") else tr("Flash ROM", "Flash ROM")) {
                withFastboot { fb ->
                    val now = readDevice(fb)
                    ensureSameDevice(now, t)
                    val p = buildPlan(src, script, now, romName)
                    if (p.errors.isNotEmpty()) {
                        // Rencana tidak boleh jalan: catat alasannya, lalu matikan JALANKAN sampai folder dipilih lagi
                        log(describePlan(p, src))
                        planBlocked = true
                        runOnUiThread { setRunEnabled(false) }
                        throw FastbootException(p.errors.joinToString("; "))
                    }
                    log(describePlan(p, src))
                    runPlan(fb, src, p, dry) { m -> log(m) }
                }
            }
        }
    }

    /** Tombol Kembali: kapsul gelap berisi lingkaran kaca dengan tanda <, lalu tulisan Kembali. */
    private fun romBackButton(onClick: () -> Unit): LinearLayout {
        val circle = FrameLayout(this).apply {
            background = glassCircle()
            addView(
                PathIcon(this@FlashRomActivity, Color.WHITE, 2.4f) { chevronPath(it, left = true) },
                FrameLayout.LayoutParams(dp(12), dp(12), Gravity.CENTER)
            )
        }
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = romRowBg(12, RomColor.BACK_BORDER)
            setPadding(dp(6), 0, dp(14), 0)
            addView(circle, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(8) })
            addView(textLine(tr("Kembali", "Back"), 14f, medium = true, color = RomColor.TEXT))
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

    /** Garis berjalan di tepi kotak, ukurannya sama dengan kotak di bawahnya. Tidak menangkap sentuhan. */
    private fun romBeam(radiusDp: Int): View = View(this).apply {
        background = RomBeamDrawable(dp(radiusDp - 1).toFloat(), dp(2).toFloat(), dp(3).toFloat(), dp(2).toFloat())
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
    }
    
    /** Kotak log: gradasi gelap, judul "Log" dengan titik oranye, lalu isi log. */
    private fun romLogBox(): LinearLayout {
        val box = makeLog(fill = true)
        val title = box.getChildAt(0)
        box.removeViewAt(0)
        val dot = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(RomColor.ORANGE, RomColor.PEACH)
            ).apply { shape = GradientDrawable.OVAL }
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
            addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) })
            addView(title)
        }
        box.addView(head, 0)
        (title as? TextView)?.apply {
            setTextColor(RomColor.PEACH)
            textSize = 13f
            typeface = Fonts.semibold
        }
        box.background = romCard(20, ring = true)
        box.setPadding(dp(14), dp(12), dp(14), dp(12))
        return box
    }

    /** Halaman ROM: isi di atas, log di bawah. Latar memakai cahaya oranye. */
    private fun romPage(top: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = romBackground()
        // Latar ikut masuk ke area bar status HP, isi tetap di bawahnya
        setOnApplyWindowInsetsListener { v, insets ->
            v.setPadding(0, insets.systemWindowInsetTop, 0, 0)
            insets
        }
        addView(top, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        val logFrame = FrameLayout(this@FlashRomActivity).apply {
            addView(romLogBox(), FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))
            addView(romBeam(20))
        }
        addView(
            logFrame,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(ROM_LOG_HEIGHT_DP)).apply {
                topMargin = dp(8)
                marginStart = dp(16)
                marginEnd = dp(16)
                bottomMargin = dp(16)
            }
        )
    }

    private fun buildUi() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(8))
            clipChildren = false
        }

        // Baris atas: Kembali di kiri, tanda MODE UJI dan tombol pengaturan di kanan.
        val back = romBackButton { finish() }
        gearBtn = FrameLayout(this).apply {
            background = romTile(12, RomColor.RING_BORDER, RomColor.GLOW_TILE)
            isClickable = true
            isFocusable = true
            setOnClickListener { showUjiPopup() }
            addView(
                PathIcon(this@FlashRomActivity, RomColor.PEACH, 2f) { gearPath(it) },
                FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)
            )
        }
        // Tanda MODE UJI bergradasi oranye. Hanya tampil saat mode uji aktif.
        ujiLabel = textLine(tr("MODE UJI", "TEST MODE"), 13f, medium = true).apply {
            letterSpacing = 0.15f
            setPadding(0, 0, dp(12), 0)
            romGradientText(this, RomColor.PEACH_LIGHT)
        }
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(back)
            addView(ujiLabel)
            addView(gearBtn, LinearLayout.LayoutParams(dp(36), dp(36)))
        }
        content.addView(topRow)

        val tgt = Session.target
        val titleBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleBlock.addView(textLine(tr("FLASH FASTBOOT ROM", "FLASH FASTBOOT ROM"), 22f, medium = true).apply {
            romGradientText(this)
        })
        titleBlock.addView(
            romCaption(
                if (tgt != null) "${marketName(tgt.product)} · ${tgt.product}"
                else tr("Target belum dicek", "Target not checked yet"),
                RomColor.MUTED
            ).apply { setPadding(0, dp(8), 0, dp(2)) }
        )
        // Tombol peringatan di kanan judul. Ketuk untuk membuka popup urutan aman.
        val warnBtn = FrameLayout(this).apply {
            background = romTile(12, RomColor.RING_WARN, RomColor.GLOW_WARN_TILE)
            isClickable = true
            isFocusable = true
            addView(
                PathIcon(this@FlashRomActivity, RomColor.WARN, 2f) { warnPath(it) },
                FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)
            )
        }
        warnBtn.setOnClickListener { showWarnPopup(warnBtn) }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(0, dp(8), 0, 0)
        }
        titleRow.addView(titleBlock)
        titleRow.addView(warnBtn, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginStart = dp(8) })
        content.addView(titleRow)

        // Kartu utama: langkah pilih folder, lalu pemeriksaan file di bawahnya
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = romCard(24, ring = true)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        form.addView(romCaption(tr("sebelum pilih folder, ekstrak dulu file fastboot.tgz",
            "Before choosing a folder, extract fastboot.tgz first")))

        // Baris PILIH FOLDER: ubin oranye dengan ikon folder, keterangan paket, dan panah lingkaran kaca
        val folderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = romRowBg(20)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            isClickable = true
            isFocusable = true
            setOnClickListener { pickRomFolder() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        folderRow.addView(
            FrameLayout(this).apply {
                background = romOrangeTile(14)
                addView(
                    PathIcon(this@FlashRomActivity, RomColor.INK, 2f) { folderPath(it) },
                    FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
                )
            },
            LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(12) }
        )
        val folderText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        folderText.addView(textLine(tr("PILIH FOLDER", "CHOOSE FOLDER"), 15f, medium = true, color = RomColor.TEXT))
        romInfo = textLine(tr("belum ada paket rom dipilih", "No ROM package chosen yet"), 12f, color = RomColor.MUTED, mono = true)
        romInfo.setPadding(0, dp(2), 0, 0)
        folderText.addView(romInfo)
        folderRow.addView(folderText)
        folderRow.addView(
            FrameLayout(this).apply {
                background = glassCircle()
                addView(
                    PathIcon(this@FlashRomActivity, RomColor.PEACH, 2.4f) { chevronPath(it, left = false) },
                    FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER)
                )
            },
            LinearLayout.LayoutParams(dp(30), dp(30))
        )
        form.addView(folderRow)

        // Setelah paket dipilih: flash_all.sh tampil sebagai pil oranye, dengan keterangan dipilih otomatis
        scriptRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
            visibility = View.GONE
        }
        scriptRow.addView(textLine("flash_all.sh", 13f, medium = true, color = RomColor.INK).apply {
            setPadding(dp(14), dp(4), dp(14), dp(4))
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(RomColor.ORANGE, RomColor.PEACH)
            ).apply { cornerRadius = dp(999).toFloat() }
        })
        scriptRow.addView(textLine(tr("dipilih otomatis", "chosen automatically"), 12f, color = RomColor.SEC).apply {
            setPadding(dp(10), 0, 0, 0)
        })
        form.addView(scriptRow)

        // Jika flash_all.sh tidak ada di paket
        missingText = textLine(
            tr("Tidak ada script flash (flash_all.sh) di paket ini.",
                "No flash script (flash_all.sh) in this package."),
            12f,
            color = RomColor.WARN
        ).apply {
            setPadding(0, dp(10), 0, 0)
            visibility = View.GONE
        }
        form.addView(missingText)

        // Kartu pemeriksaan file: tampil setelah folder dipilih
        checkCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = romRowBg(20)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
            visibility = View.GONE
        }
        checkCard.addView(romCaption(tr("pemeriksaan file", "file check")))

        progressBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        progressHead = textLine("", 14f, medium = true, color = RomColor.TEXT)
        progressBox.addView(progressHead)
        progressFill = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(RomColor.ORANGE, RomColor.PEACH)
            ).apply { cornerRadius = dp(3).toFloat() }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0f)
        }
        progressRest = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 100f)
        }
        progressBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(RomColor.BORDER, 3, null)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(6)).apply {
                topMargin = dp(8)
            }
            addView(progressFill)
            addView(progressRest)
        }
        progressBox.addView(progressBar)
        progressDetail = textLine("", 12f, color = RomColor.MUTED, mono = true)
        progressDetail.setPadding(0, dp(6), 0, 0)
        progressBox.addView(progressDetail)
        checkCard.addView(progressBox)

        resultBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        checkCard.addView(resultBox)
        form.addView(checkCard)
        val formFrame = FrameLayout(this).apply { layoutParams = lp(top = 10, bottom = 0) }
        form.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        )
        formFrame.addView(form)
        formFrame.addView(romBeam(24))
        content.addView(formFrame)

        // Tombol JALANKAN: gradasi oranye dengan kilau putih yang berjalan, sama dengan CEK FASTBOOT di beranda
        runFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }

        // Isi tombol: gradasi oranye dengan kilau tipis di atas, dipotong bentuk pil
        val cta = FrameLayout(this).apply {
            background = LayerDrawable(arrayOf<Drawable>(
                GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(RomColor.ORANGE, RomColor.PEACH)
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
        runBtn = Button(this).apply {
            text = tr("JALANKAN", "RUN")
            setAllCaps(false)
            textSize = 16f
            typeface = Fonts.bold
            letterSpacing = 0.1f
            setTextColor(RomColor.INK)
            // Ikon chip di kiri tulisan, berjarak 10 dp. Ikonnya diturunkan 0,036 kali ukuran huruf
            // supaya pusatnya sama dengan tinggi huruf kapital
            setCompoundDrawablesRelativeWithIntrinsicBounds(
                RomChipDrawable(RomColor.INK, dp(16), textSize * 0.036f), null, null, null
            )
            compoundDrawablePadding = dp(10)
            // Efek tekan tetap ada, tanpa latar sendiri agar kilau dan gradasi terlihat
            background = RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), null, null)
            stateListAnimator = null
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { onRunRom() }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        cta.addView(runBtn)
        runFrame.addView(cta, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(52)))
        // Kilau berjalan setelah lebar tombol diketahui, sama seperti di beranda
        // Kilau putih: 3,2 detik per lewatan, kecepatannya tetap dari ujung ke ujung
        cta.post {
            animateByRealTime(sheen, 3200L) { p ->
                sheen.translationX = -dp(120).toFloat() + (cta.width + dp(120)).toFloat() * p
            }
        }
        content.addView(runFrame)
        setRunEnabled(false)

        setContentView(romPage(ScrollView(this).apply { addView(content) }))
    }
}

/**
 * Menggerakkan tampilan sesuai waktu nyata, sehingga geraknya rata dan tidak ikut skala animasi di pengaturan HP.
 * onFrame menerima posisi 0 sampai 1 dalam satu periode. Gerakan berhenti sendiri saat tampilan lepas dari layar.
 */
private fun animateByRealTime(view: View, periodMs: Long, onFrame: (Float) -> Unit) {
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

/**
 * Ikon chip untuk tombol JALANKAN: kotak dengan kaki di empat sisi dan panah turun di tengah.
 * Digambar dalam kotak 24 satuan (sama seperti ikon yang sudah disetujui), lalu diperkecil ke sizePx.
 * Ikon digeser turun sejauh shiftPx supaya pusatnya sama dengan tinggi huruf kapital.
 */
private class RomChipDrawable(
    private val inkColor: Int,
    private val sizePx: Int,
    private val shiftPx: Float
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = inkColor
        style = Paint.Style.STROKE
        strokeWidth = 2.4f
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    /** Kaki-kaki chip, dalam satuan kotak 24. */
    private val legs = Path().apply {
        moveTo(9f, 2f); lineTo(9f, 6f)
        moveTo(15f, 2f); lineTo(15f, 6f)
        moveTo(9f, 18f); lineTo(9f, 22f)
        moveTo(15f, 18f); lineTo(15f, 22f)
        moveTo(2f, 9f); lineTo(6f, 9f)
        moveTo(2f, 15f); lineTo(6f, 15f)
        moveTo(18f, 9f); lineTo(22f, 9f)
        moveTo(18f, 15f); lineTo(22f, 15f)
    }

    /** Batang dan ujung panah ke bawah, dalam satuan kotak 24. */
    private val arrow = Path().apply {
        moveTo(12f, 9f); lineTo(12f, 14.5f)
        moveTo(9.5f, 12.5f); lineTo(12f, 15f); lineTo(14.5f, 12.5f)
    }

    // Tinggi ditambah dua kali geseran, supaya ikon bisa digeser tanpa mengubah tinggi tombol
    override fun getIntrinsicWidth(): Int = sizePx

    override fun getIntrinsicHeight(): Int = sizePx + Math.round(2f * shiftPx)

    override fun draw(canvas: Canvas) {
        val r = bounds
        val s = sizePx / 24f
        // Pusat ikon sama dengan pusat kotak, lalu digeser ke bawah
        val left = r.left + (r.width() - sizePx) / 2f
        val top = r.top + (r.height() - sizePx) / 2f + shiftPx
        canvas.save()
        canvas.translate(left, top)
        canvas.scale(s, s)
        canvas.drawRoundRect(6f, 6f, 18f, 18f, 2.5f, 2.5f, paint)
        canvas.drawPath(legs, paint)
        canvas.drawPath(arrow, paint)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Cahaya yang berjalan mengelilingi garis tepi kartu. Cahaya bergerak dengan jarak yang sama di setiap titik garis,
 * bukan dengan sudut, jadi kecepatannya tetap di lengkungan dan di sisi lurus. Bentuknya sama seperti sebelumnya:
 * ekor redup di belakang, kepala terang di depan, dan sinar luar yang kabur.
 */
private class RomBeamDrawable(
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
        // Sinar luar memakai alpha 140 (sekitar 0,55), sama seperti sebelumnya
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

/** Ikon yang digambar dari Path. Koordinat dibuat untuk kotak 24 x 24, lalu diskalakan ke ukuran view. */
class PathIcon(
    context: Context,
    private val iconColor: Int,
    private val strokeUnits: Float,
    private val build: (Float) -> Path
) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        val s = width / 24f
        paint.color = iconColor
        paint.strokeWidth = strokeUnits * s
        canvas.drawPath(build(s), paint)
    }
}

/** Roda gigi: lingkaran tengah, badan, dan 8 gerigi. */
private fun gearPath(s: Float): Path = Path().apply {
    addCircle(12f * s, 12f * s, 3f * s, Path.Direction.CW)
    addCircle(12f * s, 12f * s, 7.5f * s, Path.Direction.CW)
    for (i in 0 until 8) {
        val angle = Math.toRadians(i * 45.0)
        val c = cos(angle).toFloat()
        val n = sin(angle).toFloat()
        moveTo(12f * s + 7.5f * s * c, 12f * s + 7.5f * s * n)
        lineTo(12f * s + 10.5f * s * c, 12f * s + 10.5f * s * n)
    }
}

/** Segitiga peringatan dengan garis dan titik di dalamnya. */
private fun warnPath(s: Float): Path = Path().apply {
    moveTo(12f * s, 3f * s)
    lineTo(22f * s, 20f * s)
    lineTo(2f * s, 20f * s)
    close()
    moveTo(12f * s, 9f * s)
    lineTo(12f * s, 13.5f * s)
    addCircle(12f * s, 16.8f * s, 1.3f * s, Path.Direction.CW)
}

/** Tanda panah: kiri untuk Kembali, kanan untuk PILIH FOLDER. */
private fun chevronPath(s: Float, left: Boolean): Path = Path().apply {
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

/** Tanda centang untuk hasil yang cocok. */
private fun checkPath(s: Float): Path = Path().apply {
    moveTo(5f * s, 12.5f * s)
    lineTo(9.5f * s, 17f * s)
    lineTo(19f * s, 7.5f * s)
}

/** Ikon folder dengan tab di kiri atas. */
private fun folderPath(s: Float): Path = Path().apply {
    moveTo(3f * s, 7f * s)
    quadTo(3f * s, 5f * s, 5f * s, 5f * s)
    lineTo(9f * s, 5f * s)
    lineTo(11f * s, 7f * s)
    lineTo(19f * s, 7f * s)
    quadTo(21f * s, 7f * s, 21f * s, 9f * s)
    lineTo(21f * s, 16f * s)
    quadTo(21f * s, 18f * s, 19f * s, 18f * s)
    lineTo(5f * s, 18f * s)
    quadTo(3f * s, 18f * s, 3f * s, 16f * s)
    close()
}

/** Saklar Mode uji yang digambar sendiri: jalur pill, bulatan selalu bulat sempurna. */
class NeonToggle(context: Context) : View(context) {

    var isChecked: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    private val density = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2f * density
    }

    init {
        isClickable = true
        setOnClickListener { isChecked = !isChecked }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension((52 * density).toInt(), (28 * density).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = h / 2f
        val cy = h / 2f
        val pad = 3f * density
        val knobR = r - pad
        val gradient = intArrayOf(RomColor.ORANGE, RomColor.PEACH)

        paint.shader = LinearGradient(0f, 0f, w, 0f, gradient, null, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(0f, 0f, w, h, r, r, paint)
        paint.shader = null

        if (isChecked) {
            paint.color = Color.WHITE
            val cx = w - pad - knobR
            canvas.drawCircle(cx, cy, knobR, paint)
            checkPaint.color = pal().onAccent
            val check = Path().apply {
                moveTo(cx - knobR * 0.35f, cy)
                lineTo(cx - knobR * 0.05f, cy + knobR * 0.3f)
                lineTo(cx + knobR * 0.4f, cy - knobR * 0.35f)
            }
            canvas.drawPath(check, checkPaint)
        } else {
            val ring = 1.5f * density
            paint.color = pal().card
            canvas.drawRoundRect(ring, ring, w - ring, h - ring, r - ring, r - ring, paint)
            paint.color = pal().muted
            canvas.drawCircle(pad + knobR, cy, knobR, paint)
        }
    }
}
