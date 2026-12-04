package com.autominutes

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.security.MessageDigest
import org.json.JSONObject

/** Server + credential + capture scopes prevent cached manuscripts leaking across destinations. */
class TranscriptCache(context: Context, target: Pairing, id: String) {
    private val key = MessageDigest.getInstance("SHA-256").digest(
        "${target.host}:${target.port}/${if(target.spaceId?.startsWith("personal:")==true)target.spaceId else target.token}/$id".toByteArray()).joinToString("") { "%02x".format(it) }
    private val directory = File(context.filesDir,"transcripts").apply { mkdirs() }
    private val file = AtomicFile(File(directory,"$key.json"))
    fun read(): JSONObject? = synchronized(lock) { runCatching { JSONObject(file.openRead().bufferedReader().use { it.readText() }) }.getOrNull() }
    fun write(value: JSONObject) = synchronized(lock) {
        if(value.optString("status") !in setOf("live","ready")) return@synchronized
        if(read()?.optString("status")=="ready" && value.optString("status")=="live") return@synchronized
        writeFile(file,value)
        if(value.optString("status")=="live") writeFile(AtomicFile(File(directory,"$key-live.json")),value)
    }
    fun clear() = synchronized(lock) { file.delete();AtomicFile(File(directory,"$key-live.json")).delete() }
    private fun writeFile(target: AtomicFile,value: JSONObject) {
        val out=target.startWrite()
        try { out.write(value.toString().toByteArray());target.finishWrite(out) }
        catch(e: Exception) {target.failWrite(out);throw e}
    }
    companion object { private val lock=Any() }
}
