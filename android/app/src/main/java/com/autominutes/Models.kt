package com.autominutes

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

fun newId(): String = UUID.randomUUID().toString()
fun now(): String = Instant.now().toString()
fun JSONObject.stringOrNull(key: String): String? = if (has(key) && !isNull(key)) getString(key) else null
fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
fun <T> List<T>.jsonArray(convert: (T) -> Any): JSONArray = JSONArray().also { a -> forEach { a.put(convert(it)) } }

data class AudioPart(val index: Int, val fileName: String, val sizeBytes: Long, val sha256: String, val recordedAt: String? = null) {
    fun json() = JSONObject().put("index", index).put("fileName", fileName).put("sizeBytes", sizeBytes).put("sha256", sha256).put("recordedAt",recordedAt)
    fun manifest() = json().apply { remove("fileName"); remove("recordedAt") }
    companion object { fun parse(j: JSONObject) = AudioPart(j.getInt("index"), j.optString("fileName", "part-${j.getInt("index")}.m4a"), j.getLong("sizeBytes"), j.getString("sha256"),j.stringOrNull("recordedAt")) }
}
data class Speaker(val id: String, val name: String) {
    fun json() = JSONObject().put("id", id).put("name", name)
    companion object { fun parse(j: JSONObject) = Speaker(j.getString("id"), j.getString("name")) }
}
data class Utterance(val id: String, val startMs: Long, val endMs: Long, val speakerId: String?, val text: String) {
    fun json() = JSONObject().put("id", id).put("startMs", startMs).put("endMs", endMs).put("speakerId", speakerId ?: JSONObject.NULL).put("text", text)
    companion object { fun parse(j: JSONObject) = Utterance(j.getString("id"), j.getLong("startMs"), j.getLong("endMs"), j.stringOrNull("speakerId"), j.getString("text")) }
}
data class Revision(val id: String, val kind: String, val createdAt: String, val sourceRawId: String?, val parentId: String?, val origin: String, val utterances: List<Utterance>) {
    fun json() = JSONObject().put("id", id).put("kind", kind).put("createdAt", createdAt).put("sourceRawId", sourceRawId ?: JSONObject.NULL).put("parentId", parentId ?: JSONObject.NULL).put("origin", origin).put("utterances", utterances.jsonArray { it.json() })
    companion object { fun parse(j: JSONObject) = Revision(j.getString("id"), j.getString("kind"), j.getString("createdAt"), j.stringOrNull("sourceRawId"), j.stringOrNull("parentId"), j.getString("origin"), j.getJSONArray("utterances").objects().map(Utterance::parse)) }
}
data class PendingOperation(val method: String, val path: String, val body: String) {
    fun json() = JSONObject().put("method", method).put("path", path).put("body", body)
    companion object { fun parse(j: JSONObject) = PendingOperation(j.getString("method"), j.getString("path"), j.getString("body")) }
}
data class Entry(
    val sourceRecordingId: String? = null,
    val id: String = newId(), val remoteId: String = id, val title: String = "Recording", val kind: String = "memo", val createdAt: String = now(),
    val durationMs: Long = 0, val status: String = "draft", val parts: List<AudioPart> = emptyList(),
    val activePartName: String? = null, val audioVerified: Boolean = false, val receivedParts: List<Int> = emptyList(),
    val speakers: List<Speaker> = emptyList(), val revisions: List<Revision> = emptyList(),
    val currentRawId: String? = null, val currentCleanedId: String? = null, val needsUpdate: Boolean = false,
    val error: String? = null, val pending: List<PendingOperation> = emptyList(), val conflict: Boolean = false,
    val localAudioRemoved: Boolean = false, val deletePending: Boolean = false, val registered: Boolean = false, val uploadRequested: Boolean = false, val destinationId: String? = null, val destinationName: String? = null, val liveUpload: Boolean = false, val liveTranscript: Boolean = false,
) {
    val raw get() = revisions.find { it.id == currentRawId }
    val cleaned get() = revisions.find { it.id == currentCleanedId }
    val canUpload get() = !isDraft && !localAudioRemoved && parts.isNotEmpty()
    val isLocalOnly get() = status == "local_only"
    val isDraft get() = status in setOf("draft", "recording", "paused", "review")
    fun json() = JSONObject().put("sourceRecordingId",sourceRecordingId).put("id",id).put("remoteId",remoteId).put("title",title).put("kind",kind).put("createdAt",createdAt)
        .put("durationMs",durationMs).put("status",status).put("parts",parts.jsonArray { it.json() })
        .put("activePartName",activePartName ?: JSONObject.NULL).put("audioVerified",audioVerified)
        .put("receivedParts",JSONArray(receivedParts)).put("speakers",speakers.jsonArray { it.json() })
        .put("revisions",revisions.jsonArray { it.json() }).put("currentRawId",currentRawId ?: JSONObject.NULL)
        .put("currentCleanedId",currentCleanedId ?: JSONObject.NULL).put("needsUpdate",needsUpdate)
        .put("error",error ?: JSONObject.NULL).put("pending",pending.jsonArray { it.json() }).put("conflict",conflict)
        .put("localAudioRemoved",localAudioRemoved).put("deletePending",deletePending).put("registered",registered).put("uploadRequested",uploadRequested).put("destinationId",destinationId).put("destinationName",destinationName).put("liveUpload",liveUpload).put("liveTranscript",liveTranscript)
    fun manifest() = JSONObject().put("id",id).put("title",title).put("kind",kind).put("createdAt",createdAt)
        .put("durationMs",durationMs).put("parts",parts.jsonArray { it.manifest() })

    fun withServer(j: JSONObject): Entry {
        val remoteRevs = j.optJSONArray("revisions")?.objects()?.map(Revision::parse) ?: emptyList()
        val err = j.opt("error")
        val remoteError = if (err is JSONObject) err.optString("message") else if (err is String) err else null
        val preserveLocal = pending.isNotEmpty() || conflict
        return copy(status = j.optString("status", status), audioVerified = j.optBoolean("audioVerified",audioVerified),
            receivedParts = j.optJSONArray("receivedParts")?.let { a -> (0 until a.length()).map(a::getInt) } ?: receivedParts,
            speakers = if (preserveLocal) speakers else j.optJSONArray("speakers")?.objects()?.map(Speaker::parse) ?: speakers,
            revisions = (remoteRevs + revisions).distinctBy { it.id },
            currentRawId = if (preserveLocal) currentRawId else j.stringOrNull("currentRawId"),
            currentCleanedId = if (preserveLocal) currentCleanedId else j.stringOrNull("currentCleanedId"),
            needsUpdate = if (preserveLocal) needsUpdate else j.optBoolean("needsUpdate"), error = remoteError, registered = true)
    }
    companion object {
        fun parse(j: JSONObject): Entry = Entry(
            sourceRecordingId=j.stringOrNull("sourceRecordingId"),id=j.getString("id"),remoteId=j.optString("remoteId",j.getString("id")),title=j.getString("title"),kind=j.getString("kind"),createdAt=j.getString("createdAt"),
            durationMs=j.getLong("durationMs"),status=if(!j.has("uploadRequested") && !j.optBoolean("registered") && j.getString("status")=="waiting_upload") "local_only" else j.getString("status"),parts=j.getJSONArray("parts").objects().map(AudioPart::parse),
            activePartName=j.stringOrNull("activePartName"),audioVerified=j.optBoolean("audioVerified"),
            receivedParts=j.optJSONArray("receivedParts")?.let { a -> (0 until a.length()).map(a::getInt) } ?: emptyList(),
            speakers=j.optJSONArray("speakers")?.objects()?.map(Speaker::parse) ?: emptyList(),
            revisions=j.optJSONArray("revisions")?.objects()?.map(Revision::parse) ?: emptyList(),
            currentRawId=j.stringOrNull("currentRawId"),currentCleanedId=j.stringOrNull("currentCleanedId"),needsUpdate=j.optBoolean("needsUpdate"),
            error=j.stringOrNull("error"),pending=j.optJSONArray("pending")?.objects()?.map(PendingOperation::parse) ?: emptyList(),
            conflict=j.optBoolean("conflict"),localAudioRemoved=j.optBoolean("localAudioRemoved"),deletePending=j.optBoolean("deletePending"),registered=j.optBoolean("registered"),uploadRequested=j.optBoolean("uploadRequested",j.optBoolean("registered")),destinationId=j.stringOrNull("destinationId"),destinationName=j.stringOrNull("destinationName"),liveUpload=j.optBoolean("liveUpload"),liveTranscript=j.optBoolean("liveTranscript"))
    }
}

fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return if (total >= 3600) "%d:%02d:%02d".format(total / 3600,total / 60 % 60,total % 60) else "%02d:%02d".format(total / 60,total % 60)
}
