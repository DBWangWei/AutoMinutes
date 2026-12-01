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
        try {
            Api(target).request("DELETE","/v1/spaces/captures/$remote")
            local?.let { Repository.get(applicationContext).update(it) {e->e.copy(status="local_only",deletePending=false,uploadRequested=false,audioVerified=false,registered=false,receivedParts=emptyList(),remoteId=newId(),error=null,liveUpload=false)} }
            store.clear();Result.success()
        } catch(e: Exception) {
            local?.let {Repository.get(applicationContext).update(it) {v->v.copy(error="服务器删除未完成：${e.message}")}}
            if(e is ApiException && e.code in setOf(401,403,404,422)) Result.failure() else Result.retry()
        }
    }
}
