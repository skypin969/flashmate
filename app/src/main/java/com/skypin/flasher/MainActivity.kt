package com.skypin.flasher

import android.animation.Animator
import android.animation.ValueAnimator
import android.content.ActivityNotFoundException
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
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

// Warna beranda (Konsep 5): oranye dominan, putih untuk bagian kecil. Peringatan tetap kuning.
private val HOME_ORANGE: Int = Color.parseColor("#FF6900")
private val HOME_PEACH: Int = Color.parseColor("#FFB36B")
private val HOME_INK: Int = Color.parseColor("#0A0F1A")
private val HOME_WARN: Int = Color.parseColor("#F5CD7A")
private val HOME_GLOW: Int = Color.argb(153, 255, 105, 0)

/** Beranda: setelan bahasa, data perangkat, CEK FASTBOOT, menu flash, ADB sideload, dan kontak. */
class MainActivity : FlasherBase() {

    private lateinit var statusBadge: TextView
    private lateinit var statusDot: GradientDrawable
    private lateinit var infoName: TextView
    private lateinit var infoCodename: TextView
    private lateinit var infoSerial: TextView
    private lateinit var infoUnlock: TextView
    private lateinit var lockNote: TextView
    /** Kartu perangkat dan baris kodenya, dipakai saat animasi kartu. */
    private lateinit var card: LinearLayout
    private lateinit var codeRow: LinearLayout
    private lateinit var codeBar: AccentBar
    /** Keadaan kartu yang sudah tampil: null = belum pernah, true = ada perangkat, false = belum ada. */
    private var cardHasDevice: Boolean? = null
    /** Benar selama tulisan nama sedang meluncur, supaya posisinya tidak ditimpa saat tata letak ulang. */
    private var nameMoving = false

