package com.skypin.flasher

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.MetricAffectingSpan
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.IOException

/** Tinggi kotak log, sama dengan FLASH FASTBOOT ROM. */
private const val IMG_LOG_HEIGHT_DP = 188

/**
 * Halaman FLASH FILE IMG: pilih file, tulis ke partisi, lalu tampil hasil dengan tombol flash file lain dan reboot.
 * Nama tanpa akhiran (contoh: boot) ditulis ke slot aktif jika partisinya punya slot.
 * Nama dengan akhiran _a atau _b ditulis ke slot itu. Partisi atau perangkat tanpa slot memakai nama apa adanya.
 */
class FlashImgActivity : FlasherBase() {

    @Volatile private var imgUri: Uri? = null
    @Volatile private var imgName = ""
    @Volatile private var imgSize = 0L

    private lateinit var partitionInput: EditText
    private lateinit var imgInfo: TextView
    private lateinit var formPanel: LinearLayout
    private lateinit var resultPanel: LinearLayout
    private lateinit var resultPart: TextView
    private lateinit var resultSlot: TextView
    private lateinit var resultFile: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Bar status dibuat transparan dan halaman digambar sampai ke atas layar, sama seperti FLASH FASTBOOT ROM
        window.statusBarColor = Color.TRANSPARENT
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        buildUi()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK_IMG || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        loadImage(uri)
    }

    private fun loadImage(uri: Uri) {
        runTask(tr("Baca file .img", "Read .img file")) {
            val (name, size) = queryNameSize(uri)
            val magic = readMagic(uri)
            imgUri = uri
            imgName = name
            imgSize = size
            runOnUiThread { imgInfo.text = "$name\n${human(size)} · $magic" }
            log(tr("File dipilih: $name (${human(size)}), format: $magic", "File chosen: $name (${human(size)}), format: $magic"))
        }
    }

    private fun onFlash() {
        val uri = imgUri
        val base = partitionInput.text.toString().trim()
        val t = requireTarget() ?: return
        if (uri == null) {
            alert(tr("Pilih file .img dulu.", "Choose an .img file first."))
            return
        }
        if (!Regex("[a-z0-9_]+").matches(base)) {
            alert(
                tr("Nama partisi tidak valid. Pakai huruf kecil, angka, atau garis bawah, contoh: boot",
                    "The invalid partition name. Use lowercase letters, numbers, or underscore, example: boot")
            )
            return
        }
        if (imgSize <= 0L) {
            alert(tr("Ukuran file tidak terbaca. Pilih ulang file .img.", "The file size could not be read. Choose the .img file again."))
            return
        }
        showFlashConfirm(imgName, base, t.product) {
            runTask(tr("Flash img", "Flash img")) { flashToPartition(uri, base, t) }
        }
    }

    /**
     * Popup konfirmasi sebelum flash, sesuai mockup yang sudah disetujui. YA menutup popup lalu menjalankan [onYes].
     * BATAL, sentuh di luar popup, atau tombol Kembali hanya menutup popup.
     */
    private fun showFlashConfirm(imgName: String, base: String, product: String, onYes: () -> Unit) {
        val dialog = Dialog(this)
        // Lebar kartu 342 dp seperti mockup, tetapi tetap muat di layar yang lebih sempit
        val screenW = resources.displayMetrics.widthPixels
        val cardW = minOf(dp(342), screenW - dp(48))
        // Ruang kosong 40 dp di sekeliling kartu di dalam jendela, supaya bayangan dan cahaya di tepi kartu tidak terpotong
        val pad = dp(40)
        val windowW = minOf(cardW + pad * 2, screenW)

        // Judul: nama file, nama partisi, dan codename hp memakai huruf mono oranye muda
        val headline = TextView(this).apply {
            text = SpannableStringBuilder().apply {
                append("Flash ")
                append(monoSpan(imgName, 15))
                append(tr(" ke partisi ", " to partition "))
                append(monoSpan(base, 15))
                append(tr(" di hp ", " on device "))
                append(monoSpan(product, 15))
                append("?")
            }
            setTextColor(ImgColor.TEXT)
            textSize = 17f
            typeface = Fonts.semibold
            setLineSpacing(dp(3).toFloat(), 1f)
        }

        // Baris slot. Kalau nama partisi berakhiran _a atau _b, file ditulis tepat ke nama itu, jadi kalimatnya berbeda.
        val hasSlotSuffix = base.endsWith("_a") || base.endsWith("_b")
        val slotLine = TextView(this).apply {
            text = if (hasSlotSuffix) {
                tr(
                    "Nama ini sudah menyebut slotnya, jadi file ditulis ke slot yang anda ketik, bukan ke slot yang sedang dipakai hp.",
                    "The name already includes the slot, so the file is written to the slot you typed, not to the slot the phone is using."
                )
            } else {
                // Contoh nama partisi slot ditulis dengan huruf mono oranye muda
                SpannableStringBuilder().apply {
                    append(tr(
                        "Kalau partisi ini punya slot A dan B, file hanya ditulis ke slot yang sedang dipakai hp (contoh: ",
                        "If this partition has slots A and B, the file is written only to the slot the phone is using (example: "
                    ))
                    append(monoSpan("boot_a", 12))
                    append(tr(
                        " kalau slot A yang dipakai). Kalau tidak punya slot, file ditulis langsung ke partisi ini.",
                        " if slot A is in use). If it has no slots, the file is written directly to this partition."
                    ))
                }
            }
            setTextColor(ImgColor.SEC)
            textSize = 13f
            typeface = Fonts.medium
            setLineSpacing(dp(1).toFloat(), 1f)
        }

        // Kotak peringatan: latar oranye tipis, ikon info, dan isi peringatan
        val warnText = TextView(this).apply {
            text = tr(
                "Isi partisi tujuan akan diganti dengan file ini. Aplikasi tidak memeriksa apakah file ini cocok untuk hp ini, " +
                    "jadi pastikan filenya benar sebelum lanjut. Kalau file salah, hp bisa gagal menyala, dan aplikasi tidak bisa mengembalikannya.",
                "The target partition will be replaced with this file. The app does not check whether this file matches this phone, " +
                    "so make sure the file is correct before continuing. If the file is wrong, the phone may fail to boot, and the app cannot restore it."
            )
            setTextColor(ImgColor.SEC)
            textSize = 13f
            typeface = Fonts.medium
            setLineSpacing(dp(1).toFloat(), 1f)
        }
        val warnBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.argb(26, 255, 105, 0))
                setStroke(dp(1), Color.argb(82, 255, 179, 107))
            }
            addView(
                PathIcon(this@FlashImgActivity, ImgColor.PEACH, 2.2f) { infoIconPath(it) },
                LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                    topMargin = dp(2)
                    marginEnd = dp(10)
                }
            )
            addView(warnText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }

        // Tombol: BATAL 1 bagian dan YA 1,25 bagian, dengan jarak 10 dp, sama seperti mockup
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(
                popupCancelButton(tr("BATAL", "CANCEL")) { dialog.dismiss() },
                LinearLayout.LayoutParams(0, dp(52), 1f)
            )
            addView(
                popupYesButton(tr("YA", "YES")) {
                    dialog.dismiss()
                    onYes()
                },
                LinearLayout.LayoutParams(0, dp(52), 1.25f).apply { marginStart = dp(10) }
            )
        }

        // Ikon segitiga peringatan di kotak oranye 40 dp
        val iconTile = FrameLayout(this).apply {
            background = romOrangeTile(14)
            addView(
                PathIcon(this@FlashImgActivity, ImgColor.INK, 2.2f) { warnIconPath(it) },
                FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER)
            )
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // 2 dp garis tepi ditambah 22 dp ruang isi, sama seperti mockup
            setPadding(dp(24), dp(24), dp(24), dp(24))
            addView(iconTile, LinearLayout.LayoutParams(dp(40), dp(40)))
            addView(
                headline,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(14) }
            )
            addView(
                slotLine,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(10) }
            )
            addView(
                warnBox,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(16) }
            )
            addView(
                buttons,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(20) }
            )
        }

        // Kartu dengan garis pinggir gradasi. Bayangan jatuh seperti mockup: 24 dp ke bawah, hitam 55 %
        val card = FrameLayout(this).apply {
            background = romCard(24, ring = true)
            elevation = dp(20).toFloat()
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(24).toFloat())
                }
            }
            if (Build.VERSION.SDK_INT >= 28) {
                outlineAmbientShadowColor = Color.argb(140, 0, 0, 0)
                outlineSpotShadowColor = Color.argb(140, 0, 0, 0)
            }
            addView(
                content,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)
            )
        }
        // Garis berjalan di tepi kartu, sama seperti kartu form. Cahaya luarnya tidak lagi terpotong karena ada ruang kosong.
        val cardWrap = FrameLayout(this).apply {
            clipChildren = false
            addView(
                card,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)
            )
            addView(romBeam(24))
        }
        val frame = FrameLayout(this).apply {
            clipChildren = false
            setPadding(pad, pad, pad, pad)
            addView(cardWrap, FrameLayout.LayoutParams(cardW, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }

        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(frame)
        dialog.window?.apply {
            // Latar jendela dibuat transparan supaya hanya kartu yang terlihat. Layar di belakang digelapkan 72%.
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.72f)
            setLayout(windowW, WindowManager.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
    }

    /** Teks JetBrains Mono oranye muda dengan ukuran [sizeSp], untuk nama file, partisi, dan codename di popup. */
    private fun monoSpan(s: String, sizeSp: Int): CharSequence = SpannableStringBuilder(s).apply {
        setSpan(ForegroundColorSpan(ImgColor.PEACH), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(FontSpan(Fonts.mono), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(AbsoluteSizeSpan(sizeSp, true), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** Tombol BATAL di popup: gelap dengan garis pinggir peach, sama seperti mockup. */
    private fun popupCancelButton(label: String, onClick: () -> Unit): TextView =
        textLine(label, 15f, color = ImgColor.TEXT).apply {
            typeface = Fonts.bold
            letterSpacing = 0.107f
            gravity = Gravity.CENTER
            background = RippleDrawable(
                ColorStateList.valueOf(Color.argb(60, 255, 255, 255)),
                romRowBg(26, ImgColor.RING_BORDER),
                null
            )
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    /** Tombol YA di popup: gradasi oranye dengan kilau putih di atas, tanpa animasi, sama seperti mockup. */
    private fun popupYesButton(label: String, onClick: () -> Unit): FrameLayout {
        val face = FrameLayout(this).apply {
            background = LayerDrawable(arrayOf<Drawable>(
                GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(ImgColor.ORANGE, ImgColor.PEACH)
                ).apply { cornerRadius = dp(26).toFloat() },
                GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Color.parseColor("#47FFFFFF"), Color.parseColor("#00FFFFFF"))
                ).apply { cornerRadius = dp(26).toFloat() }
            ))
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
        }
        face.addView(
            textLine(label, 15f, color = ImgColor.INK).apply {
                typeface = Fonts.bold
                letterSpacing = 0.107f
                gravity = Gravity.CENTER
                background = RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), null, null)
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
            },
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        return face
    }

    /** Partisi dianggap ada jika perangkat bisa menyebutkan ukurannya. */
    private fun partitionExists(fb: Fastboot, name: String): Boolean =
        parseHex(fb.getvar("partition-size:$name")) != null

    /**
     * Menentukan nama partisi tujuan.
     * 1. Nama dengan akhiran _a atau _b dipakai apa adanya.
     * 2. Partisi yang punya slot ditulis ke slot aktif [cur].
     * 3. Partisi tanpa slot, atau perangkat tanpa slot, memakai nama apa adanya.
     */
    private fun resolvePartition(fb: Fastboot, base: String, cur: String): String {
        if (base.endsWith("_a") || base.endsWith("_b")) return base
        val hasCur = cur == "a" || cur == "b"
        val hasSlot = fb.getvar("has-slot:$base")?.trim()?.lowercase()
        if (hasSlot == "yes") {
            if (hasCur) return "${base}_$cur"
            throw FastbootException(
                tr("Slot aktif tidak terbaca dari perangkat. Flash dibatalkan.",
                    "Active slot could not be read from the device. Flash cancelled.")
            )
        }
        if (hasSlot == "no") {
            log(tr("Partisi $base tidak punya slot, nama dipakai apa adanya",
                "Partition $base has no slot, name used as is"))
            return base
        }
        // Perangkat tidak menjawab has-slot: periksa langsung partisi mana yang ada
        if (hasCur && partitionExists(fb, "${base}_$cur")) return "${base}_$cur"
        if (partitionExists(fb, base)) {
            log(tr("Partisi $base tidak punya slot, nama dipakai apa adanya",
                "Partition $base has no slot, name used as is"))
            return base
        }
        // Pemeriksaan tidak memberi jawaban: slot aktif jika terbaca, kalau tidak nama apa adanya
        if (hasCur) return "${base}_$cur"
        log(tr("Perangkat tidak punya slot A/B, nama partisi dipakai apa adanya",
            "Device has no A/B slots, partition name used as is"))
        return base
    }

    private fun flashToPartition(uri: Uri, base: String, t: DeviceInfo) {
        val cr = contentResolver
        val size = imgSize
        val img = ImageSrc(size) {
            cr.openInputStream(uri) ?: throw IOException(tr("Tidak bisa membuka file", "Cannot open file"))
        }
        val (part, slot) = withFastboot { fb ->
            val now = readDevice(fb)
            ensureSameDevice(now, t)
            val cur = fb.getvar("current-slot")?.trim().orEmpty()
            val partName = resolvePartition(fb, base, cur)
            val map = SparseImage.scan(img)
            val outSize = map.totalBlks * map.blk
            val partSize = parseHex(fb.getvar("partition-size:$partName"))
            if (partSize == null) {
                log(tr("Ukuran partisi $partName tidak terbaca, pengecekan ukuran dilewati",
                    "Size of partition $partName could not be read, size check skipped"))
            } else if (outSize > partSize) {
                throw FastbootException(
                    tr("File (${human(outSize)}) lebih besar dari partisi $partName (${human(partSize)})",
                        "File (${human(outSize)}) is larger than partition $partName (${human(partSize)})")
                )
            } else {
                log(tr("Ukuran file ${human(outSize)} muat di partisi $partName (${human(partSize)})",
                    "The file size ${human(outSize)} fits in partition $partName (${human(partSize)})"))
            }
            log(tr("Tujuan: $partName (slot aktif: ${cur.ifEmpty { "tidak ada" }})",
                "Target: $partName (active slot: ${cur.ifEmpty { "none" }})"))
            flashImage(fb, img, partName, now.maxDownload, false) { m -> log(m) }
            log(tr("Selesai: $partName sudah ditulis.", "Done: $partName has been written."))
            Pair(partName, cur)
        }
        runOnUiThread { showResult(part, slot) }
    }

    /** Setelah flash selesai: form disembunyikan, hasil dan tombol lanjutan ditampilkan. Tanda Kembali tetap terlihat. */
    private fun showResult(part: String, slot: String) {
        resultPart.text = part
        resultSlot.text = slot.ifEmpty { "-" }
        resultFile.text = imgName
        formPanel.visibility = View.GONE
        resultPanel.visibility = View.VISIBLE
    }

    /** Flash file lain: kosongkan nama partisi dan file, lalu kembali ke form. */
    private fun resetForm() {
        partitionInput.setText("")
        imgUri = null
        imgName = ""
        imgSize = 0L
        imgInfo.text = tr("Belum ada file .img yang dipilih", "No .img file chosen yet")
        resultPanel.visibility = View.GONE
        formPanel.visibility = View.VISIBLE
    }

    private fun onReboot() {
        runTask(tr("Reboot perangkat", "Reboot device")) {
            withFastboot { fb -> fb.reboot() }
            log(tr("Perintah reboot dikirim.", "Command reboot sent."))
        }
    }

    /** Latar halaman: gradasi abu ke gelap, dengan cahaya oranye di kanan atas dan kiri bawah. */
    private fun romBackground(): LayerDrawable {
        val base = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(ImgColor.BG_TOP, ImgColor.BG_BOTTOM)
        )
        return LayerDrawable(arrayOf<Drawable>(
            base,
            radialGlow(ImgColor.GLOW_STRONG, 1f, 0f, 300, 0),
            radialGlow(ImgColor.GLOW_SOFT, 0f, 1f, 260, 0)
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
                    intArrayOf(ImgColor.ORANGE, ImgColor.PEACH_SOFT)
                ).apply { cornerRadius = dp(radiusDp).toFloat() }
            )
        }
        layers.add(GradientDrawable().apply {
            setColor(ImgColor.CARD)
            cornerRadius = dp(innerDp).toFloat()
        })
        layers.add(radialGlow(ImgColor.GLOW_CARD, 0f, 0f, 220, innerDp))
        val card = LayerDrawable(layers.toTypedArray())
        for (i in 1 until layers.size) card.setLayerInset(i, inset, inset, inset, inset)
        return card
    }

    /** Kotak oranye solid untuk ikon di dalam kartu dan popup. */
    private fun romOrangeTile(radiusDp: Int): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(ImgColor.ORANGE, ImgColor.PEACH)).apply {
            cornerRadius = dp(radiusDp).toFloat()
        }

    /** Baris kaca: gradasi abu tua dengan garis pinggir tipis. */
    private fun romRowBg(radiusDp: Int, stroke: Int = ImgColor.LINE_SOFT): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(ImgColor.SUB, ImgColor.SUB_END)).apply {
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
        setStroke(dp(1), ImgColor.CIRCLE_BORDER)
    }

    /** Tulisan bergradasi oranye ke [to]. Dipasang setelah teks diisi. */
    private fun romGradientText(view: TextView, to: Int = ImgColor.PEACH) {
        view.post {
            val width = view.paint.measureText(view.text.toString())
            view.paint.shader = LinearGradient(
                0f, 0f, width, 0f,
                intArrayOf(ImgColor.ORANGE, to), null, Shader.TileMode.CLAMP
            )
            view.invalidate()
        }
    }

    /** Keterangan kecil di dalam kartu, tebal 600. */
    private fun romCaption(s: String, color: Int = ImgColor.SEC): TextView =
        textLine(s, 12f, color = color).apply { typeface = Fonts.semibold }

    /** Baris catatan di dalam kartu: teks 12 sp abu-abu terang, tebal 500. */
    private fun romNoteLine(s: String): TextView = TextView(this).apply {
        text = romNoteSpan(s)
        textSize = 12f
        typeface = Fonts.medium
        setTextColor(ImgColor.SEC)
    }

    /** Nama partisi contoh dan akhiran _a atau _b di dalam catatan ditulis dengan JetBrains Mono berwarna oranye muda. */
    private fun romNoteSpan(s: String): CharSequence {
        val out = SpannableStringBuilder(s)
        for (name in listOf("vbmeta", "super", "boot_a", "boot_b", "_a", "_b")) {
            var at = s.indexOf(name)
            while (at >= 0) {
                val end = at + name.length
                // Akhiran _a atau _b yang masih disambung huruf, misalnya di init_boot, tidak ditandai
                val partOfName = name.startsWith("_") && end < s.length && s[end].isLetter()
                if (!partOfName) {
                    out.setSpan(ForegroundColorSpan(ImgColor.PEACH), at, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(FontSpan(Fonts.mono), at, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                at = s.indexOf(name, end)
            }
        }
        return out
    }

    /** Tombol Kembali: kapsul gelap berisi lingkaran kaca dengan tanda <, lalu tulisan Kembali. */
    private fun romBackButton(onClick: () -> Unit): LinearLayout {
        val circle = FrameLayout(this).apply {
            background = glassCircle()
            addView(
                PathIcon(this@FlashImgActivity, Color.WHITE, 2.4f) { chevronPath(it, left = true) },
                FrameLayout.LayoutParams(dp(12), dp(12), Gravity.CENTER)
            )
        }
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = romRowBg(12, ImgColor.BACK_BORDER)
            setPadding(dp(6), 0, dp(14), 0)
            addView(circle, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(8) })
            addView(textLine(tr("Kembali", "Back"), 14f, medium = true, color = ImgColor.TEXT))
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
        background = FlashBeamDrawable(dp(radiusDp - 1).toFloat(), dp(2).toFloat(), dp(3).toFloat(), dp(2).toFloat())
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
                intArrayOf(ImgColor.ORANGE, ImgColor.PEACH)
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
            setTextColor(ImgColor.PEACH)
            textSize = 13f
            typeface = Fonts.semibold
        }
        box.background = romCard(20, ring = true)
        box.setPadding(dp(14), dp(12), dp(14), dp(12))
        return box
    }

    /** Baris hasil: garis tipis di atas, label di kiri, dan nilai di kanan memakai Nunito. Mengembalikan TextView nilainya. */
    private fun resultKvRow(parent: LinearLayout, label: String): TextView {
        parent.addView(
            View(this).apply { setBackgroundColor(ImgColor.DIVIDER) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
        )
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(1), dp(4), dp(1), dp(4))
        }
        row.addView(textLine(label, 13f, color = ImgColor.SEC).apply {
            typeface = Fonts.medium
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val value = textLine("", 13f, color = ImgColor.TEXT)
        row.addView(value)
        parent.addView(row)
        return value
    }

    /** Tombol oranye dengan kilau putih yang berjalan, sama seperti tombol FLASH FILE. Jika [bolts], ada ikon kilat di kiri dan kanan tulisan, sama seperti JALANKAN. */
    private fun romOrangeButton(label: String, bolts: Boolean = false, onClick: () -> Unit): FrameLayout {
        val cta = FrameLayout(this).apply {
            background = LayerDrawable(arrayOf<Drawable>(
                GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(ImgColor.ORANGE, ImgColor.PEACH)
                ).apply { cornerRadius = dp(24).toFloat() },
                GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Color.parseColor("#47FFFFFF"), Color.parseColor("#00FFFFFF"))
                ).apply { cornerRadius = dp(24).toFloat() }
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
            background = RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), null, null)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            if (bolts) addView(
                ImgBoltView(this@FlashImgActivity, ImgColor.INK),
                LinearLayout.LayoutParams(dp(10), dp(12)).apply { marginEnd = dp(9) }
            )
            addView(textLine(label, 15f, color = ImgColor.INK).apply { typeface = Fonts.bold })
            if (bolts) addView(
                ImgBoltView(this@FlashImgActivity, ImgColor.INK),
                LinearLayout.LayoutParams(dp(10), dp(12)).apply { marginStart = dp(9) }
            )
        }
        cta.addView(labelRow)
        // Kilau berjalan setelah lebar tombol diketahui, sama seperti tombol FLASH FILE
        cta.post {
            animateByRealTime(sheen, 3200L) { pos ->
                sheen.translationX = -dp(120).toFloat() + (cta.width + dp(120)).toFloat() * pos
            }
        }
        return cta
    }

    /** Tombol gelap dengan garis pinggir peach, untuk aksi kedua di layar hasil. */
    private fun romGhostButton(label: String, onClick: () -> Unit): TextView =
        textLine(label, 15f, color = ImgColor.TEXT).apply {
            typeface = Fonts.bold
            gravity = Gravity.CENTER
            background = RippleDrawable(
                ColorStateList.valueOf(Color.argb(60, 255, 255, 255)),
                romRowBg(24, ImgColor.RING_BORDER),
                null
            )
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    /** Susunan layar: tombol Kembali, judul, form, tombol FLASH FILE, hasil, dan log. Gaya mengikuti FLASH FASTBOOT ROM. */
    private fun buildUi() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(8))
            clipChildren = false
        }

        // Baris atas: tombol Kembali di kiri, seperti FLASH FASTBOOT ROM
        val back = romBackButton { finish() }
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(back)
        }
        content.addView(topRow)

        // Judul bergradasi oranye, lalu nama perangkat di bawahnya
        val tgt = Session.target
        val titleBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        titleBlock.addView(textLine(tr("FLASH FILE IMG", "FLASH FILE IMG"), 22f, medium = true).apply {
            romGradientText(this)
        })
        titleBlock.addView(
            romCaption(
                if (tgt != null) "${marketName(tgt.product)} · ${tgt.product}"
                else tr("Target belum dicek", "Target not checked yet"),
                ImgColor.MUTED
            ).apply { setPadding(0, dp(8), 0, dp(2)) }
        )
        content.addView(titleBlock)

        // Form: kartu oranye-putih berisi nama partisi, pilihan cepat, dan baris PILIH FILE
        formPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        formPanel.layoutParams = lp(top = 10, bottom = 0)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = romCard(24, ring = true)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        card.addView(romCaption(tr("Nama partisi", "Partition name")).apply {
            setPadding(0, 0, 0, dp(4))
        })
        partitionInput = EditText(this).apply {
            hint = tr("contoh: boot, init_boot, vendor_boot, recovery", "example: boot, init_boot, vendor_boot, recovery")
            setHintTextColor(ImgColor.MUTED)
            setTextColor(ImgColor.TEXT)
            typeface = Fonts.regular
            textSize = 13f
            setSingleLine(true)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = romRowBg(14)
        }
        card.addView(partitionInput)

        // Pilihan cepat nama partisi, dua per baris
        for (rowNames in listOf("boot", "init_boot", "vendor_boot", "recovery").chunked(2)) {
            val chips = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(6), 0, 0)
            }
            for ((i, name) in rowNames.withIndex()) {
                val chip = textLine(name, 13f, medium = true, color = ImgColor.TEXT).apply {
                    gravity = Gravity.CENTER
                    background = romRowBg(14, ImgColor.RING_BORDER)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { partitionInput.setText(name) }
                }
                chip.layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                    marginStart = if (i > 0) dp(8) else 0
                }
                chips.addView(chip)
            }
            card.addView(chips)
        }

        // Catatan di atas PILIH FILE: cara isi nama partisi yang tidak ada di daftar, dan cara pilih slot A atau B
        val noteRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        noteRow.addView(
            PathIcon(this@FlashImgActivity, ImgColor.PEACH, 2.2f) { infoIconPath(it) },
            LinearLayout.LayoutParams(dp(14), dp(14)).apply {
                topMargin = dp(1)
                marginEnd = dp(10)
            }
        )
        val noteText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        noteText.addView(
            romNoteLine(
                tr(
                    "Untuk flash file yang tidak ada di sini, bisa langsung ketik di bagian nama partisi itu sesuai nama partisi yang ingin anda flash, misalnya vbmeta atau super, sesuaikan dengan nama partisi yang ingin anda flash.",
                    "For a file that is not listed here, type the partition name directly in the partition name field, for example vbmeta or super, according to the partition you want to flash."
                )
            ),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        noteText.addView(
            romNoteLine(
                tr(
                    "Dan jika ingin flash ke slot A atau B, bisa anda ketik setelah nama partisi, seperti boot_a atau boot_b. " +
                        "Jika tanpa akhiran _a atau _b, maka file di-flash ke slot aktif untuk partisi yang punya slot.",
                    "To flash to slot A or B, type it after the partition name, such as boot_a or boot_b. " +
                        "If the name has no _a or _b ending, the file is flashed to the active slot for partitions that have slots."
                )
            ),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
        )
        noteRow.addView(noteText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(
            noteRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        )

        // Baris PILIH FILE: ubin oranye dengan ikon file, keterangan file, dan panah lingkaran kaca
        val pickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = romRowBg(20)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            isClickable = true
            isFocusable = true
            setOnClickListener { pickFile(REQ_PICK_IMG) }
        }
        val fileTile = FrameLayout(this).apply {
            background = romOrangeTile(14)
            addView(
                PathIcon(this@FlashImgActivity, ImgColor.INK, 2f) { fileIconPath(it) },
                FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
            )
        }
        pickRow.addView(fileTile, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(12) })
        val pickText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        pickText.addView(textLine(tr("PILIH FILE", "CHOOSE FILE"), 15f, medium = true, color = ImgColor.TEXT))
        imgInfo = textLine(
            tr("Belum ada file .img yang dipilih", "No .img file chosen yet"),
            12f,
            color = ImgColor.MUTED,
            mono = true
        ).apply { setPadding(0, dp(2), 0, 0) }
        pickText.addView(imgInfo)
        pickRow.addView(pickText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val arrow = FrameLayout(this).apply {
            background = glassCircle()
            addView(
                PathIcon(this@FlashImgActivity, ImgColor.PEACH, 2.4f) { chevronPath(it, left = false) },
                FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER)
            )
        }
        pickRow.addView(arrow, LinearLayout.LayoutParams(dp(30), dp(30)))
        card.addView(
            pickRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        )

        // Kartu dengan garis berjalan di tepinya, sama seperti kartu form di FLASH FASTBOOT ROM
        val formFrame = FrameLayout(this).apply {
            clipChildren = false
            addView(
                card,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)
            )
            addView(romBeam(24))
        }
        formPanel.addView(
            formFrame,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        // Tombol JALANKAN: gradasi oranye dengan kilau putih yang berjalan, sama dengan JALANKAN di ADB SIDELOAD
        val flashFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        val cta = FrameLayout(this).apply {
            background = LayerDrawable(arrayOf<Drawable>(
                GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(ImgColor.ORANGE, ImgColor.PEACH)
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
        val flashRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            // Efek tekan tetap ada, tanpa latar sendiri agar kilau dan gradasi terlihat
            background = RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), null, null)
            isClickable = true
            isFocusable = true
            setOnClickListener { onFlash() }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        // Isi tombol: ikon kilat di kiri dan kanan tulisan JALANKAN, sama seperti JALANKAN di ADB SIDELOAD
        flashRow.addView(
            ImgBoltView(this@FlashImgActivity, ImgColor.INK),
            LinearLayout.LayoutParams(dp(10), dp(12)).apply { marginEnd = dp(9) }
        )
        flashRow.addView(textLine(tr("JALANKAN", "RUN"), 16f, color = ImgColor.INK).apply {
            typeface = Fonts.bold
            letterSpacing = 0.1f
        })
        flashRow.addView(
            ImgBoltView(this@FlashImgActivity, ImgColor.INK),
            LinearLayout.LayoutParams(dp(10), dp(12)).apply { marginStart = dp(9) }
        )
        cta.addView(flashRow)
        flashFrame.addView(cta, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(52)))
        // Kilau berjalan setelah lebar tombol diketahui, sama seperti di beranda
        cta.post {
            animateByRealTime(sheen, 3200L) { pos ->
                sheen.translationX = -dp(120).toFloat() + (cta.width + dp(120)).toFloat() * pos
            }
        }
        formPanel.addView(flashFrame)
        content.addView(formPanel)

        // Hasil flash: kartu dengan garis berjalan, lalu dua tombol di bawah kartu. Tampil setelah flash selesai.
        resultPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val resultCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = romCard(22, ring = true)
            setPadding(dp(15), dp(14), dp(15), dp(13))
        }
        val resultTitle = textLine(tr("Flash Berhasil", "Flash Successful"), 16f).apply { typeface = Fonts.bold }
        romGradientText(resultTitle)
        val resultDot = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(ImgColor.ORANGE, ImgColor.PEACH)
            ).apply { shape = GradientDrawable.OVAL }
        }
        val resultHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(1))
            addView(resultDot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) })
            addView(resultTitle)
        }
        resultCard.addView(resultHead)
        resultPart = resultKvRow(resultCard, tr("Partisi", "Partition"))
        resultSlot = resultKvRow(resultCard, tr("Slot aktif", "Active slot"))
        resultFile = resultKvRow(resultCard, tr("File", "File"))
        val resultFrame = FrameLayout(this).apply {
            clipChildren = false
            addView(
                resultCard,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)
            )
            addView(romBeam(22))
        }
        // Kartu hasil turun 10 dp, sama dengan jarak kartu form di layar awal. Tombol di bawahnya ikut turun.
        resultPanel.addView(resultFrame, lp(top = 10))
        resultPanel.addView(
            romOrangeButton(tr("FLASH FILE LAIN", "FLASH ANOTHER FILE"), bolts = true) { resetForm() },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(12) }
        )
        resultPanel.addView(
            romGhostButton(tr("REBOOT PERANGKAT", "REBOOT DEVICE")) { onReboot() },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(8) }
        )
        content.addView(
            resultPanel,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        // Halaman: isi di atas, lalu kotak log dengan tinggi tetap seperti FLASH FASTBOOT ROM
        val scroll = ScrollView(this).apply { addView(content) }
        val logFrame = FrameLayout(this).apply {
            addView(
                romLogBox(),
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            )
            addView(romBeam(20))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = romBackground()
            // Latar ikut masuk ke area bar status HP, isi tetap di bawahnya
            setOnApplyWindowInsetsListener { v, insets ->
                v.setPadding(0, insets.systemWindowInsetTop, 0, 0)
                insets
            }
        }
        root.addView(
            scroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        root.addView(
            logFrame,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(IMG_LOG_HEIGHT_DP)).apply {
                topMargin = dp(8)
                marginStart = dp(16)
                marginEnd = dp(16)
                bottomMargin = dp(16)
            }
        )
        setContentView(root)
    }

    /** Ikon file: dokumen dengan sudut terlipat, digambar dalam kotak 24 satuan. */
    private fun fileIconPath(s: Float): Path = Path().apply {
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
}

