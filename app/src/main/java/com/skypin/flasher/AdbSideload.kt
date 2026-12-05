package com.skypin.flasher

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbRequest
import android.os.Build
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeoutException

/** Gagal di protokol ADB atau saat transfer sideload. */
class AdbException(msg: String) : RuntimeException(msg)

/** Alasan pengiriman file ke hp penerima gagal. Menentukan pesan yang ditampilkan ke user. */
enum class AlasanGagal { PUTUS, BELUM_DIIZINKAN, RUANG_PENUH, GAGAL }

/** Pengiriman satu file gagal. [alasan] dipakai untuk memilih pesan yang ditampilkan. */
class AdbPushException(val alasan: AlasanGagal, pesan: String) : RuntimeException(pesan)

/** Hitungan satu sesi sideload jalur cepat. Hanya tersimpan di [AdbSideload.statistik], belum ditampilkan di layar. */
class StatistikSideload(val ukuranBlok: Int, val totalKirim: Long, val jumlahMinta: Int, val mintaUlang: Int)

// Kode perintah pesan ADB (teks ASCII dibaca sebagai little-endian)
private const val ADB_CNXN = 0x4e584e43
private const val ADB_OPEN = 0x4e45504f
private const val ADB_OKAY = 0x59414b4f
private const val ADB_CLSE = 0x45534c43
private const val ADB_WRTE = 0x45545257
private const val ADB_AUTH = 0x48545541
private const val ADB_VERSION = 0x01000000
private const val ADB_HOST_MAX = 256 * 1024
private const val ADB_MAX_IN = 256 * 1024
private const val ADB_MAX_WRITE = 64 * 1024
private const val ADB_LOCAL_ID = 1

/** Ukuran blok sideload, sama dengan adb resmi (64 KB). */
private const val SIDE_BLOCK = 64 * 1024

/** Batas tunggu pesan dari perangkat selama sideload. Setelah blok terakhir, Poco memverifikasi zip dulu dan bisa diam beberapa menit. */
private const val SIDE_WAIT_TIMEOUT = 30 * 60 * 1000

/**
 * Ukuran blok jalur sideload cepat, 1 MB. Hanya dipakai [AdbSideload.sideloadCepat]. Blok lebih besar berarti
 * lebih sedikit permintaan bolak-balik untuk tiap MB. Kalau hp penerima menolak ukuran ini, turunkan ke 256 KB.
 */
private const val SIDE_BLOK_CEPAT = 1024 * 1024

/** Potongan per pesan WRTE pada jalur cepat, 256 KB. Tetap dibatasi oleh batas data yang diumumkan hp penerima. */
private const val SIDE_POTONGAN_CEPAT = 256 * 1024
private val ADB_HOST_BANNER = "host::\u0000".toByteArray(Charsets.US_ASCII)
private val ADB_NO_DATA = ByteArray(0)

/** Jenis otorisasi ADB (arg0 pada pesan AUTH): tantangan, tanda, dan kunci publik. */
private const val AUTH_TOKEN = 1
private const val AUTH_SIGNATURE = 2
private const val AUTH_RSAPUBLICKEY = 3

/** Jeda cek ulang saat menunggu popup "Izinkan debugging USB" disetujui di hp penerima. */
private const val AUTH_POLL_MS = 1000

/** Ukuran data satu paket DATA pada layanan sync, sama dengan adb (64 KB). */
private const val SYNC_DATA_MAX = 64 * 1024

/**
 * Versi dan batas paket yang diumumkan saat KIRIM FILE, sama seperti adb modern (0x01000001 dan 1 MB).
 * Hanya dipakai di connectAuth. ADB SIDELOAD tetap memakai ADB_VERSION dan ADB_HOST_MAX.
 */
private const val ADB_VERSION_KIRIM = 0x01000001
private const val ADB_HOST_MAX_KIRIM = 1024 * 1024

/** Potongan USB saat KIRIM FILE, 16 KB seperti batas bulkTransfer. Hanya dipakai PengirimKirim. */
private const val KIRIM_POTONGAN = 16 * 1024

/**
 * Jumlah potongan USB yang boleh antre sekaligus saat KIRIM FILE. 64 x 16 KB = 1 MB, sama dengan satu WRTE penuh,
 * jadi USB tetap terisi selagi file berikutnya dibaca. Hanya dipakai PengirimKirim.
 */
private const val KIRIM_ANTRE = 64

/** Batas tunggu balasan USB saat KIRIM FILE, sama dengan DATA_TIMEOUT (60 detik). Lewat dari ini, pengiriman dianggap gagal. */
private const val KIRIM_BATAS_USB_MS = 60_000L

/**
 * Keinginan ukuran jendela kirim (ASB) saat membuka layanan sync, dikirim lewat arg1 pada OPEN. Sama dengan contoh di
 * dokumen delayed ACK adb (1 MiB). Hp yang tidak mengenal fitur ini menutup layanan sync, lalu KIRIM FILE memakai cara biasa.
 */
private const val KIRIM_JENDELA_TERTUNDA = 1024 * 1024

/** Ukuran WRTE saat balasan tertunda aktif. Lebih kecil dari 1 MB supaya beberapa WRTE muat di dalam jendela sekaligus. */
private const val KIRIM_WRTE_TERTUNDA = 256 * 1024

/**
 * Protokol ADB sideload di atas USB bulk. Satu objek = satu sesi koneksi.
 * Pesan ADB: header 24 byte (perintah, arg0, arg1, panjang, checksum, magic) lalu data.
 * Recovery meminta blok dengan nomor 8 digit, Flashmate mengirim isi blok itu,
 * dan "DONEDONE" menandai transfer selesai.
 */
