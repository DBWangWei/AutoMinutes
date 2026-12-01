package com.autominutes

import android.content.Context
import android.media.MediaMetadataRetriever
import androidx.work.ListenableWorker.Result
import org.json.JSONObject

fun requestDelivery(context: Context,repo: Repository,id: String, target: Pairing? = PairingStore(context,"space.enc").load()) {
    val entry=repo.get(id) ?: error("Recording not found")
    if(!entry.isLocalOnly) return
    if(target!=null) {
        require(!entry.isDraft && entry.parts.isNotEmpty()) { "Save audio before uploading." }
        // Freeze encrypted credentials per recording. Switching spaces cannot redirect retries.
        PairingStore(context,"destination-$id.enc").save(target)
        repo.update(id) { it.copy(destinationId=target.spaceId,destinationName=target.groupLabel()) }
    } else {
        require(entry.parts.all { it.fileName.endsWith(".m4a") }) { "导入的音频请通过接收空间上传。" }
        val direct=PairingStore(context).load() ?: error("请先连接接收空间或服务器。")
        PairingStore(context,"destination-$id.enc").save(direct)
        repo.update(id) { it.copy(destinationId="direct",destinationName=direct.host) }
    }
    repo.requestUpload(id)
}

fun syncSpace(context: Context,repo: Repository,id: String): Result {
    val expectedRemote=repo.get(id)?.remoteId
    try {
        val entry=repo.get(id) ?: return Result.success()
        if(entry.deletePending || entry.isLocalOnly || (entry.isDraft && !entry.liveUpload)) return Result.success()
        val target=PairingStore(context,"destination-$id.enc").load() ?: error("上传目标凭证丢失，请重新连接接收空间。")
        check(target.spaceId==entry.destinationId) { "Upload destination differs from the selected space." }
        val api=Api(target)
        if(entry.liveUpload) runCatching { api.request("POST","/v1/spaces/heartbeat",JSONObject()
            .put("state",when(entry.status) { "recording"->"recording"; "paused"->"paused"; else->"uploading" })
            .put("recordedMs",entry.durationMs)) }
        val root="/v1/spaces/captures/${entry.remoteId}"
        var remote=api.request("POST","/v1/spaces/captures",JSONObject().put("id",entry.remoteId).put("title",entry.title).put("createdAt",entry.createdAt).put("discussionId",target.discussionId))
        fun received(value: JSONObject): List<Int> = value.getJSONArray("receivedParts").let { a -> (0 until a.length()).map(a::getInt) }
        repo.update(id) { if(it.deletePending || it.remoteId!=entry.remoteId) it else it.copy(registered=true,receivedParts=received(remote),error=null) }
        for(part in entry.parts) {
            if(repo.get(id)?.deletePending!=false) return Result.success()
            if(part.index in received(remote)) continue
            val file=repo.file(entry,part)
            check(file.exists() && file.length()==part.sizeBytes && Repository.hash(file)==part.sha256) { "本地音频缺失或已改变。" }
            val retriever=MediaMetadataRetriever()
            val duration=try { retriever.setDataSource(file.absolutePath);retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: error("Cannot read audio duration") } finally { retriever.release() }
            api.request("POST","$root/parts",part.manifest().put("durationMs",duration).put("extension",file.extension.lowercase()))
            remote=api.uploadCapture(entry.remoteId,part,file)
            repo.update(id) { if(it.deletePending || it.remoteId!=entry.remoteId) it else it.copy(receivedParts=received(remote),error=null) }
        }
        if(entry.isDraft) return Result.success()
        val receipt=api.request("POST","$root/complete",JSONObject().put("partCount",entry.parts.size))
        check(receipt.getString("status")=="received")
        repo.update(id) { if(it.deletePending || it.remoteId!=entry.remoteId) it else it.copy(status="received",audioVerified=true,receivedParts=received(receipt),error=null) }
        if(entry.liveUpload) runCatching { api.request("POST","/v1/spaces/heartbeat",JSONObject().put("state","finished").put("recordedMs",entry.durationMs)) }
        return Result.success()
    } catch(e: Exception) {
        repo.update(id) { if(it.deletePending || it.remoteId!=expectedRemote || it.isLocalOnly) it else it.copy(error=e.message ?: "等待连接接收空间") }
        return if(e is ApiException && e.code in setOf(401,403,404,410,422)) Result.failure() else Result.retry()
    }
}
