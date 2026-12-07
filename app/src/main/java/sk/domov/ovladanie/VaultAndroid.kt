package sk.domov.ovladanie

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/*
 * Trezor Heslá na Androide (1.69.11, schránka od 1.69.12 bez automatického mazania): úložisko, rýchle odomknutie odtlačkom cez Android Keystore, zamykanie,
 * schránka a FLAG_SECURE. Pravidlá sú v Vault.kt (bez Androidu).
 */

/** Blob trezora v SharedPreferences `domov_vault` / `blob` (súbor je v zálohe; pozri BackupSpec). Zápis naraz (commit). */
private class PrefsVaultStorage(context: Context) : VaultStorage {
    private val prefs = context.applicationContext.getSharedPreferences(VaultRuntime.FILE, Context.MODE_PRIVATE)

    override fun read(): String? = prefs.getString(VaultRuntime.KEY, null)

    override fun write(blob: String) {
        if (!prefs.edit().putString(VaultRuntime.KEY, blob).commit()) throw IOException("Trezor sa nepodarilo uložiť")
    }

    override fun clear() {
        if (!prefs.edit().remove(VaultRuntime.KEY).commit()) throw IOException("Trezor sa nepodarilo zmazať")
    }
}

/** Jediný trezor v procese. Stav (odomknuté / zamknuté) žije len v pamäti; po zabití appky je trezor zamknutý. */
object VaultRuntime {
    const val FILE = "domov_vault"
    const val KEY = "blob"

    @Volatile private var session: VaultSession? = null

    /** Zmení sa pri každom zamknutí, odomknutí a zmene – obrazovky ho čítajú, aby sa prekreslili. */
    var tick by mutableIntStateOf(0)
        private set

    fun bump() { tick++ }

    fun session(context: Context): VaultSession = session ?: synchronized(this) {
        session ?: VaultSession(PrefsVaultStorage(context)).also { session = it }
    }

    fun now() = System.currentTimeMillis()

    /** Zamkne (pozadie appky, odchod z obrazovky, nečinnosť, odstránenie trezora). Bezpečné volať kedykoľvek. */
    fun lock() {
        val s = session ?: return
        if (s.unlocked) {
            s.lock()
            bump()
        }
    }

    /** Zamkne, ak uplynul čas nečinnosti ([VaultTimer.DEFAULT_TIMEOUT_MS] = 3 minúty). */
    fun lockIfIdle() {
        val s = session ?: return
        if (s.lockIfIdle(now())) bump()
    }

    fun touch() { session?.timer?.touch(now()) }
}

