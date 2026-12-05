package com.skypin.flasher

import android.content.Context
import android.util.Base64
import java.io.File
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * Kunci izin ADB milik Flashmate: RSA 2048 bit. Dibuat sekali, lalu disimpan di folder aplikasi.
 * Kunci ini menjawab tantangan ADB dari hp penerima, sama seperti kunci adb di komputer.
 */
class AdbKey private constructor(private val privat: PrivateKey, private val publik: RSAPublicKey) {

    /** Jawaban untuk tantangan [token] (20 byte): PKCS#1 v1.5 dengan awalan SHA-1, sama seperti adb. */
    fun tanda(token: ByteArray): ByteArray {
        val sig = Signature.getInstance("NONEwithRSA")
        sig.initSign(privat)
        sig.update(SHA1_AWAL + token)
        return sig.sign()
    }

    /**
     * Kunci publik dalam format adb: struktur RSAPublicKey (524 byte) yang diubah ke base64,
     * lalu spasi, nama kunci, dan byte 0 di akhir.
     */
    fun kunciPublik(): ByteArray {
        val n = publik.modulus
        val b32 = BigInteger.ONE.shiftLeft(32)
        // n0inv = -(n^-1) mod 2^32 dan rr = (2^2048)^2 mod n, dihitung sama seperti di adb
        val n0 = n.and(BigInteger.valueOf(0xFFFFFFFFL))
        val n0inv = b32.subtract(n0.modInverse(b32)).mod(b32).toLong()
        val rr = BigInteger.ONE.shiftLeft(2 * 2048).mod(n)
        val buf = ByteBuffer.allocate(4 + 4 + 256 + 256 + 4).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(64)                     // panjang modulus dalam satuan 32 bit (2048 / 32)
        buf.putInt(n0inv.toInt())
        buf.put(kecilLe(n, 256))
        buf.put(kecilLe(rr, 256))
        buf.putInt(publik.publicExponent.toInt())
        val teks = Base64.encodeToString(buf.array(), Base64.NO_WRAP) + " flashmate@android"
        return (teks + "\u0000").toByteArray(Charsets.US_ASCII)
    }

    companion object {
        /** Awalan DigestInfo untuk SHA-1 dalam PKCS#1. */
        private val SHA1_AWAL = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
        )

        /** Mengambil kunci yang sudah ada, atau membuat kunci baru. Kunci baru hanya dibuat sekali. */
        fun ambil(ctx: Context): AdbKey {
            val fPriv = File(ctx.filesDir, "adb_priv.der")
            val fPub = File(ctx.filesDir, "adb_pub.der")
            val pabrik = KeyFactory.getInstance("RSA")
            if (fPriv.exists() && fPub.exists()) {
                val priv = pabrik.generatePrivate(PKCS8EncodedKeySpec(fPriv.readBytes()))
                val pub = pabrik.generatePublic(X509EncodedKeySpec(fPub.readBytes())) as RSAPublicKey
                return AdbKey(priv, pub)
            }
            val pasangan = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            fPriv.writeBytes(pasangan.private.encoded)
            fPub.writeBytes(pasangan.public.encoded)
            return AdbKey(pasangan.private, pasangan.public as RSAPublicKey)
        }
    }
}

/** Angka [v] dalam [ukuran] byte dengan urutan little-endian (byte paling rendah di depan). */
private fun kecilLe(v: BigInteger, ukuran: Int): ByteArray {
    val be = v.toByteArray() // big-endian, bisa punya satu byte 0 di depan
    val hasil = ByteArray(ukuran)
    for (i in 0 until minOf(ukuran, be.size)) hasil[i] = be[be.size - 1 - i]
    return hasil
}
