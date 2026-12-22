package dev.pocketkvm.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import dev.pocketkvm.core.KvmJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
data class Device(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val address: String = "",
    val user: String = "admin",
    /** Encrypted; see [Secrets]. */
    val password: String? = null,
    val twoFactor: Boolean = false,
    /** Encrypted login token, so a 2FA code isn't needed every time the app opens. */
    val token: String? = null,
    /** SHA-256 of the self-signed certificate the user accepted. */
    val pin: String? = null,
) {
    val title: String get() = name.ifBlank { address.substringAfter("://").trimEnd('/') }
}

/** Encrypts with a key that lives in the phone's secure hardware and never leaves it. */
class Secrets {
    private val key: SecretKey by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build(),
            )
            generateKey()
        }
    }

    fun seal(text: String): String {
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key) }
        return Base64.encodeToString(c.iv + c.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    /** Null when the key is gone, for example after the app's data moved to another phone. */
    fun open(sealed: String?): String? = sealed?.let {
        runCatching {
            val raw = Base64.decode(it, Base64.NO_WRAP)
            val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, raw, 0, IV)) }
            c.doFinal(raw, IV, raw.size - IV).decodeToString()
        }.getOrNull()
    }

    private companion object {
        const val ALIAS = "pocketkvm"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV = 12
    }
}

class DeviceStore(context: Context, private val secrets: Secrets = Secrets()) {
    private val prefs = context.getSharedPreferences("devices", Context.MODE_PRIVATE)
    private val _devices = MutableStateFlow(
        prefs.getString("json", null)?.let { runCatching { KvmJson.decodeFromString<List<Device>>(it) }.getOrNull() }.orEmpty(),
    )
    val devices: StateFlow<List<Device>> = _devices

    operator fun get(id: String): Device? = _devices.value.firstOrNull { it.id == id }

    fun password(d: Device): String = secrets.open(d.password).orEmpty()
    fun token(d: Device): String? = secrets.open(d.token)

    /** Saves the device; [password] null keeps the stored one. */
    fun save(d: Device, password: String? = null) {
        val old = get(d.id)
        var next = d.copy(password = if (password != null) secrets.seal(password) else old?.password)
        // A login token or certificate belongs to one address and one account
        if (old != null && (old.address != d.address || old.user != d.user || password != null)) next = next.copy(token = null)
        if (old != null && old.address != d.address) next = next.copy(pin = null)
        put(next)
    }

    fun setToken(id: String, token: String?) { get(id)?.let { put(it.copy(token = token?.let(secrets::seal))) } }
    fun setPin(id: String, pin: String) { get(id)?.let { put(it.copy(pin = pin)) } }

    fun remove(id: String) {
        _devices.update { l -> l.filterNot { it.id == id } }
        persist()
    }

    private fun put(d: Device) {
        _devices.update { l -> if (l.any { it.id == d.id }) l.map { if (it.id == d.id) d else it } else l + d }
        persist()
    }

    private fun persist() = prefs.edit { putString("json", KvmJson.encodeToString(_devices.value)) }
}

@Serializable
data class SavedMacro(val name: String, val json: String)

class MacroStore(context: Context) {
    private val prefs = context.getSharedPreferences("macros", Context.MODE_PRIVATE)
    private val _macros = MutableStateFlow(
        prefs.getString("json", null)?.let { runCatching { KvmJson.decodeFromString<List<SavedMacro>>(it) }.getOrNull() }.orEmpty(),
    )
    val macros: StateFlow<List<SavedMacro>> = _macros

    fun save(m: SavedMacro) = set((_macros.value.filterNot { it.name == m.name } + m).sortedBy { it.name.lowercase() })
    fun remove(name: String) = set(_macros.value.filterNot { it.name == name })

    private fun set(list: List<SavedMacro>) {
        _macros.value = list
        prefs.edit { putString("json", KvmJson.encodeToString(list)) }
    }
}