/** Obrazovky s heslami nejdú odfotiť ani ukázať v zozname naposledy použitých appiek (FLAG_SECURE), kým sú otvorené. */
@Composable
internal fun SecureWindow() {
    val activity = LocalContext.current.findActivity()
    DisposableEffect(activity) {
        val window = activity?.window
        val had = window != null && (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (!had) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Kopírovanie do schránky. Heslo ostane, kým používateľ neskopíruje niečo iné (od 1.69.12 sa samo nemaže). */
object VaultClip {
    fun copyUsername(context: Context, text: String) {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return
        cm.setPrimaryClip(ClipData.newPlainText("domov-meno", text))
    }

    fun copyPassword(context: Context, password: String) {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return
        cm.setPrimaryClip(ClipData.newPlainText("domov-heslo", password))
    }
}

/**
 * Rýchle odomknutie odtlačkom. Kópia kľúča trezora (odvodeného z hlavného hesla) je zabalená kľúčom Android Keystore
 * (AES-256-GCM, alias [ALIAS]), ktorý vyžaduje biometrické overenie pri každom použití (setUserAuthenticationRequired).
 *
 * Od Androidu 9 (API 28) – na starších (minSdk je 26) sa ponúka len hlavné heslo, lebo bez androidx.biometric sa
 * overenie viazané na kľúč pri každom použití nedá spoľahlivo spraviť. Používa sa systémový android.hardware.biometrics.BiometricPrompt
 * s CryptoObject: Keystore dešifruje až po úspešnom odtlačku, appka sa k nemu nedostane obídením.
 * Keď sa zmení odtlačok (pridanie nového), zmení sa zámok obrazovky alebo sa kľúč stratí, Keystore kľúč zneplatní: rýchle odomknutie
 * sa vypne a ostane hlavné heslo. Kľúč Keystore sa nedá preniesť na iný telefón – tam je jediná cesta hlavné heslo.
 * Zabalená kópia je v súbore `domov_vault_local` (v zálohe nie je).
 */
object VaultQuick {
    const val ALIAS = "domov_vault_quick"
    private const val LOCAL = "domov_vault_local"
    private const val QUICK = "quick"
    private const val QUICK_ID = "quick_id"

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(LOCAL, Context.MODE_PRIVATE)

    /** Dá sa na tomto telefóne použiť odtlačok (API 28+, odtlačok je zaregistrovaný)? */
    @Suppress("DEPRECATION") // canAuthenticate() bez argumentu je jediná možnosť na API 29
    fun available(c: Context): Boolean = try {
        when {
            Build.VERSION.SDK_INT < 28 -> false
            Build.VERSION.SDK_INT >= 30 ->
                c.getSystemService(BiometricManager::class.java)?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
            Build.VERSION.SDK_INT == 29 -> c.getSystemService(BiometricManager::class.java)?.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
            else -> c.packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
        }
    } catch (e: Exception) {
        false
    }

    /** Je rýchle odomknutie zapnuté pre tento trezor? */
    fun enabled(c: Context): Boolean {
        val p = prefs(c)
        val id = p.getString(QUICK_ID, null) ?: return false
        if (p.getString(QUICK, null).isNullOrEmpty()) return false
        val blob = c.applicationContext.getSharedPreferences(VaultRuntime.FILE, Context.MODE_PRIVATE).getString(VaultRuntime.KEY, null) ?: return false
        return runCatching { VaultCrypto.idOf(java.util.Base64.getDecoder().decode(blob)) }.getOrNull() == id
    }

    /** Vypne rýchle odomknutie: zmaže zabalený kľúč aj kľúč v Keystore. */
    fun disable(c: Context) {
        prefs(c).edit().clear().commit()
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
    }

    @RequiresApi(28)
    private fun newKey(): SecretKey {
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
        val b = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
            .setUnlockedDeviceRequired(true)
        // pri každom použití nové overenie (nie časové okno); od API 30 len silná biometria, nie PIN
        if (Build.VERSION.SDK_INT >= 30) b.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(b.build())
        return gen.generateKey()
    }

    /** Cipher na zabalenie (nový kľúč v Keystore). Overenie odtlačkom ho odomkne. */
    @RequiresApi(28)
    fun wrapCipher(): Cipher = Cipher.getInstance("AES/GCM/NoPadding").also { it.init(Cipher.ENCRYPT_MODE, newKey()) }

    /** Po overení: zabalí [key] a uloží (spolu s id trezora). */
    fun store(c: Context, cipher: Cipher, key: ByteArray, vaultId: String) {
        val ct = cipher.doFinal(key)
        val packed = cipher.iv + ct
        if (!prefs(c).edit().putString(QUICK, Base64.encodeToString(packed, Base64.NO_WRAP)).putString(QUICK_ID, vaultId).commit()) {
            throw IOException("Rýchle odomknutie sa nepodarilo uložiť")
        }
    }

    /**
     * Cipher na rozbalenie. Vyhodí [KeyPermanentlyInvalidatedException] (alebo inú chybu kľúča), keď sa odtlačok či zámok zmenil –
     * volajúci rýchle odomknutie vypne.
     */
    @RequiresApi(28)
    fun unwrapCipher(c: Context): Cipher {
        val packed = Base64.decode(prefs(c).getString(QUICK, null) ?: throw IOException("chýba"), Base64.NO_WRAP)
        if (packed.size < 12 + 16) throw IOException("poškodené")
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key = ks.getKey(ALIAS, null) as? SecretKey ?: throw KeyPermanentlyInvalidatedException("kľúč chýba")
        return Cipher.getInstance("AES/GCM/NoPadding").also { it.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, packed, 0, 12)) }
    }

    /** Po overení: rozbalený kľúč trezora. */
    fun unwrap(c: Context, cipher: Cipher): ByteArray {
        val packed = Base64.decode(prefs(c).getString(QUICK, null) ?: throw IOException("chýba"), Base64.NO_WRAP)
        return cipher.doFinal(packed, 12, packed.size - 12)
    }

    /** Je chyba trvalá (kľúč zneplatnený, stratený, zlý tag) → rýchle odomknutie sa musí vypnúť? */
    fun isPermanent(e: Throwable): Boolean =
        e is KeyPermanentlyInvalidatedException || e is javax.crypto.AEADBadTagException || e is java.security.UnrecoverableKeyException ||
            e is java.security.InvalidKeyException || e.cause?.let { it !== e && isPermanent(it) } == true

    /** Systémové okno s odtlačkom viazané na [cipher] (CryptoObject). Výsledok príde na hlavnom vlákne. */
    @RequiresApi(28)
    fun authenticate(
        activity: Activity,
        cipher: Cipher,
        title: String,
        subtitle: String,
        negative: String,
        onOk: (Cipher) -> Unit,
        onFail: (String?) -> Unit,
    ): CancellationSignal {
        val executor = activity.mainExecutor
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButton(negative, executor) { _, _ -> onFail(null) }
            .build()
        val cancel = CancellationSignal()
        prompt.authenticate(
            BiometricPrompt.CryptoObject(cipher), cancel, executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val c = result.cryptoObject?.cipher
                    if (c == null) onFail("Overenie sa nepodarilo.") else onOk(c)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    // 5 = zrušené systémom, 10 = zrušil používateľ: ticho; ostatné ukázať
                    onFail(if (errorCode == 5 || errorCode == 10) null else errString?.toString())
                }
            },
        )
        return cancel
    }
}
