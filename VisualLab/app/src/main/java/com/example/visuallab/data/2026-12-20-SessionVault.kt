package com.example.visuallab.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.example.visuallab.BuildConfig
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import java.time.Instant
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Legacy records hold the short bearer. Device records hold only rotation
// credentials. Never persist a Meta token or automatically print secrets.
internal class SessionProof(val bearer: String, val account: UUID, val expires: Instant,
    val deviceKey: String? = null, val pending: String? = null, val deleting: Boolean = false) {
    init { require(opaque.matches(bearer)) }
}

internal class SessionVault(context: Context, host: String = BuildConfig.LINK_HOST,
                            slot: String = "instagram") {
    private val name = "visual-lab.$slot.v1"
    private val file = AtomicFile(File(context.noBackupFilesDir, name))
    private val aad = "$name|$host".toByteArray()
    private fun secret(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(name, null) as? SecretKey)?.let { return it }
        check(create)
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(name,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }

    fun save(value: SessionProof, beforeWrite: () -> Unit = {}) = synchronized(lock) {
        beforeWrite()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secret(true))
        cipher.updateAAD(aad)
        check(cipher.iv.size == 12)
        val buffer = ByteBuffer.allocate(if (value.deviceKey == null) 88 else 217)
        buffer.put(value.bearer.toByteArray(Charsets.US_ASCII))
            .putLong(value.account.mostSignificantBits).putLong(value.account.leastSignificantBits)
            .putLong(value.expires.toEpochMilli())
        value.deviceKey?.let { key ->
            require(opaque.matches(key) && (value.pending == null || opaque.matches(value.pending)))
            buffer.put(key.toByteArray(Charsets.US_ASCII))
            buffer.put(value.pending?.toByteArray(Charsets.US_ASCII) ?: ByteArray(64))
            buffer.put(if (value.deleting) 1.toByte() else 0.toByte())
        }
        val plain = buffer.array()
        val encrypted = try { cipher.doFinal(plain) } finally { plain.fill(0) }
        beforeWrite()
        val out = file.startWrite()
        try {
            out.write(cipher.iv)
            out.write(encrypted)
            file.finishWrite(out)
        } catch (error: Exception) {
            file.failWrite(out)
            throw error
        }
    }

    fun load(): SessionProof? = synchronized(lock) {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return null
        val data = file.openRead().use { input ->
            val size = input.channel.size()
            check(size == 116L || size == 245L)
            ByteArray(size.toInt()).also { java.io.DataInputStream(input).readFully(it) }
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secret(false), GCMParameterSpec(128, data, 0, 12))
        cipher.updateAAD(aad)
        val plain = cipher.doFinal(data, 12, data.size - 12)
        try {
            val buffer = ByteBuffer.wrap(plain)
            buffer.position(64)
            fun token(offset: Int) = String(plain, offset, 64, Charsets.US_ASCII).also { check(opaque.matches(it)) }
            val account = UUID(buffer.long, buffer.long)
            val deadline = Instant.ofEpochMilli(buffer.long)
            if (plain.size == 88) SessionProof(token(0), account, deadline)
            else SessionProof(token(0), account, deadline, token(88),
                if (plain[152] == 0.toByte()) null else token(152), plain[216] == 1.toByte())
        } finally { plain.fill(0) }
    }

    fun clear() = synchronized(lock) {
        file.delete()
        check(!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists())
    }

    private companion object { val lock = Any() }
}
