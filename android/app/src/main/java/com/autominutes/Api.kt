package com.autominutes

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

data class Pairing(val host: String, val port: Int, val fingerprint: String, val token: String, val spaceId: String? = null, val spaceTitle: String? = null, val groupName: String? = null, val discussionId: String? = null, val discussionTitle: String? = null, val teacherName: String? = null, val memberStatus: String = "joined") {
    fun json() = JSONObject().put("host",host).put("port",port).put("fingerprint",fingerprint).put("token",token).put("spaceId",spaceId).put("spaceTitle",spaceTitle).put("groupName",groupName).put("discussionId",discussionId).put("discussionTitle",discussionTitle).put("teacherName",teacherName).put("memberStatus",memberStatus)
    companion object { fun parse(j: JSONObject) = Pairing(j.getString("host"),j.getInt("port"),j.getString("fingerprint"),j.optString("token"),j.stringOrNull("spaceId"),j.stringOrNull("spaceTitle"),j.stringOrNull("groupName"),j.stringOrNull("discussionId"),j.stringOrNull("discussionTitle"),j.stringOrNull("teacherName"),j.optString("memberStatus","joined")) }
}
// Both endpoints belong to this deployment. Only an existing group membership
// pinned to the old Mac certificate can be carried over with its original token.
internal fun Pairing.afterCampusMigration(): Pairing {
    val oldPin = "7059d07a8a8277278962e3d5b39e361137b27314b515c4eaff13cda42162e212"
    if (spaceId.isNullOrBlank() || token.isBlank() || host != "10.4.180.64" ||
        port != 8765 || !fingerprint.equals(oldPin, ignoreCase = true)
    ) return this
    return copy(
        host = "10.120.17.1",
        fingerprint = "fd2a037a2e60cfabd22a51d8668bb8ec8d79fdd92db46dda1e46644ebc7a3308"
    )
}

class PairingStore(context: Context, name: String = "pairing.enc") {
    private val atomic = AtomicFile(File(context.filesDir,name))
    private fun key(): SecretKey {
        val ks=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("autominutes-pairing",null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("autominutes-pairing",KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun load(): Pairing? = try {
        val bytes=Base64.decode(atomic.openRead().bufferedReader().use { it.readText() },Base64.NO_WRAP)
        val iv=bytes.copyOfRange(0,12)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,iv)) }
        Pairing.parse(JSONObject(String(cipher.doFinal(bytes.copyOfRange(12,bytes.size)),Charsets.UTF_8))).afterCampusMigration()
    } catch (_: Exception) { null }
    fun save(pairing: Pairing) {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE,key()) }
        val encrypted=cipher.iv+cipher.doFinal(pairing.json().toString().toByteArray(Charsets.UTF_8))
        val out=atomic.startWrite()
        try { out.write(Base64.encode(encrypted,Base64.NO_WRAP)); atomic.finishWrite(out) }
        catch(e: Exception) { atomic.failWrite(out); throw e }
    }
    fun clear() = atomic.delete()
}
class ApiException(val code: Int, message: String): IOException(message)

