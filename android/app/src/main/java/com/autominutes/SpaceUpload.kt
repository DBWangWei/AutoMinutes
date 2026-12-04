package com.autominutes

import android.content.Context
import androidx.work.ListenableWorker.Result
import org.json.JSONObject

@Synchronized
fun requestDelivery(context: Context,repo: Repository,id: String, target: Pairing? = null): String {
    val source=repo.get(id) ?: error("Recording not found")
    require(source.canUpload) { "请先保存录音，并保留本地音频。" }
    val destination=target ?: error("请为这次上传选择一个组。")
    require(destination.memberStatus=="joined") { "目标组暂时不允许上传。" }
    if(destination.spaceId?.startsWith("personal:")!=true && PairingStore(context,"personal-source.enc").load()==null) PairingStore(context,"personal-source.enc").save(destination)
    val sourceId=source.sourceRecordingId ?: source.id
    val existing=repo.entries.value.firstOrNull { entry ->
        (entry.id==sourceId || entry.sourceRecordingId==sourceId) && !entry.isLocalOnly &&
            PairingStore(context,"destination-${entry.id}.enc").load()?.let {
                it.host==destination.host && it.port==destination.port && it.spaceId==destination.spaceId && (it.token==destination.token || destination.spaceId?.startsWith("personal:")==true)
            }==true
    }
    if(existing!=null) {
        check(!existing.deletePending) { "该组的上传正在撤回，请完成后再试。" }
        return existing.id
    }
    val entry=if(source.isLocalOnly && !source.deletePending) source else repo.copyForDelivery(id)
    PairingStore(context,"destination-${entry.id}.enc").save(destination)
    repo.update(entry.id) { it.copy(destinationId=destination.spaceId,destinationName=destination.groupLabel()) }
    repo.requestUpload(entry.id)
    return entry.id
}

fun syncSpace(context: Context,repo: Repository,id: String): Result {
    val expectedRemote=repo.get(id)?.remoteId
    try {
        val entry=repo.get(id) ?: return Result.success()
        if(entry.deletePending || entry.isLocalOnly || entry.audioVerified || (entry.isDraft && !entry.liveUpload)) return Result.success()
        val target=PairingStore(context,"destination-$id.enc").load() ?: error("上传目标凭证丢失，请重新连接接收空间。")
        check(target.spaceId==entry.destinationId) { "Upload destination differs from the selected space." }
        val api=Api(target)
        if(entry.liveUpload) runCatching { api.request("POST","/v1/spaces/heartbeat",JSONObject()
            .put("state",when(entry.status) { "recording"->"recording"; "paused"->"paused"; else->"uploading" })
            .put("recordedMs",entry.durationMs).put("captureId",entry.remoteId)) }
        val root="/v1/spaces/captures/${entry.remoteId}"
        var remote=api.request("POST","/v1/spaces/captures",JSONObject().put("id",entry.remoteId).put("title",entry.title).put("createdAt",entry.createdAt).put("discussionId",target.discussionId).put("liveUpload",entry.liveUpload).apply { if(entry.liveTranscript) put("liveTranscript",true) })
        fun received(value: JSONObject): List<Int> = value.getJSONArray("receivedParts").let { a -> (0 until a.length()).map(a::getInt) }
        repo.update(id) { if(it.deletePending || it.remoteId!=entry.remoteId) it else it.copy(registered=true,receivedParts=received(remote),error=null) }
        for(part in entry.parts) {
            if(repo.get(id)?.deletePending!=false) return Result.success()
            if(part.index in received(remote)) continue
            val file=repo.file(entry,part)
            check(file.exists() && file.length()==part.sizeBytes && Repository.hash(file)==part.sha256) { "本地音频缺失或已改变。" }
            // Keep the metadata duration used by earlier versions for already declared parts.
            val duration = RecordingService.playableDuration(file).takeIf { it > 0 }
                ?: readAudioDuration(file) ?: error("无法读取本地音频的时长。")
            api.request("POST","$root/parts",part.manifest().put("durationMs",duration).put("extension",file.extension.lowercase()).put("recordedAt",part.recordedAt))
            remote=api.uploadCapture(entry.remoteId,part,file)
            repo.update(id) { if(it.deletePending || it.remoteId!=entry.remoteId) it else it.copy(receivedParts=received(remote),error=null) }
        }
        if(entry.isDraft) return Result.success()
        val receipt=api.request("POST","$root/complete",JSONObject().put("partCount",entry.parts.size))
        check(receipt.getString("status")=="received")
        repo.update(id) { if(it.deletePending || it.remoteId!=entry.remoteId) it else it.copy(status="received",audioVerified=true,receivedParts=received(receipt),error=null) }
        if(entry.liveUpload) runCatching { api.request("POST","/v1/spaces/heartbeat",JSONObject().put("state","finished").put("recordedMs",entry.durationMs).put("captureId",entry.remoteId)) }
        return Result.success()
    } catch(e: Exception) {
        repo.update(id) { if(it.deletePending || it.remoteId!=expectedRemote || it.isLocalOnly) it else it.copy(error=e.message ?: "等待连接接收空间") }
        return if(e is ApiException && e.code in setOf(401,403,404,410,422)) Result.failure() else Result.retry()
    }
}
