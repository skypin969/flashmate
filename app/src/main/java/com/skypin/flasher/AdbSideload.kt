package com.skypin.flasher

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Gagal di protokol ADB atau saat transfer sideload. */
class AdbException(msg: String) : RuntimeException(msg)

/** Alasan pengiriman file ke hp penerima gagal. Menentukan pesan yang ditampilkan ke user. */
enum class AlasanGagal { PUTUS, BELUM_DIIZINKAN, RUANG_PENUH, GAGAL }

/** Pengiriman satu file gagal. [alasan] dipakai untuk memilih pesan yang ditampilkan. */
class AdbPushException(val alasan: AlasanGagal, pesan: String) : RuntimeException(pesan)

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

/** Ukuran WRTE terbesar saat KIRIM FILE. Satu paket DATA (header 8 byte + 64 KB) dikirim dalam satu kali tunggu. */
private const val SYNC_PAKET_MAX = 8 + SYNC_DATA_MAX

/**
 * Protokol ADB sideload di atas USB bulk. Satu objek = satu sesi koneksi.
 * Pesan ADB: header 24 byte (perintah, arg0, arg1, panjang, checksum, magic) lalu data.
 * Recovery meminta blok dengan nomor 8 digit, Flashmate mengirim isi blok itu,
 * dan "DONEDONE" menandai transfer selesai.
 */
class AdbSideload(private val conn: UsbDeviceConnection, private val iface: UsbInterface) {

    private class Msg(val cmd: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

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
        val localId = ++syncId
        val spec = "$tujuan,$mode".toByteArray(Charsets.UTF_8)
        if (spec.size > SYNC_DATA_MAX) {
            throw AdbPushException(AlasanGagal.GAGAL, tr("Nama file terlalu panjang.", "The file name is too long."))
        }
        syncSelesai = false
        var remoteId = 0
        try {
            remoteId = syncOpen(localId)
            val buf = ByteArray(8 + SYNC_DATA_MAX)
            // Permintaan SEND: "SEND", panjang, lalu "tujuan,mode"
            syncHeader(buf, "SEND", spec.size)
            spec.copyInto(buf, 8)
            syncKirim(localId, remoteId, buf, 8 + spec.size)
            // Isi file dikirim per paket DATA, lalu DONE membawa waktu ubah
            var terkirim = 0L
            while (true) {
                val n = bacaPenuh(isi, buf, 8, SYNC_DATA_MAX)
                if (n == 0) break
                syncHeader(buf, "DATA", n)
                syncKirim(localId, remoteId, buf, 8 + n)
                terkirim += n
                onProgress(terkirim)
            }
            syncHeader(buf, "DONE", mtime.toInt())
            syncKirim(localId, remoteId, buf, 8)
            syncTungguJawaban(localId, remoteId)
        } catch (e: AdbException) {
            throw AdbPushException(AlasanGagal.PUTUS, e.message ?: "")
        } catch (e: IOException) {
            throw AdbPushException(AlasanGagal.GAGAL, e.message ?: "")
        } finally {
            if (remoteId != 0) runCatching { writeMsg(ADB_CLSE, localId, remoteId) }
        }
    }

    /** Membuka layanan "sync:". Mengembalikan id perangkat untuk pesan berikutnya. */
    private fun syncOpen(localId: Int): Int {
        val svc = "sync:\u0000".toByteArray(Charsets.US_ASCII)
        writeMsg(ADB_OPEN, localId, 0, svc, 0, svc.size)
        while (true) {
            val m = syncBaca(localId)
            if (m.cmd == ADB_OKAY) return m.arg0
            if (m.cmd == ADB_CLSE) {
                throw AdbPushException(
                    AlasanGagal.GAGAL,
                    tr("Layanan sync ditolak perangkat.", "The sync service was refused by the device.")
                )
            }
        }
    }

    /** Mengirim [len] byte dari [data] sebagai pesan WRTE. Tiap potongan menunggu OKAY sebelum lanjut. */
    private fun syncKirim(localId: Int, remoteId: Int, data: ByteArray, len: Int) {
        val potongan = minOf(peerMaxData, SYNC_PAKET_MAX)
        var off = 0
        while (off < len) {
            val n = minOf(potongan, len - off)
            writeMsg(ADB_WRTE, localId, remoteId, data, off, n)
            syncTungguOkay(localId, remoteId)
            off += n
        }
    }

    /** Menunggu OKAY untuk pesan WRTE kita. Jika perangkat lebih dulu mengirim FAIL, langsung dilaporkan. */
    private fun syncTungguOkay(localId: Int, remoteId: Int) {
        while (true) {
            val m = syncBaca(localId)
            if (m.cmd == ADB_OKAY) return
            if (m.cmd == ADB_WRTE) {
                writeMsg(ADB_OKAY, localId, remoteId)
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
    private fun syncTungguJawaban(localId: Int, remoteId: Int) {
        while (!syncSelesai) {
            val m = syncBaca(localId)
            if (m.cmd == ADB_WRTE) {
                writeMsg(ADB_OKAY, localId, remoteId)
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