/** Warna halaman FLASH FILE IMG. Salinan dari RomColor di FlashRomActivity, nilainya sama. */
private object ImgColor {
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
 * Cahaya yang berjalan mengelilingi garis tepi kartu. Cahaya bergerak dengan jarak yang sama di setiap titik garis,
 * bukan dengan sudut, jadi kecepatannya tetap di lengkungan dan di sisi lurus. Bentuknya sama seperti sebelumnya:
 * ekor redup di belakang, kepala terang di depan, dan sinar luar yang kabur.
 */
private class FlashBeamDrawable(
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

/**
 * Ikon kilat garis tipis untuk tombol JALANKAN, sama dengan AdbBoltView di ADB SIDELOAD.
 * Kotaknya 10 x 12 dp dengan gambar di tengah: tinggi tinta 11,5 dp (sama dengan tinggi huruf), garis 1,0 dp,
 * dan naik 0,75 dp supaya sejajar dengan huruf.
 */
private class ImgBoltView(context: Context, private val ink: Int) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        color = ink
    }
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val garis = 1.0f * d                      // tebal garis dalam px
        val skala = (11.5f * d - garis) / 20f    // px untuk setiap satuan gambar; kilat setinggi 20 satuan
        val cx = width / 2f
        val cy = height / 2f - 0.75f * d         // pusat gambar, naik 0,75 dp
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

/** Ikon info: lingkaran dengan garis dan titik di dalamnya, digambar dalam kotak 24 satuan. */
private fun infoIconPath(s: Float): Path = Path().apply {
    addCircle(12f * s, 12f * s, 9.5f * s, Path.Direction.CW)
    moveTo(12f * s, 11f * s)
    lineTo(12f * s, 16.5f * s)
    moveTo(12f * s, 7.6f * s)
    lineTo(12f * s, 7.61f * s)
}

/** Segitiga peringatan dengan sudut membulat, garis tanda seru, dan titik. Digambar dalam kotak 24 satuan, sama seperti mockup. */
private fun warnIconPath(s: Float): Path = Path().apply {
    moveTo(10.3f * s, 4.2f * s)
    lineTo(2.6f * s, 17.5f * s)
    quadTo(0.86f * s, 20.5f * s, 4.3f * s, 20.5f * s)
    lineTo(19.7f * s, 20.5f * s)
    quadTo(23.14f * s, 20.5f * s, 21.4f * s, 17.5f * s)
    lineTo(13.7f * s, 4.2f * s)
    quadTo(12f * s, 1.26f * s, 10.3f * s, 4.2f * s)
    close()
    moveTo(12f * s, 9.5f * s)
    lineTo(12f * s, 13.7f * s)
    moveTo(12f * s, 17.2f * s)
    lineTo(12.01f * s, 17.2f * s)
}

/** Mengganti font satu bagian teks. Ukuran dan warnanya tetap. */
private class FontSpan(private val face: Typeface) : MetricAffectingSpan() {
    override fun updateDrawState(tp: TextPaint) {
        tp.typeface = face
    }

    override fun updateMeasureState(tp: TextPaint) {
        tp.typeface = face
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
