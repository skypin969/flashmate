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
import android.text.TextUtils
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
 * Dilempar saat user membatalkan file yang sedang dikirim. Ini bukan kegagalan,
 * jadi file yang dibatalkan dicatat sebagai dibatalkan, bukan gagal.
 */
private class KirimDibatalkan : RuntimeException()

/**
 * Layar KIRIM FILE: kirim satu atau beberapa file dari hp ini ke hp penerima lewat kabel OTG.
 * Cara kirimnya sama seperti kirim_file_adb.sh: file masuk ke /sdcard/Download di hp penerima.
 * Tampilan tiap keadaan (pilih, kirim, batalkan, hasil) mengikuti mockup yang sudah disetujui.
 */
class KirimFileActivity : FlasherBase() {

    /** Satu file yang dipilih user. [ukuran] dalam byte. */
    private class Berkas(val uri: Uri, val nama: String, val ukuran: Long)

    /** Tahap kartu di tengah layar. Isi kartu dan tombol di bawahnya mengikuti tahap ini. */
    private enum class Tahap { AWAL, PILIH, KIRIM, PILIH_BATAL, HASIL }

    private val pilihan = ArrayList<Berkas>()

    /** true setelah CEK PERANGKAT ADB berhasil. Menjadi false jika hp penerima tidak terdeteksi lagi. */
    @Volatile private var siap = false
    /** Baris PILIH FILE di kartu awal. Dibuat redup sampai CEK PERANGKAT ADB berhasil, tapi tetap bisa ditekan. */
    private var pilihBaris: View? = null

    @Volatile private var tahap = Tahap.AWAL

    // Keadaan pengiriman yang sedang berjalan, dibaca kartu KIRIM
    @Volatile private var kirimKe = 0
    @Volatile private var kirimDari = 0
    @Volatile private var kirimNama = ""
    @Volatile private var kirimTerkirim = 0L
    @Volatile private var kirimTotal = 0L
    @Volatile private var kirimMs = 0L

    // Hasil pengiriman terakhir, dibaca kartu HASIL
    @Volatile private var hasilOk = 0
    @Volatile private var hasilDari = 0
    @Volatile private var hasilTerkirim = 0L
    @Volatile private var hasilMs = 0L
    private val hasilDibatalkan = ArrayList<String>()
    private val hasilGagal = ArrayList<String>()

    // Pilihan BATALKAN dari user, dibaca di tengah pengiriman file
    @Volatile private var ditahan = false
    @Volatile private var batalIndex = -1
    @Volatile private var batalSemua = false

    /** Aksi tombol oranye di bawah kartu. Berganti sesuai tahap: JALANKAN, BATALKAN, atau KIRIM FILE LAGI. */
    @Volatile private var aksiOranye: () -> Unit = {}

    private lateinit var deviceLine: TextView
    private lateinit var guideSteps: LinearLayout
    private lateinit var kartuWrap: FrameLayout
    private lateinit var ctaOranye: FrameLayout
    private lateinit var ctaOranyeLabel: TextView
    private lateinit var ctaGelap: TextView

    /** Tulisan log yang dipakai FlasherBase. Dipakai untuk mengosongkan log dan mengatur posisi teksnya. */
    private var logTeks: TextView? = null

