package dev.porthub.steam

import android.util.Log
import javax.crypto.Cipher

/**
 * JavaSteam 1.8.0 installs BouncyCastle and sends every depot chunk's AES-CBC decryption through its pure-Java
 * provider ("BC"), which measured 16 MB/s on the S24 FE against 769 MB/s for Android's Conscrypt provider.
 * That capped real downloads near 3 MiB/s. Keep BouncyCastle for the manifest/crypto helpers that ask for it,
 * but point CryptoHelper.SEC_PROV at AndroidOpenSSL so chunk decryption uses native AES.
 */
object SteamCrypto {
    private const val TAG = "SteamCrypto"
    private const val PROVIDER = "AndroidOpenSSL"

    fun preferPlatformAes() {
        runCatching {
            Cipher.getInstance("AES/CBC/PKCS7Padding", PROVIDER)
            val helper = Class.forName("in.dragonbra.javasteam.util.crypto.CryptoHelper")
            val field = helper.getDeclaredField("SEC_PROV").apply { isAccessible = true }
            field.set(null, PROVIDER)
            Log.i(TAG, "JavaSteam AES provider: ${field.get(null)}")
        }.onFailure { Log.w(TAG, "couldn't switch JavaSteam AES to $PROVIDER", it) }
    }
}