class Api(private val pairing: Pairing) {
    private val client: OkHttpClient
    init {
        require(pairing.port in 1..65535)
        val base=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .connectTimeout(8,TimeUnit.SECONDS).readTimeout(60,TimeUnit.SECONDS).writeTimeout(60,TimeUnit.SECONDS)
        if(pairing.fingerprint.isBlank()) {
            // Public HTTPS uses Android's trust roots and hostname validation.
            client=base.build()
        } else {
        require(pairing.fingerprint.matches(Regex("[a-fA-F0-9]{64}"))) { "Pairing fingerprint is invalid." }
        val expected=pairing.fingerprint.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val trust = object: X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<out X509Certificate>?,authType: String?) { throw CertificateException("Client certificates are not used.") }
            override fun checkServerTrusted(chain: Array<out X509Certificate>?,authType: String?) {
                val cert=chain?.firstOrNull() ?: throw CertificateException("Missing server certificate.")
                cert.checkValidity()
                if(!MessageDigest.isEqual(expected,MessageDigest.getInstance("SHA-256").digest(cert.encoded))) throw CertificateException("The Mac certificate does not match the pairing fingerprint.")
            }
        }
        val ssl=SSLContext.getInstance("TLS").apply { init(null,arrayOf(trust),SecureRandom()) }
        client=OkHttpClient.Builder().sslSocketFactory(ssl.socketFactory,trust)
            // Identity is the exact pinned leaf certificate, including for LAN IP changes.
            .hostnameVerifier { _, session ->
                val cert=session.peerCertificates.firstOrNull() as? X509Certificate
                cert!=null && MessageDigest.isEqual(expected,MessageDigest.getInstance("SHA-256").digest(cert.encoded))
            }.followRedirects(false).followSslRedirects(false)
            .connectTimeout(8,TimeUnit.SECONDS).readTimeout(60,TimeUnit.SECONDS).writeTimeout(60,TimeUnit.SECONDS).build()
        }
    }
    private fun url(path: String): String {
        require(path.startsWith("/"))
        val host=if(pairing.host.contains(':')) "[${pairing.host}]" else pairing.host
        return "https://$host:${pairing.port}$path"
    }
    private fun builder(path: String) = Request.Builder().url(url(path)).apply {
        if(pairing.token.isNotEmpty()) header("Authorization","Bearer ${pairing.token}")
    }
    fun request(method: String,path: String,body: JSONObject?=null): JSONObject {
        val payload=if(method in setOf("GET","HEAD","DELETE")) null else (body ?: JSONObject()).toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        client.newCall(builder(path).method(method,payload).build()).execute().use { response ->
            val text=response.body?.string().orEmpty()
            if(!response.isSuccessful) {
                val detail=runCatching { JSONObject(text).opt("detail")?.toString() ?: text }.getOrDefault(text).take(700)
                throw ApiException(response.code,detail.ifBlank { "Mac returned HTTP ${response.code}." })
            }
            return if(text.isBlank()) JSONObject() else JSONObject(text)
        }
    }
    fun upload(entryId: String,part: AudioPart,file: File) {
        client.newCall(builder("/v1/entries/$entryId/parts/${part.index}")
            .put(file.asRequestBody("application/octet-stream".toMediaType())).build()).execute().use { response ->
            val text=response.body?.string().orEmpty()
            if(!response.isSuccessful) throw ApiException(response.code,"Audio transfer: ${text.take(500)}")
            val receipt=JSONObject(text)
            check(receipt.getString("sha256").equals(part.sha256,true) && receipt.getLong("sizeBytes")==part.sizeBytes) { "The Mac did not verify this audio part." }
        }
    }
    fun uploadCapture(entryId: String,part: AudioPart,file: File): JSONObject {
        client.newCall(builder("/v1/spaces/captures/$entryId/parts/${part.index}")
            .put(file.asRequestBody("audio/mp4".toMediaType())).build()).execute().use { response ->
            val text=response.body?.string().orEmpty()
            if(!response.isSuccessful) throw ApiException(response.code,"Audio transfer: ${text.take(500)}")
            val receipt=JSONObject(text)
            val saved=receipt.getJSONArray("parts").getJSONObject(part.index)
            check(saved.getString("sha256")==part.sha256 && saved.getLong("sizeBytes")==part.sizeBytes) { "Audio receipt does not match." }
            check(receipt.getJSONArray("receivedParts").let { a -> (0 until a.length()).any { a.getInt(it)==part.index } }) { "Audio part was not acknowledged." }
            return receipt
        }
    }
    fun download(id: String,file: File) {
        client.newCall(builder("/v1/entries/$id/audio").build()).execute().use { response ->
            if(!response.isSuccessful) throw ApiException(response.code,"Audio is not available on the Mac yet.")
            val body=response.body ?: throw IOException("Empty audio response.")
            val temporary=File(file.parentFile,file.name+".partial")
            try {
                var total=0L
                body.byteStream().use { input -> temporary.outputStream().use { output ->
                    val buffer=ByteArray(65536)
                    while(true) { val n=input.read(buffer); if(n<0) break; total+=n; check(total<512L*1024*1024) { "Audio download exceeds the supported size." }; output.write(buffer,0,n) }
                    output.fd.sync()
                } }
                check(total>0 && (body.contentLength()<0 || body.contentLength()==total)) { "Audio download was interrupted." }
                check(temporary.renameTo(file)) { "Could not save downloaded audio." }
            } finally { temporary.delete() }
        }
    }
    companion object {
        fun joinSpace(raw: String, memberships: List<Pairing> = emptyList()): Pairing {
            val uri=Uri.parse(raw.trim())
            require(uri.scheme=="autominutes" && uri.host=="join") { "Open or paste an AutoMinutes invitation link." }
            val endpoint=Uri.parse(uri.getQueryParameter("server") ?: error("Server address is missing."))
            require(endpoint.scheme=="https" && endpoint.host!=null && endpoint.userInfo==null && endpoint.query==null && endpoint.fragment==null && endpoint.path in listOf(null,"","/")) { "Invitation must use an HTTPS server address." }
            val candidate=Pairing(endpoint.host!!,if(endpoint.port==-1) 443 else endpoint.port,uri.getQueryParameter("fingerprint").orEmpty(),"")
            val invitation=uri.getQueryParameter("invitation") ?: error("Invitation is missing.")
            val result=Api(candidate).request("POST","/v1/spaces/join",JSONObject().put("invitation",invitation).put("resumeTokens",memberships.filter { it.host==candidate.host && it.port==candidate.port && it.fingerprint==candidate.fingerprint }.map { it.token }.jsonArray { it }).put("deviceName","${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"))
            val joined=candidate.copy(token=result.getString("deviceToken"),spaceId=result.getString("spaceId"),spaceTitle=result.getString("spaceTitle"),groupName=result.stringOrNull("groupName"),discussionId=result.stringOrNull("discussionId"),discussionTitle=result.stringOrNull("discussionTitle"))
            val membership=Api(joined).request("GET","/v1/spaces/membership")
            return joined.copy(spaceTitle=membership.getString("path"),groupName=null,discussionTitle=null,teacherName=membership.stringOrNull("teacherName"),memberStatus=membership.getString("status"))
        }
        fun parseUri(raw: String): Pair<Pairing,String> {
            val uri=Uri.parse(raw.trim())
            require(uri.scheme=="autominutes" && uri.host=="pair") { "Paste the pairing link shown by the Mac service." }
            val host=uri.getQueryParameter("host") ?: error("Pairing host is missing.")
            require(!host.contains('/') && !host.contains('@') && !host.contains('#') && !host.contains('?'))
            val fingerprint=uri.getQueryParameter("fingerprint") ?: error("Certificate fingerprint is missing.")
            val code=uri.getQueryParameter("code") ?: error("Pairing code is missing.")
            return Pairing(host,uri.getQueryParameter("port")?.toInt() ?: 8765,fingerprint,"") to code
        }
        fun pair(raw: String): Pairing {
            val (candidate,code)=parseUri(raw)
            require(InetAddress.getAllByName(candidate.host).any { it.isSiteLocalAddress || it.isLinkLocalAddress || it.address.first().toInt() and 0xfe == 0xfc }) { "Use your Mac's local-network address." }
            val result=Api(candidate).request("POST","/v1/pair",JSONObject().put("code",code).put("deviceName","${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"))
            return candidate.copy(token=result.getString("deviceToken"))
        }
    }
}
