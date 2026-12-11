package com.autominutes

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

fun queueWithdrawal(context: Context,target: Pairing,remoteId: String,localId: String?) {
    PairingStore(context,"withdraw-$remoteId.enc").save(target)
    localId?.let { id ->
        Repository.get(context).update(id) {it.copy(deletePending=true,error=null)}
        WorkManager.getInstance(context).cancelUniqueWork("sync-$id")
    }
    val work=OneTimeWorkRequestBuilder<WithdrawalWorker>().setInputData(workDataOf("remoteId" to remoteId,"localId" to localId))
        .setBackoffCriteria(BackoffPolicy.LINEAR,30,TimeUnit.SECONDS).build()
    WorkManager.getInstance(context).enqueueUniqueWork("withdraw-$remoteId",ExistingWorkPolicy.KEEP,work)
}
class WithdrawalWorker(context: Context,params: WorkerParameters): CoroutineWorker(context,params) {
    override suspend fun doWork(): Result=withContext(Dispatchers.IO) {
        val remote=inputData.getString("remoteId") ?: return@withContext Result.failure()
        val local=inputData.getString("localId")
        val store=PairingStore(applicationContext,"withdraw-$remote.enc")
        val target=store.load() ?: return@withContext Result.failure()
        fun withdrawn() {
            local?.let { id ->
                val repo=Repository.get(applicationContext)
                val entry=repo.get(id)
                // A per-group copy only exists for this upload; drop it with its hard-linked audio.
                if(entry?.sourceRecordingId!=null) { repo.remove(id);PairingStore(applicationContext,"destination-$id.enc").clear() }
                else repo.update(id) {e->e.copy(status="local_only",deletePending=false,uploadRequested=false,audioVerified=false,registered=false,receivedParts=emptyList(),remoteId=newId(),error=null,liveUpload=false,destinationId=null,destinationName=null)}
            }
            store.clear()
        }
        try {
            Api(target).request("DELETE","/v1/spaces/captures/$remote")
            withdrawn();Result.success()
        } catch(e: Exception) {
            if(e is ApiException && e.code in setOf(404,410)) { withdrawn();return@withContext Result.success() }
            val permanent=e is ApiException && e.code in setOf(401,403,422)
            local?.let {Repository.get(applicationContext).update(it) {v->v.copy(deletePending=if(permanent) false else v.deletePending,
                error=if(permanent)"撤回失败：组凭证已失效或无权限（${(e as ApiException).code}）" else "撤回未完成，联网后自动重试")}}
            if(permanent) { store.clear();Result.failure() } else Result.retry()
        }
    }
}

/**
 * Delete a recording from this phone: the original and every per-group copy.
 * Audio already received by a group stays on the server; unfinished uploads are cancelled
 * and any partial server copy is withdrawn so the teacher never sees a broken recording.
 */
fun deleteFromPhone(context: Context,sourceId: String) {
    val repo=Repository.get(context)
    val family=repo.entries.value.filter {it.id==sourceId||it.sourceRecordingId==sourceId}
    check(family.none {it.isDraft&&it.status!="review"}) { "请先结束录音，再删除。" }
    for(e in family) {
        WorkManager.getInstance(context).cancelUniqueWork("sync-${e.id}")
        val target=PairingStore(context,"destination-${e.id}.enc").load()
        if(target!=null&&e.registered&&!e.audioVerified&&!e.deletePending) queueWithdrawal(context,target,e.remoteId,null)
        if(!e.deletePending) PairingStore(context,"destination-${e.id}.enc").clear()
        repo.remove(e.id)
    }
}