    /** Animasi yang berjalan terus. Semuanya dihentikan saat layar ditutup. */
    private val homeAnimators = ArrayList<Animator>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Latar beranda digambar sampai ke belakang bar status dan bar navigasi, dan keduanya dibuat transparan,
        // supaya warna atas dan bawah layar menyatu dengan area kamera dan tepi bawah layar.
        // Ini dipasang setelah super.onCreate, karena FlasherBase mengisi warna bar dengan warna standar.
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        if (Build.VERSION.SDK_INT >= 29) {
            // Tanpa ini, Android menambahkan lapisan gelap di atas bar yang transparan
            window.setStatusBarContrastEnforced(false)
            window.setNavigationBarContrastEnforced(false)
        }
        buildUi()
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        for (a in homeAnimators) a.cancel()
        homeAnimators.clear()
        super.onDestroy()
    }

    private fun refresh() {
        val t = Session.target
        val ok = t != null
        statusBadge.text = if (ok) tr("Selesai", "Done") else tr("Belum Dicek", "Not Checked")
        statusBadge.setTextColor(if (ok) HOME_PEACH else Color.WHITE)
        statusBadge.background = rounded(if (ok) Color.argb(56, 255, 105, 0) else Color.argb(41, 160, 167, 181), 999, null)
        statusDot.setColor(if (ok) HOME_PEACH else Color.parseColor("#A0A7B5"))
        infoName.text = if (t != null) marketName(t.product) else tr("Belum Dicek", "Not Checked")
        applyOrangeText(infoName)
        // Huruf pertama nama dibuat lurus dengan garis oranye di kirinya.
        infoName.translationX = -inkLeftPx(infoName.paint, infoName.text.toString())
        infoCodename.text = if (t != null) t.product else "-"
        infoSerial.text = t?.serial ?: ""
        infoUnlock.text = unlockText()
        // Menu selalu bisa dibuka. Catatan ini hanya pengingat sampai perangkat dicek.
        lockNote.visibility = if (ok) View.GONE else View.VISIBLE
        applyCardState(ok)
    }

    /**
     * Keadaan kartu saat ada atau belum ada perangkat. Belum ada perangkat: nama berada di tengah kartu, dan garis serta kode disembunyikan.
     * Perangkat terdeteksi: nama meluncur ke atas, dan garis serta kode muncul pelan. Saat perangkat hilang, kebalikannya.
     */
    private fun applyCardState(hasDevice: Boolean) {
        val previous = cardHasDevice
        cardHasDevice = hasDevice
        codeRow.importantForAccessibility = if (hasDevice) {
            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        } else {
            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        // Tampilan pertama, atau kartu belum diukur: langsung dipasang tanpa animasi. Posisi nama dipasang saat kartu selesai diukur.
        if (previous == null || card.height == 0) {
            codeRow.alpha = if (hasDevice) 1f else 0f
            return
        }
        if (previous == hasDevice) return
        nameMoving = true
        infoName.animate()
            .translationY(nameShiftFor(hasDevice))
            .setDuration(500L)
            .setInterpolator(PathInterpolator(0.22f, 0.8f, 0.25f, 1f))
            .withEndAction { nameMoving = false }
            .start()
        codeRow.animate()
            .alpha(if (hasDevice) 1f else 0f)
            .setDuration(500L)
            .setInterpolator(AccelerateDecelerateInterpolator())
            .start()
    }

    /**
     * Posisi vertikal tulisan nama (translationY). Saat belum ada perangkat, tinggi hurufnya, dari garis dasar sampai atas huruf l,
     * diletakkan di tengah kartu. Saat ada perangkat, nama kembali ke posisi semula.
     */
    private fun nameShiftFor(hasDevice: Boolean): Float {
        if (hasDevice) return 0f
        val baseline = (infoName.top + infoName.baseline).toFloat()
        val letterHeight = LogoMarkView.letterTopPx(infoName.paint)
        return card.height / 2f + letterHeight / 2f - baseline
    }

    /** Garis oranye: atasnya sejajar dengan atas huruf l pada codename, bawahnya sejajar dengan garis dasar serial. */
    private fun alignAccentBar() {
        val top = infoCodename.baseline - LogoMarkView.letterTopPx(infoCodename.paint)
        val bottom = (infoSerial.top + infoSerial.baseline).toFloat()
        codeBar.setSpan(top, bottom)
    }

    private fun unlockText(): String = when {
        Session.target == null -> tr("Belum Dicek", "Not Checked")
        Session.unlocked == "yes" -> tr("Terbuka", "Unlocked")
        Session.unlocked == "no" -> tr("Terkunci", "Locked")
        Session.unlocked == "unknown" -> tr("Tidak terbaca", "Not readable")
        else -> Session.unlocked
    }

    private fun onCheckTarget() {
        runTask(tr("CEK FASTBOOT", "CHECK FASTBOOT")) {
            val (d, unlocked) = withFastboot(retryOnPermission = { onCheckTarget() }) { fb -> Pair(readDevice(fb), fb.getvar("unlocked")) }
            if (d.product.isBlank() || d.serial.isBlank()) {
                Session.target = null
                throw FastbootException(
                    tr("Codename atau serial tidak terbaca. Semua flash diblokir.",
                        "Codename or serial could not be read. All flashing is blocked.")
                )
            }
            Session.target = d
            Session.unlocked = when {
                unlocked == null -> "unknown"
                unlocked.trim().equals("yes", ignoreCase = true) -> "yes"
                unlocked.trim().equals("no", ignoreCase = true) -> "no"
                else -> unlocked.trim()
            }
            log("Codename: ${d.product}, serial: ${d.serial}")
            runOnUiThread { refresh() }
        }
    }

    /** Popup izin USB tidak muncul saat kabel OTG tersambung. Popup muncul setelah CEK FASTBOOT ditekan, lalu CEK jalan sendiri setelah Oke. */
    override val autoCheckOnAttach: Boolean get() = false

    /** Menu bisa dibuka tanpa CEK FASTBOOT. Tombol flash di halaman itu yang mewajibkan perangkat sudah dicek. */
    private fun openScreen(target: Class<*>) {
        startActivity(Intent(this, target))
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, tr("Tidak ada aplikasi untuk membuka link ini.", "No app can open this link."), Toast.LENGTH_LONG).show()
        }
    }

    private fun busyToast() {
        Toast.makeText(this, tr("Tunggu proses berjalan selesai dulu.", "Wait for the running task to finish."), Toast.LENGTH_SHORT).show()
    }

    private fun changeLang(code: String) {
        if (busy) {
            busyToast()
            return
        }
        Session.lang = code
        Session.save(this)
        recreate()
    }

    /** Pilihan bahasa ID | EN. Yang aktif berwarna oranye dengan cahaya tipis. */
    private fun langSwitch(): LinearLayout {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(Color.argb(20, 255, 255, 255), 999, Color.argb(46, 255, 255, 255))
            setPadding(dp(3), dp(3), dp(3), dp(3))
            elevation = dp(6).toFloat()
        }
        for ((index, code) in listOf("id", "en").withIndex()) {
            val on = Session.lang == code
            val seg = textLine(
                code.uppercase(), 13f,
                color = if (on) HOME_INK else Color.argb(219, 255, 255, 255)
            ).apply {
                typeface = Fonts.bold
                letterSpacing = 0.08f
                gravity = Gravity.CENTER
                minimumWidth = dp(44)
                setPadding(dp(12), 0, dp(12), 0)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)).apply {
                    if (index > 0) marginStart = dp(3)
                }
                background = if (on) {
                    GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(HOME_ORANGE, HOME_PEACH)).apply {
                        cornerRadius = dp(999).toFloat()
                    }
                } else {
                    null
                }
                if (on) {
                    elevation = dp(4).toFloat()
                    if (Build.VERSION.SDK_INT >= 28) {
                        outlineAmbientShadowColor = HOME_GLOW
                        outlineSpotShadowColor = HOME_GLOW
                    }
                }
                setOnClickListener { changeLang(code) }
            }
            wrap.addView(seg)
        }
        return wrap
    }

    /** Judul bagian Menu dan Kontak: kapsul kecil berhuruf kapital dengan garis tipis di sebelahnya. */
    private fun sectionLabel(text: String): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = lp(top = 18)
        }
        row.addView(textLine(text.uppercase(), 11f, color = Color.argb(217, 255, 255, 255)).apply {
            typeface = Fonts.bold
            letterSpacing = 0.18f
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = rounded(Color.argb(13, 255, 255, 255), 999, Color.argb(41, 255, 255, 255))
        })
        row.addView(View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.argb(77, 255, 255, 255), Color.argb(0, 255, 255, 255))
            )
            layoutParams = LinearLayout.LayoutParams(0, dp(1), 1f).apply {
                marginStart = dp(10)
            }
        })
        return row
    }

    /** Baris menu atau kontak: ikon, judul, keterangan, dan panah. */
    private fun homeRow(
        icon: Int,
        title: String,
        sub: String,
        onClick: () -> Unit
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(14), dp(12))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#373A43"), Color.parseColor("#2E323B"))
            ).apply {
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.argb(23, 255, 255, 255))
            }
            elevation = dp(4).toFloat()
            // Sorot tekan putih tipis, dipotong mengikuti sudut kartu 20 dp (cara yang sama dengan tombol CEK FASTBOOT)
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
            foreground = RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), null, null)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            layoutParams = lp(top = 10)
        }
        row.addView(iconTile(icon))
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(14)
            }
        }
        col.addView(textLine(title, 16f, color = Color.WHITE).apply { typeface = Fonts.bold })
        col.addView(textLine(sub, 13f, color = Color.argb(184, 255, 255, 255)).apply {
            setPadding(0, dp(3), 0, 0)
        })
        row.addView(col)
        row.addView(chevronBadge())
        return row
    }

    /** Titik halaman di bawah menu: titik aktif memanjang oranye, titik lain abu-abu transparan. */
    private fun pageDots(pager: MenuPager): LinearLayout {
        val titik = ArrayList<View>()
        val deret = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = lp(top = 14)
        }
        repeat(pager.jumlahHalaman) {
            val v = View(this)
            titik.add(v)
            deret.addView(v)
        }
        fun tandai(aktif: Int) {
            titik.forEachIndexed { i, v ->
                val terpilih = i == aktif
                v.background = GradientDrawable().apply {
                    cornerRadius = dp(999).toFloat()
                    setColor(if (terpilih) HOME_ORANGE else Color.argb(89, 255, 255, 255))
                }
                v.layoutParams = LinearLayout.LayoutParams(dp(if (terpilih) 18 else 6), dp(6)).apply {
                    marginStart = if (i == 0) 0 else dp(6)
                }
            }
        }
        tandai(0)
        pager.onHalamanBerubah = { tandai(it) }
        return deret
    }

    /** Gambar vektor dari res/drawable, dipakai sebagai ikon di dalam ubin. */
    private fun glyph(res: Int): Drawable = resources.getDrawable(res, theme)

    /**
     * Ubin ikon 52 dp: kotak membulat dengan gradasi oranye ke peach dan ikon gelap di tengah.
     * Tanpa cincin dan bayangan di luar kotak, supaya tepinya bersih.
     */
    private fun iconTile(res: Int): View = View(this).apply {
        background = LayerDrawable(arrayOf<Drawable>(
            GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(HOME_ORANGE, HOME_PEACH)).apply {
                cornerRadius = dp(16).toFloat()
            },
            glyph(res)
        )).apply {
            setLayerInset(1, dp(14), dp(14), dp(14), dp(14))
        }
        layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
    }

    /** Panah di kanan baris: lingkaran kaca dengan cincin peach dan cahaya oranye tipis. */
    private fun chevronBadge(): View {
        val fill = GradientDrawable().apply {
            setGradientType(GradientDrawable.RADIAL_GRADIENT)
            setGradientCenter(0.3f, 0.24f)
            setGradientRadius(dp(23).toFloat())
            setColors(intArrayOf(Color.argb(61, 255, 226, 194), Color.argb(15, 255, 255, 255)))
            setShape(GradientDrawable.OVAL)
            setStroke(dp(1), Color.argb(204, 255, 205, 160))
        }
        return View(this).apply {
            background = LayerDrawable(arrayOf<Drawable>(fill, glyph(R.drawable.ic_home_chevron))).apply {
                setLayerInset(1, dp(7), dp(7), dp(7), dp(7))
            }
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
            elevation = dp(4).toFloat()
            if (Build.VERSION.SDK_INT >= 28) {
                outlineAmbientShadowColor = Color.argb(82, 255, 179, 107)
                outlineSpotShadowColor = Color.argb(82, 255, 179, 107)
            }
        }
    }

    /** Kotak putus-putus untuk catatan sebelum flash. */
    private fun dashedBox(): GradientDrawable = GradientDrawable().apply {
        setColor(Color.argb(10, 255, 255, 255))
        setStroke(dp(1), Color.argb(51, 255, 255, 255), dp(4).toFloat(), dp(4).toFloat())
        cornerRadius = dp(14).toFloat()
    }

    /** Kartu perangkat: garis tepi oranye ke peach, isi gelap, cahaya oranye di pojok kiri atas, dan pola sirkuit di sisi kanan. */
    private fun orangeCardBackground(): LayerDrawable {
        val ring = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(HOME_ORANGE, Color.argb(40, 255, 179, 107))
        ).apply { cornerRadius = dp(24).toFloat() }
        val fill = GradientDrawable().apply {
            setColor(Color.parseColor("#2A2E37"))
            cornerRadius = dp(22).toFloat()
        }
        val glow = GradientDrawable().apply {
            setGradientType(GradientDrawable.RADIAL_GRADIENT)
            setGradientCenter(0f, 0f)
            setGradientRadius(dp(220).toFloat())
            setColors(intArrayOf(Color.argb(61, 255, 105, 0), Color.argb(0, 255, 105, 0)))
            cornerRadius = dp(22).toFloat()
        }
        // Pola sirkuit dan sinyal yang berjalan (lihat CircuitCardDrawable), digambar paling atas di dalam kartu.
        val circuit = CircuitCardDrawable(resources.displayMetrics.density)
        return LayerDrawable(arrayOf<Drawable>(ring, fill, glow, circuit)).apply {
            setLayerInset(1, dp(2), dp(2), dp(2), dp(2))
            setLayerInset(2, dp(2), dp(2), dp(2), dp(2))
            setLayerInset(3, dp(2), dp(2), dp(2), dp(2))
        }
    }

    /** Latar layar: gradasi gelap dengan cahaya oranye di kanan atas dan kiri bawah. */
    private fun homeBackground(): LayerDrawable {
        val base = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.parseColor("#3F424B"), Color.parseColor("#1E2128"))
        )
        val glowTop = GradientDrawable().apply {
            setGradientType(GradientDrawable.RADIAL_GRADIENT)
            setGradientCenter(1f, 0f)
            setGradientRadius(dp(300).toFloat())
            setColors(intArrayOf(Color.argb(107, 255, 105, 0), Color.argb(0, 255, 105, 0)))
        }
        val glowBottom = GradientDrawable().apply {
            setGradientType(GradientDrawable.RADIAL_GRADIENT)
            setGradientCenter(0f, 1f)
            setGradientRadius(dp(260).toFloat())
            setColors(intArrayOf(Color.argb(41, 255, 105, 0), Color.argb(0, 255, 105, 0)))
        }
        return LayerDrawable(arrayOf<Drawable>(base, glowTop, glowBottom))
    }

    /** Angka perangkat diberi gradasi oranye ke peach. Dipanggil setiap teksnya diganti. */
    private fun applyOrangeText(view: TextView) {
        view.post {
            val width = view.paint.measureText(view.text.toString())
            view.paint.shader = LinearGradient(
                0f, 0f, width, 0f,
                intArrayOf(HOME_ORANGE, HOME_PEACH),
                null,
                Shader.TileMode.CLAMP
            )
            view.invalidate()
        }
    }

    /** Jarak dari titik awal tulisan ke tepi kiri huruf pertamanya (px). Dipakai untuk meluruskan tepi huruf pertama dengan garis di kirinya. */
    private fun inkLeftPx(paint: Paint, text: String): Float {
        if (text.isEmpty()) return 0f
        val path = Path()
        paint.getTextPath(text, 0, 1, 0f, 0f, path)
        val bounds = RectF()
        path.computeBounds(bounds, true)
        return bounds.left
    }

    /** Blok beranda muncul pelan dari bawah, satu per satu. */
    private fun riseIn(view: View, index: Int) {
        view.alpha = 0f
        view.translationY = dp(16).toFloat()
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(80L * index)
            .setDuration(600L)
            .start()
    }

    /** Tinggi status bar dalam piksel, supaya isi beranda mulai tepat di bawahnya. */
    private fun statusBarHeight(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else 0
    }

    /** Tinggi bar navigasi dalam piksel, supaya isi paling bawah tidak tertutup bar navigasi. */
    private fun navigationBarHeight(): Int {
        val id = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else 0
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Isi mulai di bawah status bar dan berhenti di atas bar navigasi; latarnya sampai ke tepi layar
            setPadding(dp(18), statusBarHeight() + dp(4), dp(18), navigationBarHeight() + dp(20))
        }

        // Header: logo "√" oranye yang berdenyut pelan, nama aplikasi bergradasi, dan pilihan bahasa
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = lp()
            // Ruang kosong di sekitar logo boleh melewati tepi baris, tidak dipotong.
            clipChildren = false
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            clipChildren = false
        }
        // Huruf F diganti logo, jadi tulisannya tinggal "lashmate". Tulisannya diberi gradasi oranye ke peach, sama seperti angka perangkat.
        val appName = textLine("lashmate", 26f, medium = true, color = Color.WHITE).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                // Jarak antara logo dan huruf l: 1 dp, sesuai mockup.
                marginStart = dp(1)
            }
        }
        applyOrangeText(appName)
        // Logo "√" menggantikan huruf F: tingginya 1,059 kali huruf F (logo A di mockup), dan tepi bawahnya duduk di garis dasar tulisan.
        val logo = LogoMarkView(this, LogoMarkView.capHeightPx(appName.paint))
        titleRow.addView(logo, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            // Logo digeser 4 dp ke kanan dari posisi semula. Ruang kosong di sekitar logo tetap diambil dari margin.
            marginStart = dp(4) - logo.padX
            marginEnd = -logo.padX
        })
        titleRow.addView(appName)
        // Setelah tata letak, logo digeser vertikal agar garis dasarnya sama dengan garis dasar tulisan.
        fun alignLogoToBaseline() {
            // Tepi atas logo dibuat lurus dengan tepi atas huruf l: logo turun sebesar selisih tinggi logo dan tinggi huruf l.
            val letterTop = LogoMarkView.letterTopPx(appName.paint)
            logo.translationY = (appName.top + appName.baseline).toFloat() - logo.baselineInView - logo.top + (logo.logoPx - letterTop)
        }
        appName.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> alignLogoToBaseline() }
        logo.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> alignLogoToBaseline() }
        header.addView(titleRow)
        header.addView(langSwitch())
        root.addView(header)

        // Kartu perangkat: tepi oranye, cahaya di pojok kiri atas, dan cahaya yang berjalan mengikuti garis tepi
        val cardFrame = FrameLayout(this).apply { layoutParams = lp(top = 16) }
        card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = orangeCardBackground()
            setPadding(dp(20), dp(20), dp(20), dp(18))
        }
        // Pemicu gambar ulang untuk pola sirkuit di kartu. Kecepatan sinyal yang mengalir diatur di CircuitCardDrawable.
        val circuitDecor = (card.background as LayerDrawable).getDrawable(3)
        homeAnimators += ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { circuitDecor.invalidateSelf() }
            start()
        }
        val cardTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // Tulisan PERANGKAT tidak boleh dipotong di tepi kiri baris ini.
            clipChildren = false
        }
        // Huruf pertama "PERANGKAT" lurus dengan garis di kirinya. Tulisannya digambar sendiri (lihat TrackedLabel) supaya tidak terpotong.
        val cardLabel = TrackedLabel(this, tr("Perangkat", "Device").uppercase(), 11f, 0.16f, Fonts.bold, Color.argb(217, 255, 255, 255))
        cardTop.addView(cardLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        statusDot = GradientDrawable().apply {
            setShape(GradientDrawable.OVAL)
            setSize(dp(6), dp(6))
            setColor(Color.parseColor("#A0A7B5"))
        }
        statusBadge = textLine("", 11f, medium = true, color = Color.WHITE).apply {
            setPadding(dp(10), dp(4), dp(10), dp(4))
            compoundDrawablePadding = dp(6)
            setCompoundDrawablesWithIntrinsicBounds(statusDot, null, null, null)
        }
        cardTop.addView(statusBadge)
        card.addView(cardTop)

        infoName = textLine("", 30f, medium = true, color = Color.WHITE).apply {
            setPadding(0, dp(14), 0, 0)
        }
        card.addView(infoName)
        // Baris kode: garis oranye di kiri, lalu codename dan serial (usulan 2 di mockup).
        codeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(11)
            }
        }
        // Garis oranye mengikuti tinggi tulisan codename dan serial (lihat alignAccentBar)
        codeBar = AccentBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(3), LinearLayout.LayoutParams.MATCH_PARENT)
        }
        codeRow.addView(codeBar)
        val codeText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(10)
            }
        }
        infoCodename = textLine("", 15f, color = Color.parseColor("#FF8A3D")).apply {
            typeface = Fonts.bold
        }
        codeText.addView(infoCodename)
        infoSerial = textLine("", 12.5f, color = Color.argb(184, 255, 255, 255), mono = true).apply {
            letterSpacing = 0.072f
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
            }
        }
        codeText.addView(infoSerial)
        // Garis oranye ikut diukur ulang setiap codename atau serial selesai diatur ulang
        infoCodename.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> alignAccentBar() }
        infoSerial.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> alignAccentBar() }
        codeRow.addView(codeText)
        card.addView(codeRow)

        card.addView(View(this).apply {
            setBackgroundColor(Color.argb(31, 255, 255, 255))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                topMargin = dp(9)
            }
        })
        val bootRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        bootRow.addView(textLine("Bootloader", 13f, color = Color.argb(217, 255, 255, 255)).apply {
            typeface = Fonts.bold
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        infoUnlock = textLine("", 13f, medium = true, color = Color.WHITE)
        bootRow.addView(infoUnlock)
        card.addView(bootRow)
        // Posisi nama dihitung ulang setiap kartu selesai diatur ulang, kecuali saat nama sedang meluncur
        card.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!nameMoving) infoName.translationY = nameShiftFor(cardHasDevice == true)
        }
        cardFrame.addView(card, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))

        // Cahaya yang berjalan mengelilingi garis tepi kartu, mengikuti sudut membulatnya.
        // Radius 23 dp = radius kartu (24 dp) dikurangi setengah garis (1 dp), supaya pas di garis tepi.
        // Garis inti 2 dp; sinar luar 3 dp yang diburamkan 2 dp, seperti mockup Opsi 1
        val beamDrawable = BorderBeamDrawable(dp(23).toFloat(), dp(2).toFloat(), dp(3).toFloat(), dp(2).toFloat())
        cardFrame.addView(View(this).apply {
            background = beamDrawable
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        })
        homeAnimators += ValueAnimator.ofInt(110, 255).apply {
            duration = 1800L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener { statusDot.setAlpha(it.animatedValue as Int) }
            start()
        }
        root.addView(cardFrame)

        // Tombol CEK FASTBOOT: kilau putih yang berjalan di dalam tombol
        val ctaFrame = FrameLayout(this).apply {
            layoutParams = lp(top = 16)
        }

        val cta = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(HOME_ORANGE, HOME_PEACH)
            ).apply { cornerRadius = dp(999).toFloat() }
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
            foreground = RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), null, null)
            isClickable = true
            isFocusable = true
            setOnClickListener { onCheckTarget() }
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
        val ctaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        val ctaIcon = View(this).apply {
            background = BoltDrawable(HOME_INK)
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                marginEnd = dp(10)
            }
        }
        ctaRow.addView(ctaIcon)
        val ctaText = textLine(tr("CEK FASTBOOT", "CHECK FASTBOOT"), 17f, color = HOME_INK).apply {
            typeface = Fonts.bold
            letterSpacing = 0.07f
        }
        ctaRow.addView(ctaText)
        // Ikon kanan sama dengan ikon kiri (jarak 10 dp dari tulisan), supaya tulisan berada tepat di tengah tombol
        val ctaIconRight = View(this).apply {
            background = BoltDrawable(HOME_INK)
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                marginStart = dp(10)
            }
        }
        ctaRow.addView(ctaIconRight)
        // Huruf kapital berada sedikit di bawah tengah kotak tulisan Android, jadi logo diturunkan 0,036 kali ukuran huruf
        ctaIcon.translationY = ctaText.textSize * 0.036f
        ctaIconRight.translationY = ctaIcon.translationY
        cta.addView(ctaRow)
        ctaFrame.addView(cta, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(58)))
        // Kilau putih: 3,2 detik per lewatan, kecepatannya tetap dari ujung ke ujung
        cta.post {
            animateByRealTime(sheen, 3200L) { p ->
                sheen.translationX = -dp(120).toFloat() + (cta.width + dp(120)).toFloat() * p
            }
        }
        root.addView(ctaFrame)

        // Menu: halaman 1 berisi tiga menu, halaman 2 berisi KIRIM FILE. Digeser dari kanan ke kiri
        val halaman1 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = lp()
        }
        halaman1.addView(sectionLabel(tr("Menu", "Menu")))
        halaman1.addView(homeRow(
            R.drawable.ic_home_disc, "FLASH FILE IMG",
            tr("Flash file img untuk semua tipe", "Flash img file for all types")
        ) { openScreen(FlashImgActivity::class.java) })
        halaman1.addView(homeRow(
            R.drawable.ic_home_robot, "FLASH FASTBOOT ROM",
            tr("Flash rom fastboot all rom", "Flash fastboot rom for all rom types")
        ) { openScreen(FlashRomActivity::class.java) })
        // ADB sideload: tidak perlu CEK FASTBOOT, layar itu memeriksa perangkat ADB sendiri
        halaman1.addView(homeRow(
            R.drawable.ic_home_tray, "ADB SIDELOAD",
            tr("Kirim file zip dari recovery melalui adb", "Send a .zip file from recovery over adb")
        ) { startActivity(Intent(this, AdbSideloadActivity::class.java)) })

        val halaman2 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = lp()
        }
        halaman2.addView(sectionLabel(tr("Menu", "Menu")))
        halaman2.addView(homeRow(
            R.drawable.ic_home_plane, "KIRIM FILE",
            tr("Kirim file ke hp lain lewat OTG", "Send files to another phone via OTG")
        ) { startActivity(Intent(this, KirimFileActivity::class.java)) })

        val pager = MenuPager(this, listOf(halaman1, halaman2))
        val menuGroup = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = lp()
            addView(pager, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            addView(pageDots(pager))
        }
        root.addView(menuGroup)

        // Pengingat di bawah menu, hilang setelah perangkat dicek
        lockNote = textLine(
            tr("Tombol CEK FASTBOOT untuk\nFLASH FILE IMG & FLASH FASTBOOT ROM", "CHECK FASTBOOT button for\nFLASH FILE IMG & FLASH FASTBOOT ROM"),
            12f,
            color = Color.WHITE
        ).apply {
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = dashedBox()
            // Ikon gembok kecil di sebelah kiri teks, seperti di mockup
            compoundDrawablePadding = dp(8)
            setCompoundDrawablesWithIntrinsicBounds(glyph(R.drawable.ic_home_lock), null, null, null)
            layoutParams = lp(top = 16)
        }
        root.addView(lockNote)

        // Kontak
        val contactGroup = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = lp()
        }
        contactGroup.addView(sectionLabel(tr("Kontak", "Contact")))
        contactGroup.addView(homeRow(R.drawable.ic_home_telegram, "Telegram", "@Skypin969") {
            openUrl("https://t.me/Skypin969")
        })
        contactGroup.addView(homeRow(R.drawable.ic_home_github, "GitHub", "github.com/skypin969") {
            openUrl("https://github.com/skypin969")
        })
        root.addView(contactGroup)

        // Peringatan pemakaian, di bawah kontak. Warnanya tetap kuning.
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(41, 245, 205, 122), Color.argb(20, 245, 205, 122))
            ).apply {
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.argb(89, 245, 205, 122))
            }
            layoutParams = lp(top = 16)
            addView(textLine(tr("Peringatan", "Warning"), 13f, medium = true, color = HOME_WARN).apply {
                typeface = Fonts.bold
                // Ikon segitiga peringatan di kiri judul; warnanya tetap kuning
                compoundDrawablePadding = dp(8)
                setCompoundDrawablesWithIntrinsicBounds(glyph(R.drawable.ic_home_alert), null, null, null)
            })
            addView(textLine(
                tr("Flashing selalu punya risiko, misalnya perangkat tidak bisa menyala atau data hilang. " +
                    "Semua risiko dari pemakaian aplikasi ini ditanggung pengguna. " +
                    "Pengembang tidak bertanggung jawab atas kerusakan perangkat atau kehilangan data.",
                    "Flashing always carries risk, such as a device that no longer boots or lost data. " +
                        "You use this app at your own risk. " +
                        "The developer is not responsible for device damage or data loss."),
                12f,
                color = HOME_WARN
            ).apply { setPadding(0, dp(4), 0, 0) })
            addView(textLine(
                tr("Jika menemukan masalah atau kesalahan pada aplikasi ini, laporkan log nya lewat Telegram atau GitHub di atas.",
                    "If you find a problem or a bug in this app, report the log through Telegram or GitHub above."),
                12f,
                color = HOME_WARN
            ).apply { setPadding(0, dp(6), 0, 0) })
        })

        // Setiap blok beranda muncul satu per satu
        for (i in 0 until root.childCount) riseIn(root.getChildAt(i), i)

        setContentView(ScrollView(this).apply {
            background = homeBackground()
            addView(root)
        })
    }
}