class AdbSideload(private val conn: UsbDeviceConnection, private val iface: UsbInterface) {

    private class Msg(val cmd: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    /**
     * Pengirim USB khusus KIRIM FILE. Data dikirim lewat beberapa UsbRequest sekaligus, sedangkan bulkTransfer
     * menunggu tiap potongan 16 KB selesai dulu sebelum mengirim yang berikutnya. ADB SIDELOAD tidak memakai kelas ini.
     * Satu pengirim dibuat untuk satu pushFile dan wajib ditutup dengan [tutup].
     */
    private class PengirimKirim(private val conn: UsbDeviceConnection, private val ep: UsbEndpoint) {
        private val permintaan = Array(KIRIM_ANTRE) { UsbRequest() }
        private val penyangga = Array(KIRIM_ANTRE) { ByteBuffer.allocateDirect(KIRIM_POTONGAN) }
        private val cadangan = ByteArray(KIRIM_POTONGAN)

        /**
         * False jika UsbRequest tidak bisa dipakai di perangkat ini. Lalu KIRIM FILE kembali ke bulkTransfer.
         * requestWait dengan batas tunggu baru ada sejak Android 8.0 (API 26). Di versi lebih lama, bulkTransfer dipakai
         * karena jalur itu juga punya batas tunggu.
         */
        private val siap: Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && permintaan.all { it.initialize(conn, ep) }

        /** Slot yang tidak sedang dipakai USB, dan slot yang sedang antre urut kirim. */
        private val bebas = mutableListOf<Int>().apply { if (siap) addAll(permintaan.indices) }
        private val berjalan = mutableListOf<Int>()

        /** Diisi true setelah perangkat tidak merespons. Pengiriman berikutnya langsung gagal tanpa menunggu lagi. */
        private var rusak = false

        /** Mengantrikan [len] byte dari [src] mulai [off]. Kembali setelah semua byte masuk antrean, hanya menunggu jika slot penuh. */
        fun kirim(src: ByteArray, off: Int, len: Int) {
            if (!siap) {
                kirimLama(src, off, len)
                return
            }
            if (rusak) throw AdbPushException(AlasanGagal.PUTUS, pesanPutus())
            var sudah = 0
            while (sudah < len) {
                if (bebas.isEmpty()) tungguSatu()
                val s = bebas.removeAt(bebas.lastIndex)
                val n = minOf(KIRIM_POTONGAN, len - sudah)
                val b = penyangga[s]
                b.clear()
                b.put(src, off + sudah, n)
                b.flip()
                if (!permintaan[s].queue(b)) {
                    bebas.add(s)
                    throw AdbPushException(
                        AlasanGagal.PUTUS,
                        tr("USB putus saat mengirim ke perangkat.", "USB disconnected while sending to the device.")
                    )
                }
                berjalan.add(s)
                sudah += n
            }
        }

        /**
         * Menunggu semua potongan yang masih antre, lalu menutup UsbRequest. Aman dipanggil walau pengiriman sudah gagal.
         * Jika perangkat sudah tidak merespons, tidak menunggu lagi: potongan yang masih antre hanya dibatalkan.
         */
        fun tutup() {
            if (!rusak) runCatching { while (berjalan.isNotEmpty()) tungguSatu() }
            for (s in berjalan) runCatching { permintaan[s].cancel() }
            // Potongan yang dibatalkan dibaca balik sebentar, supaya tidak ada yang masih tercatat di USB saat ditutup
            repeat(3) {
                if (berjalan.isNotEmpty()) runCatching { tungguBatal() }
            }
            for (r in permintaan) runCatching { r.close() }
        }

        /**
         * Menunggu satu potongan selesai, lalu mengembalikan slotnya ke daftar bebas.
         * Jika tidak ada balasan dalam [KIRIM_BATAS_USB_MS], perangkat dianggap tidak merespons dan pengiriman dihentikan.
         */
        private fun tungguSatu() {
            if (rusak) throw AdbPushException(AlasanGagal.PUTUS, pesanPutus())
            val hasil = bacaUsb(KIRIM_BATAS_USB_MS)
            if (hasil == null) {
                rusak = true
                throw AdbPushException(AlasanGagal.PUTUS, pesanPutus())
            }
            val s = permintaan.indexOfFirst { it === hasil }
            if (s < 0 || !berjalan.remove(s)) {
                throw AdbPushException(AlasanGagal.GAGAL, tr("Balasan USB tidak dikenal.", "Unknown USB reply."))
            }
            bebas.add(s)
        }

        /** Membaca satu balasan USB dengan batas [batasMs]. Mengembalikan null jika waktu habis atau terjadi error. */
        private fun bacaUsb(batasMs: Long): UsbRequest? =
            try {
                conn.requestWait(batasMs)
            } catch (e: TimeoutException) {
                null
            }

        /** Membaca balik potongan yang sudah dibatalkan, paling lama 1 detik. */
        private fun tungguBatal() {
            val hasil = bacaUsb(1000L) ?: return
            val s = permintaan.indexOfFirst { it === hasil }
            if (s >= 0) berjalan.remove(s)
        }

        private fun pesanPutus(): String =
            tr("USB putus atau hp penerima tidak merespons.", "USB disconnected or the receiving phone is not responding.")

        /** Jalur cadangan: bulkTransfer per potongan 16 KB, sama seperti cara lama. */
        private fun kirimLama(src: ByteArray, off: Int, len: Int) {
            var sudah = 0
            while (sudah < len) {
                val n = minOf(KIRIM_POTONGAN, len - sudah)
                System.arraycopy(src, off + sudah, cadangan, 0, n)
                val r = conn.bulkTransfer(ep, cadangan, n, DATA_TIMEOUT)
                if (r != n) {
                    throw AdbPushException(
                        AlasanGagal.PUTUS,
                        tr("Gagal kirim ke perangkat ($r dari $n byte). USB putus?",
                            "Failed to send to the device ($r of $n bytes). Is USB disconnected?")
                    )
                }
                sudah += n
            }
        }
    }

    private val epIn: UsbEndpoint
    private val epOut: UsbEndpoint
    private val scratch = ByteArray(CHUNK)
    private val queue = java.util.ArrayDeque<Msg>()
    private var peerMaxData = 4096
    private var connected = false

    /** Id stream sync yang dipakai berikutnya. Tiap file membuka stream baru. */
    private var syncId = 0

    /** Diisi true saat perangkat membalas "OKAY" untuk satu file. */
    private var syncSelesai = false

    /** Diisi true saat pesan WRTE KIRIM FILE sudah dikirim, sedangkan OKAY-nya belum diterima. */
    private var okayTertunda = false

    /** Penampung KIRIM FILE: paket sync digabung di sini sampai penuh, lalu dikirim sebagai satu WRTE. Hanya KIRIM FILE. */
    private var wadahKirim = ByteArray(0)

    /** Jumlah byte yang sudah terisi di [wadahKirim]. */
    private var isiWadahKirim = 0

    /** Diisi true jika hp penerima menyetujui balasan tertunda untuk layanan sync. Hanya KIRIM FILE. */
    private var asbAktif = false

    /** Sisa byte yang boleh dikirim sebelum menunggu OKAY (available send bytes). Hanya dipakai saat [asbAktif]. */
    private var asb = 0

    /** Codename perangkat dari pesan koneksi. Kosong jika pesan tidak memuatnya. */
    var codename = ""
        private set

    init {
        var i: UsbEndpoint? = null
        var o: UsbEndpoint? = null
        for (k in 0 until iface.endpointCount) {
            val ep = iface.getEndpoint(k)
            if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
            if (ep.direction == UsbConstants.USB_DIR_IN) {
                i = ep
            } else {
                o = ep
            }
        }
        if (i == null || o == null) {
            throw AdbException(tr("Interface ADB tidak punya endpoint bulk", "ADB interface has no bulk endpoints"))
        }
        epIn = i
        epOut = o
        if (!conn.claimInterface(iface, true)) {
            throw AdbException(tr("Gagal mengklaim interface USB", "Failed to claim USB interface"))
        }
    }

    fun close() {
        runCatching { conn.releaseInterface(iface) }
        conn.close()
    }

    /** Jabat tangan awal: kirim CNXN lalu tunggu balasan. Tidak mengirim data apa pun. Codename dibaca dari balasan. */
    fun connect() {
        queue.clear()
        writeMsg(ADB_CNXN, ADB_VERSION, ADB_HOST_MAX, ADB_HOST_BANNER, 0, ADB_HOST_BANNER.size)
        while (true) {
            val m = readMsg(READ_TIMEOUT)
            if (m.cmd == ADB_CNXN) {
                peerMaxData = if (m.arg1 > 0) m.arg1 else 4096
                codename = codenameFrom(String(m.data, Charsets.US_ASCII))
                connected = true
                return
            }
            if (m.cmd == ADB_AUTH) {
                throw AdbException(
                    tr("Perangkat meminta otorisasi ADB. Sideload tidak bisa dilanjutkan.",
                        "The device asked for ADB authorization. Sideload cannot continue.")
                )
            }
        }
    }

    /**
     * Mengirim file berukuran [size] ke recovery.
     * [readAt] membaca [len] byte mulai dari [offset] file ke [dst], lalu mengembalikan jumlah byte yang terbaca.
     * [onProgress] dipanggil dengan jumlah byte yang sudah terkirim. Jika [connect] belum dipanggil, fungsi ini memanggilnya sendiri.
     */
    fun sideload(size: Long, readAt: (Long, ByteArray, Int) -> Int, onProgress: (Long) -> Unit) {
        if (size <= 0L) {
            throw AdbException(
                tr("Ukuran zip tidak valid (file kosong).",
                    "The zip size is not valid (empty file).")
            )
        }
        if (!connected) connect()
        val remoteId = openService(size)
        val block = ByteArray(SIDE_BLOCK)
        while (true) {
            val m = readMsg(SIDE_WAIT_TIMEOUT)
            when (m.cmd) {
                ADB_WRTE -> {
                    // Setiap pesan dari perangkat harus dibalas OKAY
                    writeMsg(ADB_OKAY, ADB_LOCAL_ID, remoteId)
                    val text = String(m.data, Charsets.US_ASCII)
                        .trim { it == '\u0000' || it == ' ' || it == '\n' || it == '\r' }
                    if (text == "DONEDONE") {
                        writeMsg(ADB_CLSE, ADB_LOCAL_ID, remoteId)
                        return
                    }
                    if (text == "FAILFAIL") {
                        throw AdbException(tr("Recovery membatalkan sideload.", "Recovery cancelled the sideload."))
                    }
                    val index = text.toIntOrNull()
                        ?: throw AdbException(tr("Permintaan blok tidak dikenal: $text", "The unknown block request: $text"))
                    val offset = index.toLong() * SIDE_BLOCK
                    if (index < 0 || offset >= size) {
                        throw AdbException(
                            tr("Perangkat meminta blok di luar ukuran file.",
                                "The device asked for a block past the end of the file.")
                        )
                    }
                    val len = minOf(SIDE_BLOCK.toLong(), size - offset).toInt()
                    if (readAt(offset, block, len) != len) {
                        throw AdbException(tr("Gagal membaca zip pada blok $index.", "Failed to read the zip at block $index."))
                    }
                    sendBlock(remoteId, block, len)
                    onProgress(offset + len)
                }
                ADB_CLSE -> throw AdbException(
                    tr("Perangkat menutup koneksi sebelum transfer selesai.",
                        "The device closed the connection before the transfer finished.")
                )
                ADB_AUTH -> throw AdbException(
                    tr("Perangkat meminta otorisasi ADB. Sideload tidak bisa dilanjutkan.",
                        "The device asked for ADB authorization. Sideload cannot continue.")
                )
                else -> Unit
            }
        }
    }

    /** Hitungan sesi sideload jalur cepat terakhir. Null sebelum sesi pertama. */
    var statistik: StatistikSideload? = null
        private set

    /**
     * Jalur sideload yang lebih cepat. [sideload] tidak diubah dan tetap ada. Bedanya: blok [SIDE_BLOK_CEPAT]
     * dan potongan [SIDE_POTONGAN_CEPAT] per pesan, serta blok berikutnya dibaca di latar belakang selagi blok
     * sekarang dikirim. Protokolnya sama: recovery tetap meminta blok dengan nomor 8 digit.
     * Catatan: sumber recovery versi lama menghitung blok terakhir dengan 32 bit, jadi file di atas 4 GB perlu diuji di hp penerima.
     */
    fun sideloadCepat(size: Long, readAt: (Long, ByteArray, Int) -> Int, onProgress: (Long) -> Unit) {
        if (size <= 0L) {
            throw AdbException(
                tr("Ukuran zip tidak valid (file kosong).",
                    "The zip size is not valid (empty file).")
            )
        }
        if (!connected) connect()
        val remoteId = bukaLayananCepat(size)
        val pembaca = Executors.newSingleThreadExecutor()
        var aktif = ByteArray(SIDE_BLOK_CEPAT)     // blok yang sedang dikirim
        var cadangan = ByteArray(SIDE_BLOK_CEPAT)  // tujuan pembacaan blok berikutnya
        var baca: Future<Int>? = null              // pembacaan blok berikutnya yang sedang berjalan
        var bacaIndex = -1
        var totalKirim = 0L
        var jumlahMinta = 0
        var mintaUlang = 0
        var indexTertinggi = -1
        try {
            while (true) {
                val m = readMsg(SIDE_WAIT_TIMEOUT)
                when (m.cmd) {
                    ADB_WRTE -> {
                        // Setiap pesan dari perangkat harus dibalas OKAY
                        writeMsg(ADB_OKAY, ADB_LOCAL_ID, remoteId)
                        val text = String(m.data, Charsets.US_ASCII)
                            .trim { it == '\u0000' || it == ' ' || it == '\n' || it == '\r' }
                        if (text == "DONEDONE") {
                            writeMsg(ADB_CLSE, ADB_LOCAL_ID, remoteId)
                            return
                        }
                        if (text == "FAILFAIL") {
                            throw AdbException(tr("Recovery membatalkan sideload.", "Recovery cancelled the sideload."))
                        }
                        val index = text.toIntOrNull()
                            ?: throw AdbException(tr("Permintaan blok tidak dikenal: $text", "The unknown block request: $text"))
                        val offset = index.toLong() * SIDE_BLOK_CEPAT
                        if (index < 0 || offset >= size) {
                            throw AdbException(
                                tr("Perangkat meminta blok di luar ukuran file.",
                                    "The device asked for a block past the end of the file.")
                            )
                        }
                        val len = minOf(SIDE_BLOK_CEPAT.toLong(), size - offset).toInt()
                        jumlahMinta++
                        if (index <= indexTertinggi) {
                            mintaUlang++
                        } else {
                            indexTertinggi = index
                        }

                        // Kalau blok ini sudah dibaca di latar belakang, pakai hasilnya. Kalau tidak, baca sekarang.
                        val siap = baca
                        if (siap != null && bacaIndex == index) {
                            if (ambilBacaan(siap) != len) throw bacaGagal(index)
                            baca = null
                            val tukar = aktif
                            aktif = cadangan
                            cadangan = tukar
                        } else {
                            if (siap != null) ambilBacaan(siap)
                            baca = null
                            if (readAt(offset, aktif, len) != len) throw bacaGagal(index)
                        }

                        // Baca blok berikutnya di latar belakang selagi blok ini dikirim
                        val offsetBerikut = offset + len
                        if (offsetBerikut < size) {
                            val lenBerikut = minOf(SIDE_BLOK_CEPAT.toLong(), size - offsetBerikut).toInt()
                            val tujuan = cadangan
                            bacaIndex = index + 1
                            baca = pembaca.submit(Callable { readAt(offsetBerikut, tujuan, lenBerikut) })
                        }
                        kirimBlokCepat(remoteId, aktif, len)
                        totalKirim += len
                        onProgress(offsetBerikut)
                    }
                    ADB_CLSE -> throw AdbException(
                        tr("Perangkat menutup koneksi sebelum transfer selesai.",
                            "The device closed the connection before the transfer finished.")
                    )
                    ADB_AUTH -> throw AdbException(
                        tr("Perangkat meminta otorisasi ADB. Sideload tidak bisa dilanjutkan.",
                            "The device asked for ADB authorization. Sideload cannot continue.")
                    )
                    else -> Unit
                }
            }
        } finally {
            // Tunggu pembacaan yang masih berjalan selesai, supaya tidak ada yang membaca file setelah fungsi ini selesai
            baca?.let { runCatching { it.get() } }
            pembaca.shutdown()
            statistik = StatistikSideload(SIDE_BLOK_CEPAT, totalKirim, jumlahMinta, mintaUlang)
        }
    }

    /** Membuka layanan sideload-host dengan ukuran blok jalur cepat. Isinya sama dengan [openService], hanya ukuran bloknya berbeda. */
    private fun bukaLayananCepat(size: Long): Int {
        val svc = "sideload-host:$size:$SIDE_BLOK_CEPAT\u0000".toByteArray(Charsets.US_ASCII)
        writeMsg(ADB_OPEN, ADB_LOCAL_ID, 0, svc, 0, svc.size)
        while (true) {
            val m = readWire(READ_TIMEOUT)
            if (m.cmd == ADB_OKAY && m.arg1 == ADB_LOCAL_ID) return m.arg0
            if (m.cmd == ADB_CLSE) {
                throw AdbException(
                    tr("Recovery menolak sideload. Pastikan hp target di recovery dan sudah memilih Apply from ADB.",
                        "Recovery refused sideload. Make sure the target is in recovery and Apply from ADB is selected.")
                )
            }
        }
    }

    /** Mengirim satu blok jalur cepat dalam potongan [SIDE_POTONGAN_CEPAT], tapi tidak melebihi batas data hp penerima. */
    private fun kirimBlokCepat(remoteId: Int, data: ByteArray, len: Int) {
        val potongan = minOf(peerMaxData, SIDE_POTONGAN_CEPAT)
        var off = 0
        while (off < len) {
            val n = minOf(potongan, len - off)
            writeMsg(ADB_WRTE, ADB_LOCAL_ID, remoteId, data, off, n)
            waitOkay()
            off += n
        }
    }

    /** Mengambil hasil pembacaan di latar belakang. Error dari pembacaan dilempar lagi apa adanya. */
    private fun ambilBacaan(f: Future<Int>): Int =
        try {
            f.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }

    private fun bacaGagal(index: Int) = AdbException(
        tr("Gagal membaca zip pada blok $index.", "Failed to read the zip at block $index.")
    )

    /**
     * Jabat tangan ADB dengan kunci Flashmate, dipakai KIRIM FILE. Jika hp penerima belum mengenal kunci ini,
     * hp itu menampilkan popup "Izinkan debugging USB" dan menunggu disetujui, paling lama [tungguMs] ms.
     * Mengembalikan true jika tersambung, false jika waktu habis. Fungsi [connect] tidak diubah.
     */
    fun connectAuth(kunci: AdbKey, tungguMs: Int): Boolean {
        queue.clear()
        writeMsg(ADB_CNXN, ADB_VERSION_KIRIM, ADB_HOST_MAX_KIRIM, ADB_HOST_BANNER, 0, ADB_HOST_BANNER.size)
        val batas = System.currentTimeMillis() + tungguMs
        var tantangan = 0
        while (true) {
            val sisa = batas - System.currentTimeMillis()
            if (sisa <= 0L) return false
            val m = bacaAtauNull(minOf(sisa, AUTH_POLL_MS.toLong()).toInt()) ?: continue
            if (m.cmd == ADB_CNXN) {
                peerMaxData = if (m.arg1 > 0) m.arg1 else 4096
                codename = codenameFrom(String(m.data, Charsets.US_ASCII))
                connected = true
                return true
            }
            if (m.cmd == ADB_AUTH && m.arg0 == AUTH_TOKEN) {
                // Tantangan pertama dijawab dengan tanda. Jika ditolak, perangkat meminta lagi, lalu kunci publik dikirim.
                if (tantangan == 0) {
                    val tanda = kunci.tanda(m.data)
                    writeMsg(ADB_AUTH, AUTH_SIGNATURE, 0, tanda, 0, tanda.size)
                } else {
                    val publik = kunci.kunciPublik()
                    writeMsg(ADB_AUTH, AUTH_RSAPUBLICKEY, 0, publik, 0, publik.size)
                }
                tantangan++
            }
        }
    }

    /**
     * Mengirim satu file ke [tujuan] di hp penerima lewat layanan sync, sama seperti adb push -Z.
     * [mode] izin file (33188 = 0644), [mtime] waktu ubah dalam detik, [isi] isi file.
     * [onProgress] dipanggil dengan jumlah byte yang sudah terkirim. Kegagalan dilaporkan lewat [AdbPushException].
     */
    fun pushFile(tujuan: String, mode: Int, mtime: Long, isi: InputStream, onProgress: (Long) -> Unit) {
        var localId = ++syncId
        val spec = "$tujuan,$mode".toByteArray(Charsets.UTF_8)
        if (spec.size > SYNC_DATA_MAX) {
            throw AdbPushException(AlasanGagal.GAGAL, tr("Nama file terlalu panjang.", "The file name is too long."))
        }
        syncSelesai = false
        okayTertunda = false
        asbAktif = false
        asb = 0
        isiWadahKirim = 0
        var remoteId = 0
        val pengirim = PengirimKirim(conn, epOut)
        try {
            remoteId = syncOpen(pengirim, localId, minta = true)
            if (remoteId == 0) {
                // Hp penerima menolak balasan tertunda. Layanan sync dibuka ulang dengan cara biasa, memakai id baru.
                localId = ++syncId
                remoteId = syncOpen(pengirim, localId, minta = false)
            }
            // Ukuran WRTE mengikuti batas hp penerima, paling besar 1 MB. Saat balasan tertunda, dibuat lebih kecil.
            val ukuranWrte = if (asbAktif) KIRIM_WRTE_TERTUNDA else ADB_HOST_MAX_KIRIM
            wadahKirim = ByteArray(minOf(peerMaxData, ukuranWrte))
            val buf = ByteArray(8 + SYNC_DATA_MAX)
            // Permintaan SEND: "SEND", panjang, lalu "tujuan,mode"
            syncHeader(buf, "SEND", spec.size)
            spec.copyInto(buf, 8)
            tulisWadah(pengirim, localId, remoteId, buf, 8 + spec.size)
            // Isi file dikirim per paket DATA, lalu DONE membawa waktu ubah.
            // Paket-paket digabung dulu sampai satu WRTE penuh (seperti adb), baru dikirim sekali.
            // Selagi WRTE sebelumnya masih dikirim lewat USB, potongan file berikutnya sudah dibaca.
            var terkirim = 0L
            var n = bacaPenuh(isi, buf, 8, SYNC_DATA_MAX)
            while (n > 0) {
                syncHeader(buf, "DATA", n)
                tulisWadah(pengirim, localId, remoteId, buf, 8 + n)
                terkirim += n
                onProgress(terkirim)
                n = bacaPenuh(isi, buf, 8, SYNC_DATA_MAX)
            }
            syncHeader(buf, "DONE", mtime.toInt())
            tulisWadah(pengirim, localId, remoteId, buf, 8)
            kirimWadah(pengirim, localId, remoteId)
            // Dengan balasan tertunda, OKAY yang masih tersisa dibaca bersama balasan akhir di syncTungguJawaban
            if (!asbAktif) syncTungguOkay(pengirim, localId, remoteId)
            syncTungguJawaban(pengirim, localId, remoteId)
        } catch (e: AdbException) {
            throw AdbPushException(AlasanGagal.PUTUS, e.message ?: "")
        } catch (e: IOException) {
            throw AdbPushException(AlasanGagal.GAGAL, e.message ?: "")
        } finally {
            if (remoteId != 0) runCatching { kirimMsg(pengirim, ADB_CLSE, localId, remoteId) }
            pengirim.tutup()
        }
    }

    /**
     * Membuka layanan "sync:". Mengembalikan id perangkat untuk pesan berikutnya. Jika [minta] true, OPEN membawa
     * keinginan balasan tertunda. OKAY yang berisi 4 byte berarti hp setuju dan angka itu jadi ASB awal. Jika hp
     * menolak dengan CLSE, fungsi ini mengembalikan 0 supaya pemanggil membuka ulang tanpa keinginan itu.
     */
    private fun syncOpen(pengirim: PengirimKirim, localId: Int, minta: Boolean): Int {
        val svc = "sync:\u0000".toByteArray(Charsets.US_ASCII)
        kirimMsg(pengirim, ADB_OPEN, localId, if (minta) KIRIM_JENDELA_TERTUNDA else 0, svc, 0, svc.size)
        while (true) {
            val m = syncBaca(localId)
            if (m.cmd == ADB_OKAY) {
                // OKAY tanpa isi 4 byte berarti cara biasa, dengan atau tanpa keinginan tadi
                val setuju = minta && m.data.size == 4
                asb = if (setuju) bacaAngka(m.data) else 0
                asbAktif = setuju && asb > 0
                return m.arg0
            }
            if (m.cmd == ADB_CLSE) {
                if (minta) return 0
                throw AdbPushException(
                    AlasanGagal.GAGAL,
                    tr("Layanan sync ditolak perangkat.", "The sync service was refused by the device.")
                )
            }
        }
    }

    /**
     * Menambahkan [len] byte dari awal [data] ke penampung KIRIM FILE. Penampung yang penuh langsung dikirim
     * sebagai satu WRTE. Paket DATA boleh terbagi dua WRTE, karena layanan sync membaca isinya sebagai aliran.
     */
    private fun tulisWadah(pengirim: PengirimKirim, localId: Int, remoteId: Int, data: ByteArray, len: Int) {
        var posisi = 0
        while (posisi < len) {
            val n = minOf(len - posisi, wadahKirim.size - isiWadahKirim)
            data.copyInto(wadahKirim, isiWadahKirim, posisi, posisi + n)
            isiWadahKirim += n
            posisi += n
            if (isiWadahKirim == wadahKirim.size) kirimWadah(pengirim, localId, remoteId)
        }
    }

    /**
     * Mengirim isi penampung sebagai satu WRTE, lalu mengosongkannya. Tanpa balasan tertunda, OKAY pesan sebelumnya
     * ditunggu dulu, karena protokol ADB hanya menerima satu WRTE sebelum dibalas OKAY. Dengan balasan tertunda,
     * WRTE terus dikirim selama ASB masih positif. Checksum dihitung sebelum menunggu,
     * supaya USB tidak ikut menunggu perhitungan itu. Hanya untuk KIRIM FILE.
     */
    private fun kirimWadah(pengirim: PengirimKirim, localId: Int, remoteId: Int) {
        if (isiWadahKirim == 0) return
        val sum = checksum(wadahKirim, 0, isiWadahKirim)
        if (asbAktif) {
            while (asb <= 0) syncTungguSatu(pengirim, localId, remoteId)
            asb -= isiWadahKirim
        } else if (okayTertunda) {
            syncTungguOkay(pengirim, localId, remoteId)
        }
        kirimMsg(pengirim, ADB_WRTE, localId, remoteId, wadahKirim, 0, isiWadahKirim, sum)
        okayTertunda = true
        isiWadahKirim = 0
    }

    /**
     * Sama seperti writeMsg, tetapi isinya lewat [pengirim] dan tidak menunggu tiap potongan selesai. Hanya untuk KIRIM FILE.
     * [sum] adalah checksum data yang sudah dihitung. Jika tidak diisi, checksum dihitung di sini.
     */
    private fun kirimMsg(pengirim: PengirimKirim, cmd: Int, arg0: Int, arg1: Int, data: ByteArray = ADB_NO_DATA, off: Int = 0, len: Int = 0, sum: Int = checksum(data, off, len)) {
        val h = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        h.putInt(cmd).putInt(arg0).putInt(arg1).putInt(len).putInt(sum).putInt(cmd xor -1)
        pengirim.kirim(h.array(), 0, 24)
        if (len > 0) pengirim.kirim(data, off, len)
    }

    /** Menunggu OKAY untuk pesan WRTE kita. Jika perangkat lebih dulu mengirim FAIL, langsung dilaporkan. */
    private fun syncTungguOkay(pengirim: PengirimKirim, localId: Int, remoteId: Int) {
        while (true) {
            val m = syncBaca(localId)
            if (m.cmd == ADB_OKAY) {
                okayTertunda = false
                return
            }
            if (m.cmd == ADB_WRTE) {
                akuiWrte(pengirim, localId, remoteId, m)
                syncCekBalasan(m.data)
            } else if (m.cmd == ADB_CLSE) {
                throw AdbPushException(
                    AlasanGagal.GAGAL,
                    tr("Layanan sync ditutup perangkat.", "The device closed the sync service.")
                )
            }
        }
    }

    /** Menunggu balasan akhir setelah DONE. "OKAY" berarti file tersimpan, "FAIL" berarti gagal. */
    private fun syncTungguJawaban(pengirim: PengirimKirim, localId: Int, remoteId: Int) {
        while (!syncSelesai) {
            val m = syncBaca(localId)
            if (m.cmd == ADB_WRTE) {
                akuiWrte(pengirim, localId, remoteId, m)
                syncCekBalasan(m.data)
            } else if (m.cmd == ADB_CLSE) {
                throw AdbPushException(
                    AlasanGagal.GAGAL,
                    tr("Perangkat menutup layanan sync sebelum selesai.",
                        "The device closed the sync service before it finished.")
                )
            }
        }
    }

    /**
     * Membaca satu pesan saat ASB sudah habis (balasan tertunda). OKAY menambah ASB sesuai isinya, WRTE dibalas lalu dicek.
     * OKAY tanpa isi 4 byte dianggap tidak dikenal, karena jumlah jendelanya tidak bisa dihitung. Hanya untuk KIRIM FILE.
     */
    private fun syncTungguSatu(pengirim: PengirimKirim, localId: Int, remoteId: Int) {
        val m = syncBaca(localId)
        when (m.cmd) {
            ADB_OKAY -> {
                if (m.data.size != 4) {
                    throw AdbPushException(AlasanGagal.GAGAL, tr("Balasan USB tidak dikenal.", "Unknown USB reply."))
                }
                asb += bacaAngka(m.data)
            }
            ADB_WRTE -> {
                akuiWrte(pengirim, localId, remoteId, m)
                syncCekBalasan(m.data)
            }
            ADB_CLSE -> throw AdbPushException(
                AlasanGagal.GAGAL,
                tr("Layanan sync ditutup perangkat.", "The device closed the sync service.")
            )
        }
    }

    /**
     * Membalas WRTE dari perangkat dengan OKAY. Saat balasan tertunda, OKAY membawa jumlah byte yang diterima dari WRTE itu.
     * Hanya untuk KIRIM FILE.
     */
    private fun akuiWrte(pengirim: PengirimKirim, localId: Int, remoteId: Int, m: Msg) {
        if (asbAktif) {
            val terima = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(m.data.size).array()
            kirimMsg(pengirim, ADB_OKAY, localId, remoteId, terima, 0, terima.size)
        } else {
            kirimMsg(pengirim, ADB_OKAY, localId, remoteId)
        }
    }

    /** Membaca angka 32-bit little-endian dari 4 byte pertama [data]. */
    private fun bacaAngka(data: ByteArray): Int = ByteBuffer.wrap(data, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int

    /** Membaca balasan sync. "OKAY" menandai sukses, "FAIL" dilempar sebagai [AdbPushException], data lain diabaikan. */
    private fun syncCekBalasan(data: ByteArray) {
        if (data.size < 4) return
        val kode = String(data, 0, 4, Charsets.US_ASCII)
        if (kode == "OKAY") {
            syncSelesai = true
            return
        }
        if (kode != "FAIL") return
        val pesan = if (data.size >= 8) {
            val panjang = ByteBuffer.wrap(data, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            String(data, 8, panjang.coerceIn(0, data.size - 8), Charsets.UTF_8)
        } else {
            ""
        }
        val huruf = pesan.lowercase()
        val alasan = if (huruf.contains("no space") || huruf.contains("not enough")) {
            AlasanGagal.RUANG_PENUH
        } else {
            AlasanGagal.GAGAL
        }
        throw AdbPushException(alasan, pesan)
    }

    /** Pesan berikutnya yang ditujukan ke [localId]. Pesan sisa dari stream sebelumnya dibuang. */
    private fun syncBaca(localId: Int): Msg {
        while (true) {
            val m = readWire(DATA_TIMEOUT)
            if (m.cmd == ADB_AUTH) {
                throw AdbPushException(
                    AlasanGagal.BELUM_DIIZINKAN,
                    tr("Perangkat meminta otorisasi ADB lagi.", "The device asked for ADB authorization again.")
                )
            }
            if (m.arg1 == localId) return m
        }
    }

    /** Membaca satu pesan, atau null jika waktu tunggu habis. */
    private fun bacaAtauNull(timeout: Int): Msg? =
        try {
            readWire(timeout)
        } catch (e: AdbException) {
            null
        }

    /** Mengisi 8 byte pertama [dst]: id sync 4 huruf ASCII, lalu nilai 32-bit little-endian. */
    private fun syncHeader(dst: ByteArray, id: String, nilai: Int) {
        id.toByteArray(Charsets.US_ASCII).copyInto(dst, 0)
        ByteBuffer.wrap(dst, 4, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(nilai)
    }

    /** Membaca sampai [len] byte, atau sampai akhir file. Mengembalikan jumlah byte yang terbaca. */
    private fun bacaPenuh(isi: InputStream, dst: ByteArray, off: Int, len: Int): Int {
        var total = 0
        while (total < len) {
            val n = isi.read(dst, off + total, len - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    /** Mengambil codename dari teks pesan koneksi, misalnya "device::ro.product.device=malachite;...". */
    private fun codenameFrom(banner: String): String {
        val props = banner.substringAfter("::", banner).split(';')
        for (key in listOf("ro.product.device", "ro.product.name")) {
            val raw = props.firstOrNull { it.startsWith("$key=") }?.substringAfter('=') ?: ""
            val value = raw.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(32)
            if (value.isNotBlank()) return value
        }
        return ""
    }

    /** Membuka layanan sideload-host. Mengembalikan id perangkat untuk pesan berikutnya. */
    private fun openService(size: Long): Int {
        val svc = "sideload-host:$size:$SIDE_BLOCK\u0000".toByteArray(Charsets.US_ASCII)
        writeMsg(ADB_OPEN, ADB_LOCAL_ID, 0, svc, 0, svc.size)
        while (true) {
            val m = readWire(READ_TIMEOUT)
            if (m.cmd == ADB_OKAY && m.arg1 == ADB_LOCAL_ID) return m.arg0
            if (m.cmd == ADB_CLSE) {
                throw AdbException(
                    tr("Recovery menolak sideload. Pastikan hp target di recovery dan sudah memilih Apply from ADB.",
                        "Recovery refused sideload. Make sure the target is in recovery and Apply from ADB is selected.")
                )
            }
        }
    }

    /** Mengirim satu blok. Jika batas perangkat lebih kecil dari blok, blok dipecah dan tiap potongan menunggu OKAY. */
    private fun sendBlock(remoteId: Int, data: ByteArray, len: Int) {
        val piece = minOf(peerMaxData, ADB_MAX_WRITE)
        var off = 0
        while (off < len) {
            val n = minOf(piece, len - off)
            writeMsg(ADB_WRTE, ADB_LOCAL_ID, remoteId, data, off, n)
            waitOkay()
            off += n
        }
    }

    /** Menunggu OKAY untuk pesan yang kita kirim. Permintaan blok yang datang lebih dulu disimpan di antrean. */
    private fun waitOkay() {
        while (true) {
            val m = readWire(DATA_TIMEOUT)
            when (m.cmd) {
                ADB_OKAY -> return
                ADB_WRTE -> queue.addLast(m)
                ADB_CLSE -> throw AdbException(
                    tr("Perangkat menutup koneksi saat transfer.", "The device closed the connection during transfer.")
                )
                else -> Unit
            }
        }
    }

    private fun writeMsg(cmd: Int, arg0: Int, arg1: Int, data: ByteArray = ADB_NO_DATA, off: Int = 0, len: Int = 0) {
        val h = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        h.putInt(cmd).putInt(arg0).putInt(arg1).putInt(len).putInt(checksum(data, off, len)).putInt(cmd xor -1)
        bulkOut(h.array(), 0, 24)
        if (len > 0) bulkOut(data, off, len)
    }

    private fun readMsg(timeout: Int): Msg = queue.pollFirst() ?: readWire(timeout)

    private fun readWire(timeout: Int): Msg {
        val h = ByteArray(24)
        readExact(h, 24, timeout)
        val bb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = bb.getInt(0)
        val arg0 = bb.getInt(4)
        val arg1 = bb.getInt(8)
        val len = bb.getInt(12)
        val magic = bb.getInt(20)
        if (magic != (cmd xor -1)) {
            throw AdbException(tr("Pesan ADB rusak dari perangkat.", "The corrupt ADB message from the device."))
        }
        if (len < 0 || len > ADB_MAX_IN) {
            throw AdbException(tr("Panjang pesan ADB tidak valid.", "The invalid ADB message length."))
        }
        val data = ByteArray(len)
        if (len > 0) readExact(data, len, timeout)
        return Msg(cmd, arg0, arg1, data)
    }

    /** Kirim [len] byte dari [buf] mulai [off]. USB hanya menerima potongan kecil, jadi dibagi per [CHUNK]. */
    private fun bulkOut(buf: ByteArray, off: Int, len: Int) {
        var done = 0
        while (done < len) {
            val n = minOf(CHUNK, len - done)
            System.arraycopy(buf, off + done, scratch, 0, n)
            val r = conn.bulkTransfer(epOut, scratch, n, DATA_TIMEOUT)
            if (r != n) {
                throw AdbException(
                    tr("Gagal kirim ke perangkat ($r dari $n byte). USB putus?",
                        "Failed to send to the device ($r of $n bytes). Is USB disconnected?")
                )
            }
            done += n
        }
    }

    private fun readExact(dst: ByteArray, len: Int, timeout: Int) {
        var got = 0
        while (got < len) {
            val n = conn.bulkTransfer(epIn, scratch, minOf(CHUNK, len - got), timeout)
            if (n < 0) {
                throw AdbException(
                    tr("Tidak ada respon dari perangkat (timeout atau USB putus).",
                        "No response from the device (timeout or USB disconnected).")
                )
            }
            System.arraycopy(scratch, 0, dst, got, n)
            got += n
        }
    }

    /** Checksum pesan ADB: jumlah semua byte data. */
    private fun checksum(data: ByteArray, off: Int, len: Int): Int {
        var sum = 0
        for (i in off until off + len) sum += data[i].toInt() and 0xFF
        return sum
    }
}
