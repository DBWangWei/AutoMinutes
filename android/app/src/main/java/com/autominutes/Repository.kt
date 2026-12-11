package com.autominutes

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

class Repository internal constructor(context: Context) {
    private val root = File(context.filesDir,"entries").apply { mkdirs() }
    private val mutable = MutableStateFlow(load())
    val entries = mutable.asStateFlow()
    private fun load(): List<Entry> = root.listFiles()?.filter { it.isDirectory }?.mapNotNull { dir ->
        try { Entry.parse(JSONObject(AtomicFile(File(dir,"entry.json")).openRead().bufferedReader().use { it.readText() })) }
        catch (_: Exception) { null }
    }?.sortedByDescending { it.createdAt } ?: emptyList()
    fun directory(id: String): File { require(id.matches(Regex("[a-fA-F0-9-]{36}"))); return File(root,id).apply { mkdirs() } }
    @Synchronized fun get(id: String): Entry? = mutable.value.find { it.id == id }
    @Synchronized fun put(entry: Entry) {
        val atomic = AtomicFile(File(directory(entry.id),"entry.json"))
        val stream = atomic.startWrite()
        try { stream.write(entry.json().toString().toByteArray(Charsets.UTF_8)); atomic.finishWrite(stream) }
        catch (e: Exception) { atomic.failWrite(stream); throw e }
        mutable.value = (mutable.value.filterNot { it.id == entry.id } + entry).sortedByDescending { it.createdAt }
    }
    @Synchronized fun update(id: String, transform: (Entry) -> Entry) { get(id)?.let { put(transform(it)) } }
    @Synchronized fun remove(id: String) { directory(id).deleteRecursively(); mutable.value = mutable.value.filterNot { it.id == id } }
    fun file(entry: Entry, part: AudioPart) = File(directory(entry.id),part.fileName)
    @Synchronized fun saveDraft(id: String, title: String, multiple: Boolean) {
        update(id) { e -> require(e.parts.isNotEmpty()) { "No playable audio was saved." }; e.copy(title=title.ifBlank { "Recording" },kind=if(multiple) "meeting" else "memo",status="local_only",uploadRequested=false,activePartName=null) }
    }
    @Synchronized fun requestUpload(id: String) {
        update(id) { e ->
            require(!e.isDraft && !e.deletePending && e.parts.isNotEmpty()) { "Save playable audio before uploading." }
            if(e.isLocalOnly) e.copy(status="waiting_upload",uploadRequested=true,error=null) else e
        }
    }
    // Each destination owns its own files and retry/withdrawal state.
    @Synchronized fun copyForDelivery(id: String): Entry {
        val source=get(id) ?: error("录音不存在")
        require(source.canUpload) { "请先保存录音，并保留本地音频。" }
        val copy=Entry(sourceRecordingId=source.sourceRecordingId ?: source.id,
            title=source.title,kind=source.kind,createdAt=source.createdAt,
            durationMs=source.durationMs,status="local_only",parts=source.parts)
        try {
            source.parts.forEach { part ->
                val original=file(source,part)
                check(original.exists() && original.length()==part.sizeBytes && hash(original)==part.sha256) { "本地音频缺失或已改变" }
                val destination=file(copy,part)
                try { android.system.Os.link(original.absolutePath,destination.absolutePath) }
                catch (_: Exception) { /* Filesystems without hard links use a private copy. */ }
                if(!destination.exists()) original.copyTo(destination,overwrite=true)
            }
            put(copy)
            return copy
        } catch (e: Exception) { directory(copy.id).deleteRecursively();throw e }
    }
    @Synchronized fun edit(id: String, source: Revision, utterances: List<Utterance>, origin: String="edit") {
        update(id) { e ->
            val currentId = if(source.kind=="raw") e.currentRawId else e.currentCleanedId
            require(origin=="restore" || source.id==currentId) { "Restore this historical revision before editing it." }
            val revision = source.copy(id=newId(),createdAt=now(),parentId=currentId,origin=origin,utterances=utterances)
            val body = revision.json().put("baseRevisionId",currentId ?: JSONObject.NULL)
            body.remove("createdAt");body.remove("parentId")
            e.copy(revisions=e.revisions+revision,currentRawId=if(source.kind=="raw") revision.id else e.currentRawId,
                currentCleanedId=if(source.kind=="cleaned") revision.id else e.currentCleanedId,
                needsUpdate=if(source.kind=="raw") e.cleaned!=null else revision.sourceRawId!=e.currentRawId,
                pending=e.pending+PendingOperation("POST","/v1/entries/$id/revisions",body.toString()))
        }
    }
    @Synchronized fun command(id: String, path: String, body: JSONObject) {
        if(path in setOf("cleanup","reprocess","retry","cancel") && !body.has("requestId")) body.put("requestId",newId())
        update(id) { e -> e.copy(pending=e.pending+PendingOperation("POST","/v1/entries/$id/$path",body.toString())) }
    }
    @Synchronized fun removePhoneAudio(id: String) {
        update(id) { e ->
            require(e.audioVerified && e.registered && !e.isDraft) { "The Mac must verify its audio copy first." }
            val audio=e.parts.map { file(e,it) }+File(directory(id),"download.m4a")
            audio.forEach { check(!it.exists() || it.delete()) { "Could not remove phone audio. Retry after checking storage access." } }
            e.copy(localAudioRemoved=true)
        }
    }
    companion object {
        @Volatile private var instance: Repository? = null
        fun get(context: Context) = instance ?: synchronized(this) { instance ?: Repository(context.applicationContext).also { instance=it } }
        fun hash(file: File): String {
            val digest=MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input -> val buffer=ByteArray(65536); while(true) { val count=input.read(buffer); if(count<0) break; digest.update(buffer,0,count) } }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
