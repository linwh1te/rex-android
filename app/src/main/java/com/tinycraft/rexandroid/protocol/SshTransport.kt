package com.tinycraft.rexandroid.protocol

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.SocketFactory

/** An ssh:// address: ssh://[USER@]HOST[:PORT][/SOCKET]. */
data class SshTarget(val user: String, val host: String, val port: Int, val socket: String?) {
    companion object {
        fun parse(address: String): SshTarget? {
            val s = address.trim()
            if (!s.startsWith("ssh://", ignoreCase = true)) return null
            var rest = s.substring(6)
            val slash = rest.indexOf('/')
            val socket = if (slash >= 0) rest.substring(slash).takeIf { it.length > 1 } else null
            if (slash >= 0) rest = rest.substring(0, slash)
            val at = rest.lastIndexOf('@')
            val user = if (at >= 0) rest.substring(0, at) else ""
            var hostPort = if (at >= 0) rest.substring(at + 1) else rest
            var port = 22
            if (hostPort.startsWith("[")) {
                val end = hostPort.indexOf(']')
                if (end < 0) return null
                val after = hostPort.substring(end + 1)
                if (after.startsWith(":")) port = after.substring(1).toIntOrNull() ?: return null
                hostPort = hostPort.substring(1, end)
            } else if (hostPort.count { it == ':' } == 1) {
                port = hostPort.substringAfter(':').toIntOrNull() ?: return null
                hostPort = hostPort.substringBefore(':')
            }
            if (hostPort.isEmpty() || user.isEmpty()) return null
            return SshTarget(user, hostPort, port, socket)
        }
    }

    val label: String get() = "$user@$host" + if (port != 22) ":$port" else ""
}

/** Encrypts small secrets with a key kept in the Android Keystore. */
object SecretBox {
    private const val ALIAS = "rex-secrets"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return gen.generateKey()
    }

    fun seal(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val out = c.iv + c.doFinal(plain.toByteArray())
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    fun open(sealed: String): String? = try {
        val raw = Base64.decode(sealed, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12))
        String(c.doFinal(raw, 12, raw.size - 12))
    } catch (e: Exception) {
        null
    }
}

/** This app's SSH identity, and the host keys it has accepted. */
class SshKeys(context: Context) {
    private val prefs = context.getSharedPreferences("rex-ssh", Context.MODE_PRIVATE)

    /** The private key in PEM form, creating an ECDSA key on first use. */
    fun privateKeyPem(): String {
        prefs.getString("private", null)?.let { SecretBox.open(it) }?.let { return it }
        generate()
        return SecretBox.open(prefs.getString("private", null)!!)!!
    }

    fun publicKey(): String {
        privateKeyPem()
        return prefs.getString("public", null) ?: ""
    }

    /** Replaces the identity with a newly generated key. */
    fun generate() {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec("secp256r1"))
        val kp = gen.generateKeyPair()
        val priv = kp.private as ECPrivateKey
        val pub = kp.public as ECPublicKey
        val d = unsigned32(priv.s)
        val q = byteArrayOf(4) + unsigned32(pub.w.affineX) + unsigned32(pub.w.affineY)
        // SEC1 ECPrivateKey for prime256v1, which every SSH library reads.
        val der = ByteArrayOutputStream().apply {
            write(byteArrayOf(0x30, 0x77, 0x02, 0x01, 0x01, 0x04, 0x20))
            write(d)
            write(byteArrayOf(0xA0.toByte(), 0x0A, 0x06, 0x08, 0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x03, 0x01, 0x07))
            write(byteArrayOf(0xA1.toByte(), 0x44, 0x03, 0x42, 0x00))
            write(q)
        }.toByteArray()
        val pem = "-----BEGIN EC PRIVATE KEY-----\n" +
            Base64.encodeToString(der, Base64.DEFAULT).trim() + "\n-----END EC PRIVATE KEY-----\n"
        val blob = sshString("ecdsa-sha2-nistp256".toByteArray()) + sshString("nistp256".toByteArray()) + sshString(q)
        val public = "ecdsa-sha2-nistp256 " + Base64.encodeToString(blob, Base64.NO_WRAP) + " rex-android"
        prefs.edit().putString("private", SecretBox.seal(pem)).putString("public", public).apply()
    }

    /** Uses a key the person pasted (PEM or OpenSSH format). Returns an error, or null. */
    fun import(privateKey: String, passphrase: String?): String? {
        return try {
            val kp = com.jcraft.jsch.KeyPair.load(JSch(), privateKey.toByteArray(), null)
            if (kp.isEncrypted && (passphrase.isNullOrEmpty() || !kp.decrypt(passphrase))) return "Wrong or missing passphrase."
            val out = ByteArrayOutputStream()
            kp.writePrivateKey(out)
            val pub = ByteArrayOutputStream()
            kp.writePublicKey(pub, "rex-android")
            prefs.edit().putString("private", SecretBox.seal(String(out.toByteArray())))
                .putString("public", String(pub.toByteArray()).trim()).apply()
            null
        } catch (e: Exception) {
            e.message ?: "That key couldn't be read."
        }
    }

    fun knownFingerprint(host: String, port: Int): String? = prefs.getString("host:$host:$port", null)

    fun trust(host: String, port: Int, fingerprint: String) {
        prefs.edit().putString("host:$host:$port", fingerprint).apply()
    }

    fun forget(host: String, port: Int) {
        prefs.edit().remove("host:$host:$port").apply()
    }

    private fun unsigned32(v: BigInteger): ByteArray {
        val b = v.toByteArray()
        return when {
            b.size == 32 -> b
            b.size > 32 -> b.copyOfRange(b.size - 32, b.size)
            else -> ByteArray(32 - b.size) + b
        }
    }

    private fun sshString(b: ByteArray): ByteArray =
        byteArrayOf((b.size ushr 24).toByte(), (b.size ushr 16).toByte(), (b.size ushr 8).toByte(), b.size.toByte()) + b

    companion object {
        fun fingerprint(key: ByteArray): String =
            "SHA256:" + Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(key), Base64.NO_WRAP or Base64.NO_PADDING)
    }
}

