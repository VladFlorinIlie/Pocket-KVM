package dev.pocketkvm.data

import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.WinCrypt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.path.exists
import kotlin.io.path.readBytes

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

/** Encrypts what mustn't lie around readable. */
interface Secrets {
    fun seal(text: String): String

    /** Null when it can't be read, for example after the files moved to another computer or account. */
    fun open(sealed: String?): String?

    companion object { fun system(folder: Path): Secrets = if (onWindows) WindowsSecrets else KeyFileSecrets(folder.resolve("key")) }
}

/** Windows' own protection (DPAPI): only this Windows account, on this computer, can read it back. */
object WindowsSecrets : Secrets {
    override fun seal(text: String): String =
        Base64.getEncoder().encodeToString(Crypt32Util.cryptProtectData(text.toByteArray(), null, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN, "Pocket KVM", null))

    override fun open(sealed: String?): String? = sealed?.let {
        runCatching { Crypt32Util.cryptUnprotectData(Base64.getDecoder().decode(it), null, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN, null).decodeToString() }.getOrNull()
    }
}

/** For systems without such a thing: a key in a file only this account may read. */
class KeyFileSecrets(private val file: Path) : Secrets {
    private val key: SecretKeySpec by lazy {
        if (!file.exists()) {
            // Fails rather than leave a key that others can read
            if ("posix" in file.fileSystem.supportedFileAttributeViews()) Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
            Files.write(file, ByteArray(32).also(SecureRandom()::nextBytes))
        }
        SecretKeySpec(file.readBytes(), "AES")
    }

    override fun seal(text: String): String {
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key) }
        return Base64.getEncoder().encodeToString(c.iv + c.doFinal(text.toByteArray()))
    }

    override fun open(sealed: String?): String? = sealed?.let {
        runCatching {
            val raw = Base64.getDecoder().decode(it)
            val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, raw, 0, IV)) }
            c.doFinal(raw, IV, raw.size - IV).decodeToString()
        }.getOrNull()
    }

    private companion object {
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV = 12
    }
}

class DeviceStore(folder: Path = AppFolder.path, private val secrets: Secrets = Secrets.system(folder)) {
    private val file = JsonFile(folder.resolve("devices.json"), ListSerializer(Device.serializer()))
    private val _devices = MutableStateFlow(file.read().orEmpty())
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
        file.write(_devices.value)
    }

    private fun put(d: Device) {
        _devices.update { l -> if (l.any { it.id == d.id }) l.map { if (it.id == d.id) d else it } else l + d }
        file.write(_devices.value)
    }
}

@Serializable
data class SavedMacro(val name: String, val json: String)

class MacroStore(folder: Path = AppFolder.path) {
    private val file = JsonFile(folder.resolve("macros.json"), ListSerializer(SavedMacro.serializer()))
    private val _macros = MutableStateFlow(file.read().orEmpty())
    val macros: StateFlow<List<SavedMacro>> = _macros

    fun save(m: SavedMacro) = set((_macros.value.filterNot { it.name == m.name } + m).sortedBy { it.name.lowercase() })
    fun remove(name: String) = set(_macros.value.filterNot { it.name == name })

    private fun set(list: List<SavedMacro>) {
        _macros.value = list
        file.write(list)
    }
}
