package com.rd.mipowertakeover.shell

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec

/** 本 App 連線 adbd 用的金鑰與自簽憑證。等同這支手機的 ADB 權限，只能放在 App 私有且不備份的目錄。 */
class AdbKey private constructor(val privateKey: PrivateKey, val certificate: X509Certificate) {

    companion object {
        fun loadOrCreate(dir: File): AdbKey {
            val keyFile = File(dir, "adb_key.der")
            val certFile = File(dir, "adb_cert.der")
            runCatching {
                if (keyFile.exists() && certFile.exists()) {
                    val key = KeyFactory.getInstance("RSA")
                        .generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                    return AdbKey(key, parse(certFile.readBytes()))
                }
            }
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            val cert = selfSigned(pair.public, pair.private)
            keyFile.writeBytes(pair.private.encoded)
            certFile.writeBytes(cert)
            return AdbKey(pair.private, parse(cert))
        }

        private fun parse(der: ByteArray) = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(der)) as X509Certificate

        // Android 沒有公開的 API 能產生可匯出金鑰的自簽憑證。欄位固定，直接組 DER 就好。
        private fun selfSigned(pub: PublicKey, key: PrivateKey): ByteArray {
            // sha256WithRSAEncryption
            val alg = seq(oid(0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x01, 0x0B), tlv(0x05))
            val commonName = seq(oid(0x55, 0x04, 0x03), tlv(0x0C, "Mi Power Takeover".toByteArray()))
            val name = seq(tlv(0x31, commonName))
            val validity = seq(
                tlv(0x17, "200101000000Z".toByteArray()),
                tlv(0x17, "491231235959Z".toByteArray()),
            )
            val tbs = seq(
                tlv(0xA0, tlv(0x02, byteArrayOf(2))), // v3
                tlv(0x02, BigInteger.ONE.toByteArray()),
                alg, name, validity, name,
                pub.encoded,
            )
            val sig = Signature.getInstance("SHA256withRSA").run { initSign(key); update(tbs); sign() }
            return seq(tbs, alg, tlv(0x03, byteArrayOf(0) + sig))
        }

        private fun oid(vararg b: Int) = tlv(0x06, ByteArray(b.size) { b[it].toByte() })
        private fun seq(vararg parts: ByteArray) = tlv(0x30, *parts)

        private fun tlv(tag: Int, vararg parts: ByteArray): ByteArray {
            val len = parts.sumOf { it.size }
            return ByteArrayOutputStream().apply {
                write(tag)
                if (len < 0x80) write(len) else {
                    val b = BigInteger.valueOf(len.toLong()).toByteArray().dropWhile { it == 0.toByte() }
                    write(0x80 or b.size)
                    b.forEach { write(it.toInt()) }
                }
                parts.forEach { write(it) }
            }.toByteArray()
        }
    }
}