class SshException(message: String) : Exception(message)

/**
 * One SSH session to a host. Each socket it hands out is an exec channel running
 * `rex __internal dial-stdio`, which joins the channel to the Rex server there.
 */
class SshTunnel(
    private val target: SshTarget,
    private val keys: SshKeys,
    private val password: () -> String?,
) {
    private val lock = Any()
    @Volatile private var session: Session? = null

    /** Set when the server's host key doesn't match the one accepted before. */
    @Volatile var hostKeyProblem: String? = null; private set

    private fun connectedSession(timeoutMs: Int): Session = synchronized(lock) {
        session?.let { if (it.isConnected) return it }
        val jsch = JSch()
        try {
            jsch.addIdentity("rex-android", keys.privateKeyPem().toByteArray(), null, null)
        } catch (e: Exception) {
            Log.w(TAG, "identity unusable: ${e.message}")
        }
        jsch.hostKeyRepository = TofuRepository()
        val s = jsch.getSession(target.user, target.host, target.port)
        val pw = password()
        if (!pw.isNullOrEmpty()) s.setPassword(pw)
        s.userInfo = PasswordInfo(pw)
        s.setConfig("PreferredAuthentications", "publickey,keyboard-interactive,password")
        s.setServerAliveInterval(20_000)
        s.setServerAliveCountMax(3)
        try {
            s.connect(timeoutMs)
        } catch (e: Exception) {
            hostKeyProblem?.let { throw SshException(it) }
            val msg = e.message ?: e.javaClass.simpleName
            throw SshException(if (msg.contains("Auth fail", true)) "SSH login to ${target.label} was refused. Add this app's key to ~/.ssh/authorized_keys or enter a password." else "SSH: $msg")
        }
        session = s
        s
    }

    fun close() = synchronized(lock) {
        session?.disconnect()
        session = null
    }

    /** The command that connects a channel to the Rex server on the host. */
    private fun remoteCommand(): String {
        val server = target.socket?.let { " -S " + shQuote("unix://$it") } ?: ""
        val candidates = listOf(
            "rex", "\$HOME/.local/bin/rex", "/usr/local/bin/rex", "/opt/homebrew/bin/rex", "/usr/bin/rex",
            "\$HOME/Library/Application Support/com.superlogical.rex/RexServer/Versions/Current/Rex Server.app/Contents/MacOS/rex",
        )
        val loop = candidates.joinToString(" ") { "\"$it\"" }
        val script = "for r in $loop; do if command -v \"\$r\" >/dev/null 2>&1; then exec \"\$r\"$server __internal dial-stdio; fi; done; " +
            "echo 'rex is not installed on this host' >&2; exit 127"
        return "sh -c " + shQuote(script)
    }

    private fun shQuote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    fun openChannel(timeoutMs: Int): ChannelExec {
        val s = connectedSession(timeoutMs)
        val ch = s.openChannel("exec") as ChannelExec
        ch.setCommand(remoteCommand())
        ch.setErrStream(System.err, true)
        return ch
    }

    val socketFactory: SocketFactory = object : SocketFactory() {
        override fun createSocket(): Socket = ChannelSocket()
        override fun createSocket(host: String?, port: Int): Socket = ChannelSocket().also { it.connect(null, 10_000) }
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = createSocket(host, port)
        override fun createSocket(host: InetAddress?, port: Int): Socket = createSocket("", port)
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = createSocket("", port)
    }

    /** A java.net.Socket whose bytes travel over one SSH exec channel. */
    private inner class ChannelSocket : Socket() {
        private var channel: ChannelExec? = null
        private var input: InputStream? = null
        private var output: OutputStream? = null
        @Volatile private var closedFlag = false
        private var timeout = 0

        override fun connect(endpoint: SocketAddress?, timeout: Int) {
            val ch = openChannel(if (timeout > 0) timeout else 15_000)
            input = ch.inputStream
            output = ch.outputStream
            ch.connect(if (timeout > 0) timeout else 15_000)
            channel = ch
        }

        override fun connect(endpoint: SocketAddress?) = connect(endpoint, 0)
        override fun getInputStream(): InputStream = input ?: throw SocketException("not connected")
        override fun getOutputStream(): OutputStream = output ?: throw SocketException("not connected")
        override fun isConnected(): Boolean = channel?.isConnected == true
        override fun isClosed(): Boolean = closedFlag
        override fun isInputShutdown(): Boolean = closedFlag
        override fun isOutputShutdown(): Boolean = closedFlag
        override fun close() {
            closedFlag = true
            channel?.disconnect()
        }
        override fun shutdownInput() {}
        override fun shutdownOutput() { try { output?.close() } catch (_: Exception) {} }
        override fun setSoTimeout(timeout: Int) { this.timeout = timeout }
        override fun getSoTimeout(): Int = timeout
        override fun setTcpNoDelay(on: Boolean) {}
        override fun getTcpNoDelay(): Boolean = true
        override fun setKeepAlive(on: Boolean) {}
        override fun getInetAddress(): InetAddress = InetAddress.getLoopbackAddress()
        override fun getLocalAddress(): InetAddress = InetAddress.getLoopbackAddress()
        override fun getPort(): Int = 80
        override fun getLocalPort(): Int = 0
        override fun getRemoteSocketAddress(): SocketAddress = InetSocketAddress(InetAddress.getLoopbackAddress(), 80)
        override fun getLocalSocketAddress(): SocketAddress = InetSocketAddress(InetAddress.getLoopbackAddress(), 0)
    }

    /** Accepts a host's key the first time, then insists on the same key. */
    private inner class TofuRepository : HostKeyRepository {
        override fun check(host: String?, key: ByteArray?): Int {
            if (key == null) return HostKeyRepository.NOT_INCLUDED
            val fp = SshKeys.fingerprint(key)
            val known = keys.knownFingerprint(target.host, target.port)
            return when {
                known == null -> { keys.trust(target.host, target.port, fp); HostKeyRepository.OK }
                known == fp -> HostKeyRepository.OK
                else -> {
                    hostKeyProblem = "The SSH host key of ${target.host} changed (now $fp). If that's expected, forget the old key in the host's settings."
                    HostKeyRepository.CHANGED
                }
            }
        }

        override fun add(hostkey: HostKey?, ui: UserInfo?) {}
        override fun remove(host: String?, type: String?) {}
        override fun remove(host: String?, type: String?, key: ByteArray?) {}
        override fun getKnownHostsRepositoryID(): String = "rex-android"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
    }

    private class PasswordInfo(private val pw: String?) : UserInfo, UIKeyboardInteractive {
        override fun getPassphrase(): String? = null
        override fun getPassword(): String? = pw
        override fun promptPassword(message: String?): Boolean = !pw.isNullOrEmpty()
        override fun promptPassphrase(message: String?): Boolean = false
        override fun promptYesNo(message: String?): Boolean = false
        override fun showMessage(message: String?) {}
        override fun promptKeyboardInteractive(
            destination: String?, name: String?, instruction: String?, prompt: Array<out String>?, echo: BooleanArray?,
        ): Array<String>? {
            if (pw.isNullOrEmpty() || prompt == null) return null
            return Array(prompt.size) { pw }
        }
    }

    companion object {
        private const val TAG = "RexSsh"
        /** The placeholder host used in URLs for connections that go over SSH. */
        const val URL_HOST = "rex-over-ssh.invalid"
    }
}
