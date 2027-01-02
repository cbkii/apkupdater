package com.apkupdater.tracked

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.Identity
import com.jcraft.jsch.JSch
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.RSAPublicKey

private fun fields(vararg parts: ByteArray): ByteArray {
    val stream = ByteArrayOutputStream()
    val out = DataOutputStream(stream)
    parts.forEach { out.writeInt(it.size); out.write(it) }
    return stream.toByteArray()
}

// JSch asks Android Keystore to sign the handshake. No exported private key.
internal class AppIdentity(private val pub: RSAPublicKey, private val key: PrivateKey) : Identity {
    override fun getName() = "APKUpdater"
    override fun getAlgName() = "ssh-rsa"
    override fun getPublicKeyBlob() = fields(algName.toByteArray(),pub.publicExponent.toByteArray(),pub.modulus.toByteArray())
    override fun getSignature(data: ByteArray): ByteArray? = null
    override fun getSignature(data: ByteArray, alg: String): ByteArray? {
        val name = when (alg) {
            "rsa-sha2-256" -> "SHA256withRSA"
            "rsa-sha2-512" -> "SHA512withRSA"
            else -> return null
        }
        val signer = Signature.getInstance(name)
        signer.initSign(key)
        signer.update(data)
        return fields(alg.toByteArray(), signer.sign())
    }
    override fun clear() {}
    override fun setPassphrase(passphrase: ByteArray?) = false
    override fun isEncrypted() = false
}

object PrivateSSH {
    class Unavailable(val status:Int):java.io.IOException()
    class Busy : java.io.IOException("Source check already in progress")
    private const val ALIAS = "tracked-v1"
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    @Synchronized private fun identity(create: Boolean): AppIdentity {
        val vault = store()
        if (!vault.containsAlias(ALIAS)) {
            check(create) { "Pair this device first" }
            KeyPairGenerator.getInstance("RSA","AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_SIGN)
                    .setKeySize(3072).setDigests("SHA-256","SHA-512")
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1).build())
                generateKeyPair()
            }
        }
        return AppIdentity(vault.getCertificate(ALIAS).publicKey as RSAPublicKey,
            vault.getKey(ALIAS,null) as PrivateKey)
    }
    fun publicKey(): String = "ssh-rsa " + Base64.encodeToString(identity(true).publicKeyBlob, Base64.NO_WRAP)
    fun forget() = store().deleteEntry(ALIAS)
    fun parse(spec: String): List<String> {
        val parts = spec.trim().split(Regex("\\s+"))
        require(parts.size == 3 && parts[0].matches(Regex("[a-z_][a-z0-9_-]{0,31}")))
        val ip = parts[1].split('.').map { it.toInt() }
        require(ip.size == 4 && ip[0] == 100 && ip[1] in 64..127 && ip.all { it in 0..255 } &&
            ip.joinToString(".") == parts[1])
        require(parts[2].matches(Regex("[A-Za-z0-9+/]{240,1100}={0,2}")))
        return parts
    }

    fun <T> request(store: Tracked, spec: String, command: String, read: (InputStream)->T): T {
        require(command.matches(Regex("upstream2 [A-Za-z0-9_-]{10,12000}")) || command=="manage2" || command.matches(Regex("pilot2 [0-9a-f]{64} [0-9]{1,15} [a-zA-Z0-9._]{3,220}")) || command.matches(Regex("tune2 [0-9a-f]{64}( [0-9]{1,5}){4}")) ||
            command.matches(Regex("alias2 [0-9a-f]{64} [A-Za-z0-9_-]{4,4096}")) ||
            command=="profiles2" || command=="profiles3" || command.matches(Regex("sync2 [A-Za-z0-9_-]{10,48000}")) ||
            command.matches(Regex("catalog[23] [a-f0-9]{64}( [A-Za-z0-9._]{3,220})?")) ||
            command.matches(Regex("post4 [a-f0-9]{64} [a-f0-9]{32} [A-Za-z0-9._]{3,220} [a-f0-9]{64}")) ||
            command.matches(Regex("rock4 [a-f0-9]{64} [a-f0-9]{32} [A-Za-z0-9._]{3,220}")) ||
            command.matches(Regex("catalog4 [a-f0-9]{64} [a-f0-9]{32}( [A-Za-z0-9._]{3,220})?")) ||
            command.matches(Regex("recover4 [a-f0-9]{64} [a-f0-9]{32}")) ||
            command.matches(Regex("fetch2 [a-f0-9]{64} [a-f0-9]{64}")))
        val (user,overlay,pin) = parse(spec)
        val lan=store.homeLan
        val network=ServerRoute.current(store.app)
        val wifi=network?.device?.takeIf{ServerRoute.reason(lan,store.homeClient,store.router,network)==null}
        val key=identity(false)
        val session=ServerRoute.connect(overlay,lan,wifi){host,local->
            check(spec==store.server && store.enabled && !Thread.currentThread().isInterrupted)
            val client = JSch()
            client.setKnownHosts("$host ssh-rsa $pin\n".byteInputStream())
            client.addIdentity(key,null)
            val session = client.getSession(user,host,22)
            session.setConfig("StrictHostKeyChecking","yes")
            session.setConfig("PreferredAuthentications","publickey")
            session.setConfig("server_host_key","rsa-sha2-512,rsa-sha2-256")
            session.setConfig("PubkeyAcceptedAlgorithms","rsa-sha2-512,rsa-sha2-256")
            session.setConfig("kex","ecdh-sha2-nistp256,ecdh-sha2-nistp384")
            session.setConfig("cipher.c2s","aes128-ctr,aes256-ctr")
            session.setConfig("cipher.s2c","aes128-ctr,aes256-ctr")
            if(local!=null)session.setSocketFactory(object:com.jcraft.jsch.SocketFactory {
                override fun createSocket(address:String,port:Int):java.net.Socket {
                    val socket=java.net.Socket()
                    try{
                        socket.connect(java.net.InetSocketAddress(address,port),1800)
                        if(socket.localAddress.hostAddress!=local || ServerRoute.current(store.app)!=network)throw java.io.IOException("Wi-Fi route changed")
                        return socket
                    }catch(e:Exception){socket.close();throw e}
                }
                override fun getInputStream(socket:java.net.Socket)=socket.getInputStream()
                override fun getOutputStream(socket:java.net.Socket)=socket.getOutputStream()
            })
            try{
                session.connect(if(local!=null)4500 else 12000)
                if(local!=null && network!=null){
                    if(ServerRoute.current(store.app)!=network || store.homeLan!=lan ||
                        ServerRoute.reason(lan,store.homeClient,store.router,network)!=null)
                        throw java.io.IOException("Wi-Fi changed during authentication")
                    store.rememberHome(lan,network)
                }
                store.connectedVia(if(local!=null)"Home LAN" else "Tailscale")
                session
            }catch(e:Exception){session.disconnect();throw e}
        }
        try {
            check(spec==store.server && store.enabled && !Thread.currentThread().isInterrupted)
            session.serverAliveInterval = 15000
            session.serverAliveCountMax = 25
            val channel = session.openChannel("exec") as ChannelExec
            try {
                channel.setCommand(command)
                val input = channel.inputStream
                channel.connect(12000)
                val result = runCatching { input.use(read) }
                for (i in 0..99) {
                    if (channel.isClosed) break
                    Thread.sleep(20)
                }
                if (channel.exitStatus==73) throw Busy()
                if(channel.exitStatus!=0) throw Unavailable(channel.exitStatus)
                return result.getOrThrow()
            } finally { channel.disconnect() }
        } finally { session.disconnect() }
    }
}