/**
 * Menu yang bisa digeser dari kanan ke kiri. Tiap halaman berjajar mendatar. Jika geser lebih dari seperempat
 * lebar atau cukup cepat, halaman berpindah. Jika tidak, halaman kembali. Gerak vertikal tetap milik ScrollView.
 */
private class MenuPager(context: Context, private val halaman: List<View>) : ViewGroup(context) {

    /** Dipanggil saat halaman yang terlihat berganti, dengan nomor halaman (mulai dari 0). */
    var onHalamanBerubah: ((Int) -> Unit)? = null

    val jumlahHalaman: Int get() = halaman.size

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var aktif = 0

    /** Posisi geser dalam px: 0 untuk halaman pertama, minus lebar untuk halaman kedua. */
    private var geser = 0f
    private var lebar = 0
    private var mulaiX = 0f
    private var mulaiY = 0f
    private var geserAwal = 0f
    private var sedangGeser = false
    private var animasi: ValueAnimator? = null
    private var kecepatan: VelocityTracker? = null

    init {
        // Halaman yang belum masuk layar tetap digambar, lalu dipotong oleh layar di luar menu
        clipChildren = false
        halaman.forEach { addView(it) }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        lebar = View.MeasureSpec.getSize(widthMeasureSpec)
        var tinggi = 0
        for (i in 0 until childCount) {
            val anak = getChildAt(i)
            anak.measure(
                View.MeasureSpec.makeMeasureSpec(lebar, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            tinggi = maxOf(tinggi, anak.measuredHeight)
        }
        setMeasuredDimension(lebar, tinggi)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) {
            val anak = getChildAt(i)
            anak.layout(0, 0, lebar, anak.measuredHeight)
        }
        aturPosisi()
    }

    /** Menempatkan tiap halaman sesuai posisi geser sekarang. */
    private fun aturPosisi() {
        for (i in 0 until childCount) {
            getChildAt(i).translationX = i * lebar + geser
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mulaiX = ev.x
                mulaiY = ev.y
                sedangGeser = false
                kecepatan?.recycle()
                kecepatan = VelocityTracker.obtain()
            }
            MotionEvent.ACTION_MOVE -> {
                if (cekMulaiGeser(ev)) {
                    mulaiGeser(ev.x)
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        kecepatan?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mulaiX = ev.x
                mulaiY = ev.y
                sedangGeser = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!sedangGeser && cekMulaiGeser(ev)) mulaiGeser(ev.x)
                if (sedangGeser) {
                    geser = (geserAwal + ev.x - mulaiX).coerceIn(-lebar.toFloat(), 0f)
                    aturPosisi()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (sedangGeser) {
                    kecepatan?.computeCurrentVelocity(1000)
                    val vx = kecepatan?.xVelocity ?: 0f
                    val dx = ev.x - mulaiX
                    val tujuan = when {
                        dx < -lebar / 4f || vx < -800f -> 1
                        dx > lebar / 4f || vx > 800f -> 0
                        else -> aktif
                    }
                    pindahKe(tujuan)
                }
                sedangGeser = false
            }
            MotionEvent.ACTION_CANCEL -> {
                if (sedangGeser) pindahKe(aktif)
                sedangGeser = false
            }
        }
        return true
    }

    /** Jari dianggap menggeser mendatar jika sudah lewat batas sentuh dan geraknya lebih mendatar daripada tegak. */
    private fun cekMulaiGeser(ev: MotionEvent): Boolean {
        val dx = ev.x - mulaiX
        val dy = ev.y - mulaiY
        return Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy)
    }

