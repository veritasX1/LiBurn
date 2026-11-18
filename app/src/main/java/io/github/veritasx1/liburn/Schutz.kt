package io.github.veritasx1.liburn

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.github.veritasx1.liburn.kern.Datei
import io.github.veritasx1.liburn.kern.Ordner
import io.github.veritasx1.liburn.kern.SiebenZip
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Card 458a0baf (B10, Olaf 18.11.): a data disc with a password – the chosen files go into one 7z archive with AES-256
 * (names encrypted too), beside it a LIESMICH.txt that says how to open it. Audio CDs and video DVDs cannot have one
 * (players ask for no password).
 *
 * Olaf: „kann ich die verschlüsselung mit biometrie versehen?“ – the disc cannot check a finger, but the phone can keep
 * the disc's password behind it: in the Android keystore, under a key that only works after the fingerprint
 * (BiometricPrompt, strong biometrics). On a computer the password is needed as before.
 */
object Schutz {
    /** The disc's root for an encrypted burn: „<name>.7z“ and „LIESMICH.txt“. */
    fun verpacken(wurzel: Ordner, name: String, passwort: String): Pair<Ordner, SiebenZip> {
        val jetzt = System.currentTimeMillis()
        val z = SiebenZip(wurzel, passwort)
        val datei = name.replace(Regex("""[\\/:*?"<>|]+"""), "_").trim().ifBlank { "Daten" }
        val text = liesMich("$datei.7z").toByteArray(Charsets.UTF_8)
        return Ordner("", jetzt, mutableListOf(z.alsDatei("$datei.7z", jetzt), Datei("LIESMICH.txt", text.size.toLong(), jetzt, { text.inputStream() }))) to z
    }

    fun liesMich(archiv: String) = """
        |Diese Scheibe ist mit einem Passwort geschützt (AES-256).
        |
        |Alle Dateien liegen verschlüsselt in „$archiv“ – auch ihre Namen.
        |Öffnen:
        |  • Handy: LiBurn → „Verschlüsselte Scheibe öffnen …“ (Passwort oder Fingerabdruck)
        |  • Windows / Linux: 7-Zip (www.7-zip.org) – Doppelklick, Passwort eingeben
        |  • Mac: Keka oder The Unarchiver
        |Ohne das Passwort lässt sich nichts davon lesen – auch nicht von LiBurn.
        |
        |This disc is protected with a password (AES-256). All files are encrypted in „$archiv“,
        |names included. Open it with 7-Zip (Windows/Linux), Keka (Mac) or LiBurn (Android).
        |""".trimMargin().replace("\n", "\r\n")

    /** How strong a password is, roughly: 0 weak, 1 fair, 2 strong. */
    fun staerke(pw: String): Int {
        val arten = listOf(pw.any { it.isLowerCase() }, pw.any { it.isUpperCase() }, pw.any { it.isDigit() }, pw.any { !it.isLetterOrDigit() }).count { it }
        return when {
            pw.length >= 14 || pw.length >= 10 && arten >= 3 -> 2
            pw.length >= 8 && arten >= 2 -> 1
            else -> 0
        }
    }

    // ---------- the fingerprint ----------

    private const val ALIAS = "liburn-scheiben-passwoerter"

    fun fingerabdruckMoeglich(c: Context): Boolean = runCatching {
        val bm = c.getSystemService(BiometricManager::class.java)
        if (Build.VERSION.SDK_INT >= 30) bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
        else @Suppress("DEPRECATION") bm.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
    }.getOrDefault(false)

    private fun schluessel(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true)
            .apply { if (Build.VERSION.SDK_INT >= 30) setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG) }
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("schutz", Context.MODE_PRIVATE)

    fun bekannt(c: Context, kennung: String) = prefs(c).contains(kennung)

    /** A cipher to keep a new password – used after the fingerprint. */
    fun zumMerken(): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, schluessel()) }

    /** A cipher to read a kept password, or null (none kept, or the fingerprints changed since). */
    fun zumHolen(c: Context, kennung: String): Cipher? = runCatching {
        val d = Base64.decode(prefs(c).getString(kennung, null) ?: return null, Base64.NO_WRAP)
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, schluessel(), GCMParameterSpec(128, d.copyOf(12))) }
    }.getOrElse { if (it is android.security.keystore.KeyPermanentlyInvalidatedException) prefs(c).edit().clear().apply(); null }

    fun merken(c: Context, kennung: String, passwort: String, cipher: Cipher) {
        val ct = cipher.doFinal(passwort.toByteArray(Charsets.UTF_8))
        prefs(c).edit().putString(kennung, Base64.encodeToString(cipher.iv + ct, Base64.NO_WRAP)).apply()
    }

    fun holen(c: Context, kennung: String, cipher: Cipher): String {
        val d = Base64.decode(prefs(c).getString(kennung, null)!!, Base64.NO_WRAP)
        return String(cipher.doFinal(d, 12, d.size - 12), Charsets.UTF_8)
    }

    /** The system's fingerprint dialog; [ok] gets the unlocked cipher. */
    fun fragen(c: Context, titel: String, cipher: Cipher, ok: (Cipher) -> Unit, fehler: (String) -> Unit) {
        val p = BiometricPrompt.Builder(c).setTitle(titel)
            .apply { if (Build.VERSION.SDK_INT >= 30) setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG) }
            .setNegativeButton(tr("Abbrechen"), c.mainExecutor) { _, _ -> }
            .build()
        p.authenticate(BiometricPrompt.CryptoObject(cipher), CancellationSignal(), c.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) { r.cryptoObject?.cipher?.let(ok) ?: fehler(tr("Fingerabdruck ging nicht.")) }
            override fun onAuthenticationError(code: Int, text: CharSequence) {
                if (code != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED && code != BiometricPrompt.BIOMETRIC_ERROR_CANCELED) fehler(text.toString())
            }
        })
    }
}
