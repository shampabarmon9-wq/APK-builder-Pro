package com.example.builder

import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Pure-Kotlin Android APK packager + zipalign (4-byte) + real cryptographic signer
 * implementing BOTH:
 * - APK Signature Scheme v1 (JAR signing: MANIFEST.MF, CERT.SF, PKCS#7 CERT.RSA)
 * - APK Signature Scheme v2 (APK Sig Block 42, ID 0x7109871a, RSA-PKCS1-v1.5 SHA-256)
 *
 * Uses zero hardcoded private keys and zero external crypto dependencies.
 * Generates & persists a device-local RSA-2048 signing keypair inside the supplied directory.
 */
object ApkSignerV1V2 {

    private const val APK_SIG_BLOCK_V2_ID = 0x7109871a
    private const val SIG_RSA_PKCS1_V1_5_SHA256 = 0x0103
    private const val CHUNK_SIZE = 1024 * 1024 // 1 MB per APK v2 spec

    data class SigningIdentity(
        val privateKey: PrivateKey,
        val certDer: ByteArray
    )

    data class ZipEntryData(
        val name: String,
        val data: ByteArray,
        val stored: Boolean
    )

    fun loadOrCreateSigningIdentity(storageDir: File): SigningIdentity {
        storageDir.mkdirs()
        val keyFile = File(storageDir, "signer_key.pk8")
        val certFile = File(storageDir, "signer_cert.der")
        if (keyFile.exists() && certFile.exists() && keyFile.length() > 100 && certFile.length() > 100) {
            return try {
                val kf = KeyFactory.getInstance("RSA")
                val priv = kf.generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                SigningIdentity(priv, certFile.readBytes())
            } catch (_: Exception) {
                createAndPersistIdentity(keyFile, certFile)
            }
        }
        return createAndPersistIdentity(keyFile, certFile)
    }

    private fun createAndPersistIdentity(keyFile: File, certFile: File): SigningIdentity {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, SecureRandom())
        val pair = kpg.generateKeyPair()
        val certDer = buildSelfSignedX509V3Cert(pair.public.encoded, pair.private)
        keyFile.writeBytes(pair.private.encoded)
        certFile.writeBytes(certDer)
        return SigningIdentity(pair.private, certDer)
    }

    /**
     * Packages entries into a 4-byte-zipaligned APK and signs with BOTH v1 JAR and v2 APK Signature Scheme.
     */
    fun buildAlignedSignedApk(
        entries: List<ZipEntryData>,
        identity: SigningIdentity,
        outputFile: File
    ): File {
        outputFile.parentFile?.mkdirs()

        // 1. Build v1 JAR signature files (MANIFEST.MF, CERT.SF, CERT.RSA)
        val sortedContent = entries.sortedBy { it.name }
        val manifestBytes = buildManifestMf(sortedContent)
        val sfBytes = buildCertSf(manifestBytes, sortedContent)
        val rsaBytes = buildPkcs7CertRsa(sfBytes, identity)

        val allEntries = ArrayList<ZipEntryData>(sortedContent.size + 3)
        allEntries.addAll(sortedContent)
        allEntries.add(ZipEntryData("META-INF/MANIFEST.MF", manifestBytes, stored = false))
        allEntries.add(ZipEntryData("META-INF/CERT.SF", sfBytes, stored = false))
        allEntries.add(ZipEntryData("META-INF/CERT.RSA", rsaBytes, stored = false))

        // 2. Write zipaligned ZIP sections (Local File Headers + Data, Central Directory, EOCD)
        val entriesSectionStream = ByteArrayOutputStream()
        val cdStream = ByteArrayOutputStream()

        for (entry in allEntries) {
            val nameBytes = entry.name.toByteArray(Charsets.UTF_8)
            val crc = CRC32().apply { update(entry.data) }.value.toInt()
            val uncompressedSize = entry.data.size
            val method: Short
            val payload: ByteArray
            if (entry.stored) {
                method = 0
                payload = entry.data
            } else {
                val compressed = deflateRaw(entry.data)
                if (compressed.size < entry.data.size) {
                    method = 8
                    payload = compressed
                } else {
                    method = 0
                    payload = entry.data
                }
            }

            val localOffset = entriesSectionStream.size()
            // 4-byte alignment for uncompressed entries (required by Android 11+ for resources.arsc & PNGs)
            val extraBytes = if (method.toInt() == 0) {
                val dataStart = localOffset + 30 + nameBytes.size
                val rem = dataStart % 4
                if (rem == 0) ByteArray(0) else ByteArray(4 - rem)
            } else {
                ByteArray(0)
            }

            // Local File Header (30 bytes)
            val lfh = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
            lfh.putInt(0x04034b50) // signature
            lfh.putShort(20)       // version needed
            lfh.putShort(0)        // flags
            lfh.putShort(method)   // compression
            lfh.putShort(0)        // mod time
            lfh.putShort(0x21)     // mod date (1980-01-01 deterministic)
            lfh.putInt(crc)
            lfh.putInt(payload.size)
            lfh.putInt(uncompressedSize)
            lfh.putShort(nameBytes.size.toShort())
            lfh.putShort(extraBytes.size.toShort())
            entriesSectionStream.write(lfh.array())
            entriesSectionStream.write(nameBytes)
            entriesSectionStream.write(extraBytes)
            entriesSectionStream.write(payload)

            // Central Directory Header (46 bytes)
            val cdh = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN)
            cdh.putInt(0x02014b50) // signature
            cdh.putShort(20)       // version made by
            cdh.putShort(20)       // version needed
            cdh.putShort(0)        // flags
            cdh.putShort(method)
            cdh.putShort(0)        // mod time
            cdh.putShort(0x21)     // mod date
            cdh.putInt(crc)
            cdh.putInt(payload.size)
            cdh.putInt(uncompressedSize)
            cdh.putShort(nameBytes.size.toShort())
            cdh.putShort(0)        // extra length
            cdh.putShort(0)        // comment length
            cdh.putShort(0)        // disk number
            cdh.putShort(0)        // internal attrs
            cdh.putInt(0)          // external attrs
            cdh.putInt(localOffset)
            cdStream.write(cdh.array())
            cdStream.write(nameBytes)
        }

        val entriesBytes = entriesSectionStream.toByteArray()
        val cdBytes = cdStream.toByteArray()

        // EOCD before v2 block (CD offset points to entriesBytes.size for digest calculation per spec)
        val eocd = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN)
        eocd.putInt(0x06054b50)
        eocd.putShort(0)
        eocd.putShort(0)
        eocd.putShort(allEntries.size.toShort())
        eocd.putShort(allEntries.size.toShort())
        eocd.putInt(cdBytes.size)
        eocd.putInt(entriesBytes.size)
        eocd.putShort(0)
        val eocdForDigest = eocd.array()

        // 3. Build APK Signature Scheme v2 Signing Block
        val apkSigBlock = buildApkSigningBlockV2(entriesBytes, cdBytes, eocdForDigest, identity)

        // Update EOCD CD offset to point AFTER the APK Signing Block
        val finalEocd = eocdForDigest.copyOf()
        ByteBuffer.wrap(finalEocd).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(16, entriesBytes.size + apkSigBlock.size)

        // 4. Write final signed APK
        outputFile.outputStream().buffered().use { out ->
            out.write(entriesBytes)
            out.write(apkSigBlock)
            out.write(cdBytes)
            out.write(finalEocd)
        }
        return outputFile
    }

    private fun buildApkSigningBlockV2(
        entriesBytes: ByteArray,
        cdBytes: ByteArray,
        eocdForDigest: ByteArray,
        identity: SigningIdentity
    ): ByteArray {
        val digest = computeV2ContentDigestSha256(entriesBytes, cdBytes, eocdForDigest)

        // digests sequence: [lenPrefixed(algoId + lenPrefixed(digest))]
        val digestEntry = ByteBuffer.allocate(4 + 4 + digest.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(SIG_RSA_PKCS1_V1_5_SHA256)
            .putInt(digest.size)
            .put(digest)
            .array()
        val digestsSeq = lengthPrefixed(digestEntry)

        // certificates sequence: [lenPrefixed(certDer)]
        val certsSeq = lengthPrefixed(identity.certDer)

        // additional attributes: empty
        val attrsSeq = ByteArray(0)

        // signedData
        val signedData = concat(
            lengthPrefixed(digestsSeq),
            lengthPrefixed(certsSeq),
            lengthPrefixed(attrsSeq)
        )

        // Sign signedData with RSA-PKCS1-v1.5 SHA-256
        val sig = Signature.getInstance("SHA256withRSA")
        sig.initSign(identity.privateKey)
        sig.update(signedData)
        val sigBytes = sig.sign()

        val sigEntry = ByteBuffer.allocate(4 + 4 + sigBytes.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(SIG_RSA_PKCS1_V1_5_SHA256)
            .putInt(sigBytes.size)
            .put(sigBytes)
            .array()
        val sigsSeq = lengthPrefixed(sigEntry)

        val pubKeyBytes = extractSpkiFromCert(identity.certDer)

        val signer = concat(
            lengthPrefixed(signedData),
            lengthPrefixed(sigsSeq),
            lengthPrefixed(pubKeyBytes)
        )
        val v2SchemeValue = lengthPrefixed(lengthPrefixed(signer))

        // ID-value pair: uint64(pairLen = 4 + value.size) + uint32(id) + value
        val pair = ByteBuffer.allocate(8 + 4 + v2SchemeValue.size).order(ByteOrder.LITTLE_ENDIAN)
            .putLong((4 + v2SchemeValue.size).toLong())
            .putInt(APK_SIG_BLOCK_V2_ID)
            .put(v2SchemeValue)
            .array()

        // Block size of block = pairs + uint64(size) + 16-byte magic
        val sizeOfBlock = (pair.size + 8 + 16).toLong()
        val block = ByteBuffer.allocate(8 + sizeOfBlock.toInt()).order(ByteOrder.LITTLE_ENDIAN)
        block.putLong(sizeOfBlock)
        block.put(pair)
        block.putLong(sizeOfBlock)
        block.put("APK Sig Block 42".toByteArray(Charsets.US_ASCII))
        return block.array()
    }

    private fun computeV2ContentDigestSha256(
        section1: ByteArray,
        section2: ByteArray,
        section3: ByteArray
    ): ByteArray {
        val chunkDigests = ByteArrayOutputStream()
        var chunkCount = 0
        val md = MessageDigest.getInstance("SHA-256")
        val lenBuf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)

        for (sec in arrayOf(section1, section2, section3)) {
            var offset = 0
            while (offset < sec.size) {
                val len = minOf(CHUNK_SIZE, sec.size - offset)
                md.reset()
                md.update(0xa5.toByte())
                lenBuf.clear()
                lenBuf.putInt(len)
                md.update(lenBuf.array())
                md.update(sec, offset, len)
                chunkDigests.write(md.digest())
                chunkCount++
                offset += len
            }
        }

        md.reset()
        md.update(0x5a.toByte())
        lenBuf.clear()
        lenBuf.putInt(chunkCount)
        md.update(lenBuf.array())
        md.update(chunkDigests.toByteArray())
        return md.digest()
    }

    private fun buildManifestMf(entries: List<ZipEntryData>): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        val sb = StringBuilder()
        sb.append("Manifest-Version: 1.0\r\n")
        sb.append("Created-By: APK Builder Pro\r\n\r\n")
        for (e in entries) {
            val digestB64 = base64Encode(md.digest(e.data))
            sb.append("Name: ").append(e.name).append("\r\n")
            sb.append("SHA-256-Digest: ").append(digestB64).append("\r\n\r\n")
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun buildCertSf(manifestBytes: ByteArray, entries: List<ZipEntryData>): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        val sb = StringBuilder()
        sb.append("Signature-Version: 1.0\r\n")
        sb.append("Created-By: APK Builder Pro\r\n")
        sb.append("X-Android-APK-Signed: 2\r\n")
        sb.append("SHA-256-Digest-Manifest: ")
            .append(base64Encode(md.digest(manifestBytes)))
            .append("\r\n\r\n")

        for (e in entries) {
            val digestB64 = base64Encode(md.digest(e.data))
            val section = "Name: ${e.name}\r\nSHA-256-Digest: $digestB64\r\n\r\n".toByteArray(Charsets.UTF_8)
            val sectionHash = base64Encode(md.digest(section))
            sb.append("Name: ").append(e.name).append("\r\n")
            sb.append("SHA-256-Digest: ").append(sectionHash).append("\r\n\r\n")
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    /**
     * Minimal valid PKCS#7 / CMS SignedData block for v1 JAR signing (CERT.RSA).
     */
    private fun buildPkcs7CertRsa(sfBytes: ByteArray, identity: SigningIdentity): ByteArray {
        val sig = Signature.getInstance("SHA256withRSA")
        sig.initSign(identity.privateKey)
        sig.update(sfBytes)
        val signatureValue = sig.sign()

        val oidData = derOid(1, 2, 840, 113549, 1, 7, 1)
        val oidSignedData = derOid(1, 2, 840, 113549, 1, 7, 2)
        val oidSha256 = derOid(2, 16, 840, 1, 101, 3, 4, 2, 1)
        val oidRsa = derOid(1, 2, 840, 113549, 1, 1, 1)

        val sha256AlgId = derSeq(oidSha256, derNull())
        val rsaAlgId = derSeq(oidRsa, derNull())

        val issuer = buildDnSequence("APK Builder Pro")
        val serial = extractSerialFromCert(identity.certDer)
        val issuerAndSerial = derSeq(issuer, derInteger(serial))

        val signerInfo = derSeq(
            derInteger(BigInteger.ONE), // version 1
            issuerAndSerial,
            sha256AlgId,
            rsaAlgId,
            derOctetString(signatureValue)
        )

        val signedData = derSeq(
            derInteger(BigInteger.ONE),         // version 1
            derSet(sha256AlgId),                // digestAlgorithms
            derSeq(oidData),                    // encapContentInfo (detached)
            derContext(0, identity.certDer),    // certificates [0]
            derSet(signerInfo)                  // signerInfos
        )

        return derSeq(
            oidSignedData,
            derContext(0, signedData)
        )
    }

    /**
     * Minimal valid X.509 v3 self-signed certificate (DER) for CN=APK Builder Pro.
     */
    private fun buildSelfSignedX509V3Cert(spkiDer: ByteArray, privateKey: PrivateKey): ByteArray {
        val oidSha256WithRsa = derOid(1, 2, 840, 113549, 1, 1, 11)
        val sigAlgId = derSeq(oidSha256WithRsa, derNull())

        val serialBytes = ByteArray(16).apply { SecureRandom().nextBytes(this); this[0] = (this[0].toInt() and 0x7F).toByte() }
        if (serialBytes[0] == 0.toByte()) serialBytes[0] = 1
        val serial = BigInteger(1, serialBytes)

        val dn = buildDnSequence("APK Builder Pro")
        // RFC 5280 requires UTCTime (0x17, yyMMddHHmmssZ) for dates prior to year 2050
        val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val notBefore = derUtcTime(fmt.format(Date(System.currentTimeMillis() - 86_400_000L)))
        val notAfter = derUtcTime("491231235959Z")
        val validity = derSeq(notBefore, notAfter)

        val tbsCert = derSeq(
            derContext(0, derInteger(BigInteger.valueOf(2))), // v3
            derInteger(serial),
            sigAlgId,
            dn,
            validity,
            dn,
            spkiDer
        )

        val sig = Signature.getInstance("SHA256withRSA")
        sig.initSign(privateKey)
        sig.update(tbsCert)
        val sigValue = sig.sign()

        return derSeq(
            tbsCert,
            sigAlgId,
            derBitString(sigValue)
        )
    }

    private fun extractSerialFromCert(certDer: ByteArray): BigInteger {
        // Certificate -> TBSCertificate -> [0] version -> serialNumber INTEGER
        val outer = skipTagAndLen(certDer, 0)
        val tbs = skipTagAndLen(certDer, outer.contentStart)
        var pos = tbs.contentStart
        // Skip optional [0] version
        if ((certDer[pos].toInt() and 0xFF) == 0xA0) {
            val v = skipTagAndLen(certDer, pos)
            pos = v.contentStart + v.length
        }
        val ser = skipTagAndLen(certDer, pos)
        val serBytes = certDer.copyOfRange(ser.contentStart, ser.contentStart + ser.length)
        return BigInteger(1, serBytes)
    }

    private fun extractSpkiFromCert(certDer: ByteArray): ByteArray {
        val outer = skipTagAndLen(certDer, 0)
        val tbs = skipTagAndLen(certDer, outer.contentStart)
        var pos = tbs.contentStart
        // 0: optional version [0]
        if ((certDer[pos].toInt() and 0xFF) == 0xA0) {
            val v = skipTagAndLen(certDer, pos)
            pos = v.contentStart + v.length
        }
        // 1: serial, 2: signature, 3: issuer, 4: validity, 5: subject -> then 6: subjectPublicKeyInfo
        repeat(5) {
            val item = skipTagAndLen(certDer, pos)
            pos = item.contentStart + item.length
        }
        val spki = skipTagAndLen(certDer, pos)
        return certDer.copyOfRange(pos, spki.contentStart + spki.length)
    }

    private data class DerHeader(val contentStart: Int, val length: Int)

    private fun skipTagAndLen(data: ByteArray, offset: Int): DerHeader {
        var pos = offset + 1
        val first = data[pos++].toInt() and 0xFF
        val len = if ((first and 0x80) == 0) {
            first
        } else {
            val count = first and 0x7F
            var acc = 0
            repeat(count) { acc = (acc shl 8) or (data[pos++].toInt() and 0xFF) }
            acc
        }
        return DerHeader(pos, len)
    }

    private fun buildDnSequence(cn: String): ByteArray {
        val oidCn = derOid(2, 5, 4, 3)
        val atv = derSeq(oidCn, derUtf8String(cn))
        return derSeq(derSet(atv))
    }

    private fun derSeq(vararg items: ByteArray) = derWrap(0x30, concat(*items))
    private fun derSet(vararg items: ByteArray) = derWrap(0x31, concat(*items))
    private fun derContext(tag: Int, content: ByteArray) = derWrap(0xA0 or tag, content)
    private fun derOctetString(bytes: ByteArray) = derWrap(0x04, bytes)
    private fun derUtf8String(str: String) = derWrap(0x0C, str.toByteArray(Charsets.UTF_8))
    private fun derUtcTime(str: String) = derWrap(0x17, str.toByteArray(Charsets.US_ASCII))
    private fun derNull() = byteArrayOf(0x05, 0x00)
    private fun derInteger(value: BigInteger) = derWrap(0x02, value.toByteArray())
    private fun derBitString(bytes: ByteArray) = derWrap(0x03, concat(byteArrayOf(0x00), bytes))

    // Pure-Kotlin RFC 4648 Base64 encoder (safe on Android API 21+ AND JVM unit tests)
    private val B64_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray()
    private fun base64Encode(data: ByteArray): String {
        val out = StringBuilder((data.size + 2) / 3 * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i++].toInt() and 0xFF
            val has1 = i < data.size
            val b1 = if (has1) data[i++].toInt() and 0xFF else 0
            val has2 = i < data.size
            val b2 = if (has2) data[i++].toInt() and 0xFF else 0
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            out.append(B64_CHARS[(triple ushr 18) and 0x3F])
            out.append(B64_CHARS[(triple ushr 12) and 0x3F])
            out.append(if (has1) B64_CHARS[(triple ushr 6) and 0x3F] else '=')
            out.append(if (has2) B64_CHARS[triple and 0x3F] else '=')
        }
        return out.toString()
    }

    private fun derOid(vararg arc: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(arc[0] * 40 + arc[1])
        for (i in 2 until arc.size) {
            var v = arc[i]
            val stack = ArrayList<Int>()
            stack.add(v and 0x7F)
            v = v ushr 7
            while (v > 0) {
                stack.add((v and 0x7F) or 0x80)
                v = v ushr 7
            }
            for (j in stack.size - 1 downTo 0) out.write(stack[j])
        }
        return derWrap(0x06, out.toByteArray())
    }

    private fun derWrap(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(content.size + 6)
        out.write(tag)
        val len = content.size
        when {
            len < 0x80 -> out.write(len)
            len <= 0xFF -> { out.write(0x81); out.write(len) }
            len <= 0xFFFF -> { out.write(0x82); out.write((len shr 8) and 0xFF); out.write(len and 0xFF) }
            else -> {
                out.write(0x83)
                out.write((len shr 16) and 0xFF)
                out.write((len shr 8) and 0xFF)
                out.write(len and 0xFF)
            }
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun lengthPrefixed(bytes: ByteArray): ByteArray {
        return ByteBuffer.allocate(4 + bytes.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(bytes.size)
            .put(bytes)
            .array()
    }

    private fun concat(vararg arrays: ByteArray): ByteArray {
        val total = arrays.sumOf { it.size }
        val out = ByteArray(total)
        var pos = 0
        for (a in arrays) {
            System.arraycopy(a, 0, out, pos, a.size)
            pos += a.size
        }
        return out
    }

    private fun deflateRaw(input: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        deflater.setInput(input)
        deflater.finish()
        val out = ByteArrayOutputStream(input.size)
        val buf = ByteArray(4096)
        while (!deflater.finished()) {
            val count = deflater.deflate(buf)
            if (count > 0) out.write(buf, 0, count)
        }
        deflater.end()
        return out.toByteArray()
    }
}