    /** Geser dimulai dari posisi [x]: animasi yang masih jalan dihentikan, lalu halaman mengikuti jari. */
    private fun mulaiGeser(x: Float) {
        sedangGeser = true
        animasi?.cancel()
        geserAwal = geser
        mulaiX = x
        parent?.requestDisallowInterceptTouchEvent(true)
    }

    /** Berpindah ke halaman [tujuan] dengan animasi singkat. Nomor halaman aktif langsung diganti. */
    private fun pindahKe(tujuan: Int) {
        val akhir = if (tujuan == 0) 0f else -lebar.toFloat()
        animasi?.cancel()
        animasi = ValueAnimator.ofFloat(geser, akhir).apply {
            duration = 220L
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                geser = anim.animatedValue as Float
                aturPosisi()
            }
            start()
        }
        if (tujuan != aktif) {
            aktif = tujuan
            onHalamanBerubah?.invoke(tujuan)
        }
    }
}

/** Ikon petir untuk tombol CEK FASTBOOT, digambar sendiri supaya tajam di semua ukuran. */
private class BoltDrawable(boltColor: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = boltColor
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    override fun draw(canvas: Canvas) {
        val r = bounds
        val s = minOf(r.width(), r.height()) / 24f
        paint.strokeWidth = 2.4f * s
        val path = Path().apply {
            moveTo(r.left + 13f * s, r.top + 2f * s)
            lineTo(r.left + 3f * s, r.top + 14f * s)
            lineTo(r.left + 12f * s, r.top + 14f * s)
            lineTo(r.left + 11f * s, r.top + 22f * s)
            lineTo(r.left + 21f * s, r.top + 10f * s)
            lineTo(r.left + 12f * s, r.top + 10f * s)
            close()
        }
        canvas.drawPath(path, paint)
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
 * Garis oranye tipis di kiri kode perangkat. Atas dan bawahnya diatur dari luar (dalam piksel dari atas tampilan),
 * supaya pas dengan tinggi tulisan di sebelahnya. Mengatur garis hanya menggambar ulang, tanpa tata letak ulang.
 */
private class AccentBar(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var spanTop = 0f
    private var spanBottom = 0f

    fun setSpan(newTop: Float, newBottom: Float) {
        if (newTop == spanTop && newBottom == spanBottom) return
        spanTop = newTop
        spanBottom = newBottom
        // Gradasi dari atas ke bawah garis, oranye ke peach
        paint.shader = LinearGradient(0f, newTop, 0f, newBottom, HOME_ORANGE, HOME_PEACH, Shader.TileMode.CLAMP)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (spanBottom <= spanTop) return
        rect.set(0f, spanTop, width.toFloat(), spanBottom)
        // Ujung garis membulat, jari-jarinya setengah lebar garis
        val radius = width / 2f
        canvas.drawRoundRect(rect, radius, radius, paint)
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
 * Cahaya yang berjalan mengelilingi garis tepi kartu. Cahaya bergerak dengan jarak yang sama di setiap titik garis,
 * bukan dengan sudut, jadi kecepatannya tetap di lengkungan dan di sisi lurus. Bentuknya sama seperti sebelumnya:
 * ekor redup di belakang, kepala terang di depan, dan sinar luar yang kabur.
 */
private class BorderBeamDrawable(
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