    /** Angka di kartu KIRIM yang diganti saat progres berjalan, tanpa membangun ulang kartu. */
    private var tvUkuran: TextView? = null
    private var tvKecepatan: TextView? = null
    private var tvWaktu: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Bar status transparan dan halaman digambar sampai atas layar, sama seperti ADB SIDELOAD
        window.statusBarColor = Color.TRANSPARENT
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        buildUi()
        renderGuide()
        renderKartu()
        refreshDevice()
        // Dua pesan awal di log, sama seperti di mockup layar awal
        log(tr("Tekan CEK PERANGKAT ADB dulu.", "Press CHECK ADB DEVICE first."))
        log(tr("Lalu pilih file.", "Then pick file."))
    }

    override fun onResume() {
        super.onResume()
        refreshDevice()
    }

    override fun onBackPressed() {
        onBack()
    }

    /**
     * Susunan layar: tombol Kembali dan judul, nama hp penerima, kartu langkah, kartu tengah
     * yang isinya berganti sesuai tahap, tombol di bawah kartu, lalu kotak log.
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

        // Kartu langkah: judul "Langkah 1, 2, dan 3 untuk hp penerima", lalu enam langkah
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
            textLine(tr("Langkah 1, 2, dan 3 untuk hp penerima", "Steps 1, 2, and 3 for the receiving phone"), 13f, color = AdbColor.PEACH).apply {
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

        // Kartu tengah: isinya berganti sesuai tahap (pilih file, daftar file, kirim, batalkan, hasil)
        kartuWrap = FrameLayout(this).apply { layoutParams = lp(top = 12) }
        content.addView(kartuWrap)

        // Tombol di bawah kartu. JALANKAN, BATALKAN, dan KIRIM FILE LAGI memakai tombol oranye,
        // LANJUTKAN KIRIM memakai tombol gelap. Hanya salah satu yang tampil.
        val sendFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
            ctaOranye = adbOrangeCta(tr("JALANKAN", "RUN"))
            addView(ctaOranye, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(52)))
            ctaGelap = adbGhostButton(tr("LANJUTKAN KIRIM", "CONTINUE SENDING")) { lanjutKirim() }
            ctaGelap.letterSpacing = 0.08f
            ctaGelap.visibility = View.GONE
            addView(ctaGelap, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(52)))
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

    /** Isi kartu langkah: enam langkah. Nama tombol di langkah 4, 5, dan 6 ditulis tebal berwarna peach. */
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

    /** Teks keenam langkah. Nomor langkah ada di lingkaran, jadi tidak ditulis di teks. */
    private fun guideLines(): List<CharSequence> {
        val cek = tr("CEK PERANGKAT ADB", "CHECK ADB DEVICE")
        val pilih = tr("PILIH FILE", "PICK FILE")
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
            ),
            stepText(
                tr("Setelah $cek berhasil, jangan cabut kabel OTG.",
                    "After $cek succeeds, do not unplug the OTG cable."),
                cek
            ),
            stepText(
                tr("Lalu $pilih yang ingin anda kirim.", "Then $pilih that you want to send."),
                pilih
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

    /** Mengisi kartu tengah dan tombol di bawahnya sesuai [tahap]. */
    private fun renderKartu() {
        val kartu = when (tahap) {
            Tahap.AWAL -> kartuPilihAwal()
            Tahap.PILIH -> kartuDaftarFile()
            Tahap.KIRIM -> kartuKirim()
            Tahap.PILIH_BATAL -> kartuPilihBatal()
            Tahap.HASIL -> kartuHasil()
        }
        kartuWrap.removeAllViews()
        kartuWrap.addView(kartu, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        renderCta()
    }

    /** Tombol di bawah kartu sesuai tahap: JALANKAN, BATALKAN, KIRIM FILE LAGI, atau LANJUTKAN KIRIM. */
    private fun renderCta() {
        val lanjut = tahap == Tahap.PILIH_BATAL
        ctaOranye.visibility = if (lanjut) View.GONE else View.VISIBLE
        ctaGelap.visibility = if (lanjut) View.VISIBLE else View.GONE
        when (tahap) {
            Tahap.AWAL, Tahap.PILIH -> {
                ctaOranyeLabel.text = tr("JALANKAN", "RUN")
                aksiOranye = { onSend() }
            }
            Tahap.KIRIM -> {
                ctaOranyeLabel.text = tr("BATALKAN", "CANCEL")
                aksiOranye = { onBatalkanTekan() }
            }
            Tahap.HASIL -> {
                ctaOranyeLabel.text = tr("KIRIM FILE LAGI", "SEND FILE AGAIN")
                aksiOranye = { pilihFile(langsung = true) }
            }
            Tahap.PILIH_BATAL -> Unit
        }
    }

    /**
     * Kartu awal: baris PILIH FILE, lalu tombol CEK PERANGKAT ADB di dalam kartu yang sama.
     * Setelah file dipilih, kartu ini diganti dengan daftar file dan tombol CEK tidak tampil lagi.
     */
    private fun kartuPilihAwal(): FrameLayout {
        val card = adbCard()
        val baris = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = adbRowBg(20)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            isClickable = true
            isFocusable = true
            setOnClickListener { pilihFile() }
        }
        pilihBaris = baris
        // Redup sampai CEK PERANGKAT ADB berhasil, tapi tetap bisa ditekan
        baris.alpha = if (siap) 1f else 0.5f
        val kotakIkon = FrameLayout(this).apply {
            background = adbOrangeTile(14)
            addView(
                PathIcon(this@KirimFileActivity, AdbColor.INK, 2f) { adbFileIconPath(it) },
                FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
            )
        }
        baris.addView(kotakIkon, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(12) })
        val teks = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        teks.addView(textLine(tr("PILIH FILE", "PICK FILE"), 15f, medium = true, color = AdbColor.TEXT))
        teks.addView(
            textLine(tr("Belum ada file dipilih", "No file picked yet"), 12f, color = AdbColor.MUTED, mono = true)
                .apply { setPadding(0, dp(2), 0, 0) }
        )
        teks.addView(
            textLine(tr("Belum dikirim", "Not sent yet"), 12f, color = AdbColor.MUTED, mono = true)
                .apply { setPadding(0, dp(2), 0, 0) }
        )
        baris.addView(teks, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        baris.addView(panahKanan(), LinearLayout.LayoutParams(dp(30), dp(30)))
        card.addView(
            baris,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        card.addView(
            adbGhostButton(tr("CEK PERANGKAT ADB", "CHECK ADB DEVICE")) { onCheck() },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(14) }
        )
        return adbFrame(card, 24)
    }

    /** Kartu daftar file setelah dipilih: judul "N file dipilih" dengan tanda panah, lalu daftar file yang bisa digulir. */
    private fun kartuDaftarFile(): FrameLayout {
        val card = adbCard()
        tambahKeKartu(card, judulKartu(tr("${pilihan.size} file dipilih", "${pilihan.size} files picked"), panah = true))
        tambahKeKartu(card, daftarGulir())
        return bingkaiKartu(card)
    }

    /** Kartu saat file dikirim: judul berjalan, lalu nama file, ukuran, kecepatan, dan waktu. */
    private fun kartuKirim(): FrameLayout {
        val card = adbCard()
        tambahKeKartu(
            card,
            judulKartu(tr("Sedang dikirim $kirimKe dari $kirimDari", "Sending $kirimKe of $kirimDari"), panah = false)
        )
        tambahKeKartu(card, barisInfo(tr("File", "File"), kirimNama))
        tambahKeKartu(card, garisTipis(), dp(1))
        val baris1 = barisInfo(
            tr("Ukuran", "Size"),
            tr("${fmtUkuran(kirimTerkirim)} dari ${fmtUkuran(kirimTotal)}",
                "${fmtUkuran(kirimTerkirim)} of ${fmtUkuran(kirimTotal)}")
        )
        tambahKeKartu(card, baris1)
        tambahKeKartu(card, garisTipis(), dp(1))
        val baris2 = barisInfo(tr("Kecepatan", "Speed"), kecepatanRataRata(kirimTerkirim, kirimMs))
        tambahKeKartu(card, baris2)
        tambahKeKartu(card, garisTipis(), dp(1))
        val baris3 = barisInfo(tr("Waktu", "Time"), formatWaktu(kirimMs))
        tambahKeKartu(card, baris3)
        tvUkuran = baris1.getChildAt(1) as TextView
        tvKecepatan = baris2.getChildAt(1) as TextView
        tvWaktu = baris3.getChildAt(1) as TextView
        return bingkaiKartu(card)
    }

    /** Kartu pilihan saat BATALKAN ditekan dan masih ada file lain: batalkan file ini saja, atau semua file. */
    private fun kartuPilihBatal(): FrameLayout {
        val card = adbCard()
        tambahKeKartu(card, judulKartu(tr("Pilih yang mau dibatalkan", "Choose what to cancel"), panah = false))
        tambahKeKartu(
            card,
            pilihanBatal(
                tr("Batalkan file yang sedang dikirim", "Cancel the file being sent"),
                tr("Lanjut ke file berikutnya", "Continue to the next file"),
                oranye = false
            ) { batalSatuDanLanjut() }
        )
        tambahKeKartu(card, View(this), dp(8))
        tambahKeKartu(
            card,
            pilihanBatal(
                tr("Batalkan semua file", "Cancel all files"),
                tr("Sisa file tidak dikirim", "The remaining files will not be sent"),
                oranye = true
            ) { batalSemuaFile() }
        )
        return bingkaiKartu(card)
    }

    /**
     * Kartu hasil: jumlah file terkirim, ukuran, kecepatan rata-rata, waktu, lalu baris Dibatalkan
     * dan Gagal jika ada, dan lokasi file di hp penerima. Jarak antar baris lebih rapat jika ada baris tambahan.
     */
    private fun kartuHasil(): FrameLayout {
        val ada = hasilDibatalkan.isNotEmpty() || hasilGagal.isNotEmpty()
        val padY = if (ada) 4 else 5
        val card = adbCard()
        tambahKeKartu(
            card,
            judulKartu(
                tr("$hasilOk dari $hasilDari file terkirim", "$hasilOk of $hasilDari files sent"),
                panah = false,
                padBawah = if (ada) 4 else 6
            )
        )
        tambahKeKartu(card, barisInfo(tr("Ukuran", "Size"), fmtUkuran(hasilTerkirim), padY = padY))
        tambahKeKartu(card, garisTipis(), dp(1))
        tambahKeKartu(card, barisInfo(tr("Kecepatan rata-rata", "Average speed"), kecepatanRataRata(hasilTerkirim, hasilMs), padY = padY))
        tambahKeKartu(card, garisTipis(), dp(1))
        tambahKeKartu(card, barisInfo(tr("Waktu", "Time"), formatWaktu(hasilMs), padY = padY))
        if (hasilDibatalkan.isNotEmpty()) {
            tambahKeKartu(card, garisTipis(), dp(1))
            tambahKeKartu(card, barisInfo(tr("Dibatalkan", "Cancelled"), ringkasNama(hasilDibatalkan), AdbColor.PEACH, padY))
        }
        if (hasilGagal.isNotEmpty()) {
            tambahKeKartu(card, garisTipis(), dp(1))
            tambahKeKartu(card, barisInfo(tr("Gagal", "Failed"), ringkasNama(hasilGagal), AdbColor.PEACH, padY))
        }
        tambahKeKartu(card, garisTipis(), dp(1))
        tambahKeKartu(
            card,
            barisInfo(tr("Lokasi di hp penerima", "Location on the receiving phone"), "$KIRIM_TUJUAN/", padY = padY)
        )
        return bingkaiKartu(card)
    }

    /**
     * Kartu dengan garis berjalan di tepinya, seperti kartu daftar, kirim, pilih batal, dan hasil.
     * Tingginya 177 dp seperti di mockup, supaya tombol di bawahnya tidak bergeser. Jika isinya lebih tinggi
     * (misalnya hasil yang punya baris Dibatalkan dan Gagal sekaligus), kartu ikut memanjang agar tidak ada baris yang terpotong.
     */
    private fun bingkaiKartu(kartu: LinearLayout): FrameLayout {
        kartu.minimumHeight = dp(177)
        return adbFrame(kartu, 24)
    }

    /** Menambah isi ke kartu vertikal dengan lebar penuh. [tinggi] default mengikuti isi. */
    private fun tambahKeKartu(kartu: LinearLayout, isi: View, tinggi: Int = LinearLayout.LayoutParams.WRAP_CONTENT) {
        kartu.addView(isi, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, tinggi))
    }

    /**
     * Judul kartu: titik oranye lalu tulisan peach. Jika [panah] true, ada tanda panah di kanan.
     * [padBawah] jarak di bawah judul dalam dp.
     */
    private fun judulKartu(teks: String, panah: Boolean, padBawah: Int = 6): LinearLayout {
        val kepala = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(padBawah))
        }
        val kiri = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        kiri.addView(
            View(this).apply { background = adbOrangeDot() },
            LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) }
        )
        kiri.addView(textLine(teks, 13f, color = AdbColor.PEACH).apply { typeface = Fonts.semibold })
        kepala.addView(kiri, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (panah) {
            kepala.addView(panahKanan(), LinearLayout.LayoutParams(dp(30), dp(30)))
        }
        return kepala
    }

    /** Tanda panah ke kanan di dalam lingkaran kaca, dipakai di baris PILIH FILE dan judul daftar file. */
    private fun panahKanan(): FrameLayout = FrameLayout(this).apply {
        background = adbGlassCircle()
        addView(
            PathIcon(this@KirimFileActivity, AdbColor.PEACH, 2.4f) { adbChevronPath(it, left = false) },
            FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER)
        )
    }

    /** Daftar file setinggi 109 dp yang bisa digulir. Garis oranye di kanan bergerak mengikuti gulungan. */
    private fun daftarGulir(): FrameLayout {
        val isi = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pilihan.forEachIndexed { i, berkas ->
            if (i > 0) isi.addView(garisTipis(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)))
            isi.addView(
                barisDaftar(berkas.nama, fmtUkuran(berkas.ukuran)),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
        }
        val sv = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(isi)
        }
        val thumb = View(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.argb(140, 255, 179, 107))
                cornerRadius = dp(2).toFloat()
            }
        }
        val frame = FrameLayout(this).apply {
            addView(sv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(109)))
            addView(thumb, FrameLayout.LayoutParams(dp(3), dp(20), Gravity.END or Gravity.TOP))
        }
        // Posisi dan tinggi garis oranye dihitung ulang setiap daftar digulir
        fun perbarui() {
            val tinggiIsi = isi.height
            val tinggiLihat = sv.height
            if (tinggiLihat <= 0 || tinggiIsi <= tinggiLihat) {
                thumb.visibility = View.GONE
                return
            }
            thumb.visibility = View.VISIBLE
            val tinggiGaris = maxOf(dp(20), (tinggiLihat.toLong() * tinggiLihat / tinggiIsi).toInt())
            val geser = sv.scrollY.toLong() * (tinggiLihat - tinggiGaris) / (tinggiIsi - tinggiLihat)
            val parameter = FrameLayout.LayoutParams(dp(3), tinggiGaris, Gravity.END or Gravity.TOP)
            parameter.topMargin = geser.toInt()
            thumb.layoutParams = parameter
        }
        sv.setOnScrollChangeListener { _, _, _, _, _ -> perbarui() }
        frame.post { perbarui() }
        return frame
    }

    /** Satu baris daftar file: nama di kiri dan ukuran di kanan, keduanya JetBrains Mono. */
    private fun barisDaftar(nama: String, ukuran: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(5), dp(12), dp(5))
        addView(
            textLine(nama, 12f, color = AdbColor.TEXT, mono = true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        addView(
            textLine(ukuran, 12f, color = AdbColor.MUTED, mono = true),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = dp(12) }
        )
    }

    /** Baris label dan nilai di kartu info. Nilai rata kanan dengan JetBrains Mono. [padY] jarak atas dan bawah baris. */
    private fun barisInfo(label: String, nilai: String, warna: Int = AdbColor.TEXT, padY: Int = 5): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(padY), 0, dp(padY))
            addView(
                textLine(label, 12f, medium = true, color = AdbColor.SEC),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            addView(textLine(nilai, 12f, color = warna, mono = true).apply {
                gravity = Gravity.END
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }

    /** Garis tipis pemisah baris di dalam kartu. Tingginya diatur saat ditambahkan. */
    private fun garisTipis(): View = View(this).apply { setBackgroundColor(AdbColor.DIVIDER) }

    /** Satu pilihan di kartu BATALKAN. [oranye] true untuk pilihan membatalkan semua file. */
    private fun pilihanBatal(judul: String, keterangan: String, oranye: Boolean, aksi: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = if (oranye) {
                GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Color.argb(56, 255, 105, 0), Color.argb(20, 255, 105, 0))
                ).apply {
                    cornerRadius = dp(16).toFloat()
                    setStroke(dp(1), Color.argb(140, 255, 105, 0))
                }
            } else {
                GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(AdbColor.SUB, AdbColor.SUB_END)
                ).apply {
                    cornerRadius = dp(16).toFloat()
                    setStroke(dp(1), Color.argb(102, 255, 205, 160))
                }
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { aksi() }
            addView(textLine(judul, 14f, medium = true, color = if (oranye) AdbColor.PEACH else AdbColor.TEXT).apply {
                if (oranye) typeface = Fonts.bold
            })
            addView(textLine(keterangan, 12f, medium = true, color = AdbColor.SEC).apply {
                setPadding(0, dp(2), 0, 0)
            })
        }

    /** Nama satu file jika hanya ada satu, selain itu jumlah file. */
    private fun ringkasNama(daftar: List<String>): String =
        if (daftar.size == 1) daftar[0] else tr("${daftar.size} file", "${daftar.size} files")

    /** Mengisi ulang angka di kartu KIRIM. Dipanggil dari thread kirim, lalu diterapkan di layar. */
    private fun tampilkanProgres(terkirim: Long, ms: Long) {
        kirimTerkirim = terkirim
        kirimMs = ms
        val ukuran = tr("${fmtUkuran(terkirim)} dari ${fmtUkuran(kirimTotal)}",
            "${fmtUkuran(terkirim)} of ${fmtUkuran(kirimTotal)}")
        val kecepatan = kecepatanRataRata(terkirim, ms)
        val waktu = formatWaktu(ms)
        runOnUiThread {
            tvUkuran?.text = ukuran
            tvKecepatan?.text = kecepatan
            tvWaktu?.text = waktu
        }
    }

    /** Posisi teks log. Rata bawah saat dan sesudah kirim file, rata atas saat CEK dan pemeriksaan. */
    private fun aturLogBawah(bawah: Boolean) {
        runOnUiThread {
            logTeks?.gravity = if (bawah) Gravity.BOTTOM else Gravity.TOP
        }
    }

    /** Menghapus isi log. Dipanggil di awal CEK PERANGKAT ADB dan JALANKAN, seperti di mockup. */
    private fun kosongkanLog() {
        runOnUiThread {
            logTeks?.text = ""
        }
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
        pilihBaris?.alpha = if (siap) 1f else 0.5f
        deviceLine.text = when {
            nama == null -> tr("Belum ada perangkat penerima", "No receiving device yet")
            nama.isBlank() -> tr("perangkat", "device")
            else -> nama
        }
    }

    /**
     * PILIH FILE: file manager dengan pilihan banyak file dan semua jenis file, seperti PILIH FILE ZIP di ADB SIDELOAD.
     * [langsung] true untuk KIRIM FILE LAGI. Tidak perlu CEK dulu, karena JALANKAN memeriksa hp penerima sendiri.
     */
    private fun pilihFile(langsung: Boolean = false) {
        if (busy) {
            log(tr("Tunggu proses berjalan selesai dulu.", "Wait for the running task to finish."))
            return
        }
        if (!langsung && !siap) {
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
        tahap = Tahap.PILIH
        renderKartu()
    }

    /**
     * CEK PERANGKAT ADB, sama seperti ka_cek_perangkat di kirim_file_adb.sh. Jika hp penerima tidak terdeteksi,
     * tidak ada pesan apa pun, karena kartu langkah sudah menjelaskan bahwa hp penerima harus mengisi daya.
     */
    private fun onCheck() {
        if (busy) {
            log(tr("Tunggu proses berjalan selesai dulu.", "Wait for the running task to finish."))
            return
        }
        if (adbDeviceName() == null) {
            setSiap(false)
            return
        }
        aturLogBawah(false)
        kosongkanLog()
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

    /** JALANKAN: memeriksa hp penerima sendiri, lalu mengirim semua file. Tidak perlu CEK dulu. */
    private fun onSend() {
        if (pilihan.isEmpty()) {
            log(tr("Pilih file dulu.", "Pick a file first."))
            return
        }
        if (busy) {
            log(tr("Tunggu proses berjalan selesai dulu.", "Wait for the running task to finish."))
            return
        }
        val daftar = pilihan.toList()
        aturLogBawah(false)
        kosongkanLog()
        runTask(tr("KIRIM FILE", "SEND FILE")) {
            // Hp penerima diperiksa lagi di sini, sama seperti ka_utama di kirim_file_adb.sh
            if (adbDeviceName() == null) {
                setSiap(false)
                log(tr("Perangkat penerima belum terdeteksi. Pasang kabel OTG, lalu tekan JALANKAN lagi.",
                    "The receiving device was not detected. Connect the OTG cable, then press RUN again."))
                return@runTask
            }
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
     * BATALKAN saat mengirim. Jika file yang sedang dikirim adalah yang terakhir, langsung dibatalkan.
     * Jika masih ada file lain, pengiriman ditahan dan user memilih dulu.
     */
    private fun onBatalkanTekan() {
        if (tahap != Tahap.KIRIM) return
        if (kirimKe >= kirimDari) {
            batalIndex = kirimKe - 1
            return
        }
        ditahan = true
        log(tr("Pengiriman ditahan sementara.", "Sending is paused for now."))
        tahap = Tahap.PILIH_BATAL
        renderKartu()
    }

    /** Pilihan "Batalkan file yang sedang dikirim": file ini dibatalkan, lalu lanjut ke file berikutnya. */
    private fun batalSatuDanLanjut() {
        if (tahap != Tahap.PILIH_BATAL) return
        batalIndex = kirimKe - 1
        ditahan = false
        tahap = Tahap.KIRIM
        renderKartu()
    }

    /** Pilihan "Batalkan semua file": file ini dan semua sisanya tidak dikirim. */
    private fun batalSemuaFile() {
        if (tahap != Tahap.PILIH_BATAL) return
        batalSemua = true
        ditahan = false
        tahap = Tahap.KIRIM
        renderKartu()
    }

    /** LANJUTKAN KIRIM: pengiriman yang ditahan dilanjutkan. */
    private fun lanjutKirim() {
        if (tahap != Tahap.PILIH_BATAL) return
        ditahan = false
        tahap = Tahap.KIRIM
        renderKartu()
    }

    /**
     * Mengirim semua file satu per satu, sama seperti ka_kirim_banyak di kirim_file_adb.sh.
     * Jika satu file gagal, lanjut ke file berikutnya. File yang dibatalkan user dilewati dan dicatat.
     */
    private fun kirimSemua(adb: AdbSideload, daftar: List<Berkas>) {
        val mulai = SystemClock.uptimeMillis()
        kirimDari = daftar.size
        kirimTotal = daftar.sumOf { it.ukuran }
        kirimTerkirim = 0L
        kirimMs = 0L
        hasilOk = 0
        hasilDari = daftar.size
        hasilTerkirim = 0L
        hasilMs = 0L
        hasilDibatalkan.clear()
        hasilGagal.clear()
        batalIndex = -1
        batalSemua = false
        ditahan = false
        aturLogBawah(true)
        log(tr("Jangan cabut kabel OTG sampai layar ini selesai.",
            "Do not unplug the OTG cable until this screen finishes."))
        var terkirimSebelum = 0L
        try {
            for ((i, berkas) in daftar.withIndex()) {
                if (batalSemua) {
                    // BATALKAN SEMUA: file ini dan semua sisanya tidak dikirim
                    val sisa = daftar.size - i
                    val lain = if (sisa == 1) {
                        tr("1 file lain tidak dikirim.", "1 other file was not sent.")
                    } else {
                        tr("$sisa file lain tidak dikirim.", "$sisa other files were not sent.")
                    }
                    log(lain)
                    for (k in i until daftar.size) hasilDibatalkan.add(daftar[k].nama)
                    break
                }
                kirimKe = i + 1
                kirimNama = berkas.nama
                log("[${i + 1}/${daftar.size}] " + tr("kirim", "send") + " " + berkas.nama)
                runOnUiThread {
                    // Jika pengiriman sudah ditahan, kartu tetap menampilkan pilihan BATALKAN
                    tahap = if (ditahan) Tahap.PILIH_BATAL else Tahap.KIRIM
                    renderKartu()
                }
                var terakhir = 0L
                try {
                    val aliran = contentResolver.openInputStream(berkas.uri)
                        ?: throw IOException(tr("Gagal membuka file.", "Failed to open the file."))
                    aliran.use { isi ->
                        adb.pushFile("$KIRIM_TUJUAN/${berkas.nama}", KIRIM_MODE, queryMtime(berkas.uri), isi) { terkirim ->
                            // Ditahan: tunggu sampai user memilih LANJUTKAN KIRIM, atau membatalkan file ini
                            while (ditahan && batalIndex != i && !batalSemua) Thread.sleep(100)
                            if (batalSemua || batalIndex == i) throw KirimDibatalkan()
                            // Angka di kartu KIRIM diperbarui sekitar tiap 0,1 detik
                            val kini = SystemClock.uptimeMillis()
                            if (kini - terakhir >= 110L) {
                                terakhir = kini
                                tampilkanProgres(terkirimSebelum + terkirim, kini - mulai)
                            }
                        }
                    }
                    terkirimSebelum += berkas.ukuran
                    hasilOk++
                    hasilTerkirim = terkirimSebelum
                    log("OK  " + berkas.nama)
                } catch (e: KirimDibatalkan) {
                    if (batalIndex == i) batalIndex = -1
                    hasilDibatalkan.add(berkas.nama)
                    log(tr("!!  ${berkas.nama} dibatalkan", "!!  ${berkas.nama} cancelled"))
                } catch (e: AdbPushException) {
                    hasilGagal.add(berkas.nama)
                    log(tr("!!  ${berkas.nama} gagal: ", "!!  ${berkas.nama} failed: ") + pesanGagal(e.alasan))
                    if (e.alasan == AlasanGagal.PUTUS || e.alasan == AlasanGagal.BELUM_DIIZINKAN) setSiap(false)
                } catch (e: IOException) {
                    hasilGagal.add(berkas.nama)
                    log(tr("!!  ${berkas.nama} gagal: file tidak bisa dibaca",
                        "!!  ${berkas.nama} failed: the file could not be read"))
                }
            }
            hasilMs = SystemClock.uptimeMillis() - mulai
            if (hasilOk < daftar.size) {
                log(tr("Selesai: $hasilOk dari ${daftar.size} file berhasil dikirim.",
                    "Done: $hasilOk of ${daftar.size} files sent."))
            }
            // Belum ada file yang terkirim: layar kembali ke tampilan awal untuk memilih file lagi
            val kembaliAwal = hasilOk == 0 && hasilGagal.isEmpty()
            runOnUiThread {
                if (kembaliAwal) {
                    pilihan.clear()
                    tahap = Tahap.AWAL
                } else {
                    tahap = Tahap.HASIL
                }
                renderKartu()
            }
        } finally {
            ditahan = false
            // Jika pengiriman berhenti karena galat, layar tidak boleh tertinggal di tahap kirim
            runOnUiThread {
                if (tahap == Tahap.KIRIM || tahap == Tahap.PILIH_BATAL) {
                    tahap = Tahap.HASIL
                    renderKartu()
                }
            }
        }
    }

    /** Ukuran dalam GB jika 1 GB atau lebih, dalam MB jika 100 KB atau lebih, selain itu dalam KB. */
    private fun fmtUkuran(bytes: Long): String = when {
        bytes >= 1073741824L -> String.format(Locale.ROOT, "%.1f GB", bytes / 1073741824.0)
        bytes >= 102400L -> String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0)
        else -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
    }

    /** Kecepatan rata-rata dalam MB/s dari jumlah byte dan waktu berjalan (ms). */
    private fun kecepatanRataRata(bytes: Long, ms: Long): String {
        val detik = maxOf(ms, 1L) / 1000.0
        return String.format(Locale.ROOT, "%.1f", bytes / detik / 1048576.0) + " MB/s"
    }

    /** Waktu berjalan dalam format mm:ss. */
    private fun formatWaktu(ms: Long): String {
        val total = ms / 1000
        return String.format(Locale.ROOT, "%02d:%02d", total / 60, total % 60)
    }

    /** Alasan satu file gagal, dipakai di baris "gagal: ...". Artinya sama dengan ka_pesan_gagal di kirim_file_adb.sh. */
    private fun pesanGagal(alasan: AlasanGagal): String = when (alasan) {
        AlasanGagal.PUTUS -> tr(
            "sambungan ke hp penerima putus",
            "the connection to the receiving phone was lost"
        )
        AlasanGagal.BELUM_DIIZINKAN -> tr(
            "USB debugging belum diizinkan",
            "USB debugging was not allowed"
        )
        AlasanGagal.RUANG_PENUH -> tr(
            "hp penerima kehabisan ruang",
            "the receiving phone ran out of space"
        )
        AlasanGagal.GAGAL -> tr(
            "pengiriman gagal",
            "sending failed"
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

    /**
     * Tombol oranye dengan kilau putih yang berjalan, sama seperti tombol JALANKAN di ADB SIDELOAD.
     * Labelnya disimpan di [ctaOranyeLabel] supaya bisa diganti. Klik memanggil [aksiOranye].
     */
    private fun adbOrangeCta(label: String): FrameLayout {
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
            setOnClickListener { aksiOranye() }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            // Ikon kilat di kiri dan kanan tulisan, jaraknya 9 dp dari tulisan
            addView(
                AdbBoltView(this@KirimFileActivity, AdbColor.INK),
                LinearLayout.LayoutParams(dp(10), dp(12)).apply { marginEnd = dp(9) }
            )
            ctaOranyeLabel = textLine(label, 16f, color = AdbColor.INK).apply {
                typeface = Fonts.bold
                letterSpacing = 0.1f
            }
            addView(ctaOranyeLabel)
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
        // Isi log dipakai untuk mengatur posisi teks: rata atas atau rata bawah (lihat aturLogBawah)
        val isiLog = box.getChildAt(1) as ScrollView
        isiLog.isFillViewport = true
        logTeks = isiLog.getChildAt(0) as TextView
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
