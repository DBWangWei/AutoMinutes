package com.autominutes

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class SyncWorker(context: Context,parameters: WorkerParameters): CoroutineWorker(context,parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val id=inputData.getString("entryId") ?: return@withContext Result.failure()
        val repo=Repository.get(applicationContext)
        if(repo.get(id)?.isLocalOnly == true) return@withContext Result.success()
        val destination=repo.get(id)?.destinationId
        if(destination!=null && destination!="direct") return@withContext syncSpace(applicationContext,repo,id)
        val config=PairingStore(applicationContext,if(destination=="direct") "destination-$id.enc" else "pairing.enc").load() ?: return@withContext Result.success()
        val api=Api(config)
        try {
            var entry=repo.get(id) ?: return@withContext Result.success()
            if(entry.isDraft || entry.isLocalOnly) return@withContext Result.success()
            if(entry.deletePending) {
                try { api.request("DELETE","/v1/entries/$id") } catch(e: ApiException) { if(e.code !in setOf(404,410)) throw e }
                repo.remove(id); return@withContext Result.success()
            }
            if(entry.conflict) return@withContext Result.success()
            if(!entry.registered) {
                val response=api.request("POST","/v1/entries",entry.manifest())
                repo.update(id) { it.withServer(response) }
            }
            var serverState=api.request("GET","/v1/entries/$id")
            repo.update(id) { it.withServer(serverState) }
            entry=repo.get(id) ?: return@withContext Result.success()
            if(!entry.audioVerified) {
                for(part in entry.parts.filterNot { it.index in entry.receivedParts }) {
                    if(isStopped) return@withContext Result.retry()
                    val file=repo.file(entry,part)
                    check(file.exists() && file.length()==part.sizeBytes && Repository.hash(file)==part.sha256) { "Audio part ${part.index+1} is missing or changed on the phone." }
                    api.upload(id,part,file)
                }
                val response=api.request("POST","/v1/entries/$id/complete")
                serverState=response
                repo.update(id) { it.withServer(response) }
            } else if(entry.status=="waiting_upload") {
                val response=api.request("POST","/v1/entries/$id/complete")
                serverState=response
                repo.update(id) { it.withServer(response) }
            }
            while(true) {
                if(isStopped) return@withContext Result.retry()
                var operation=repo.get(id)?.pending?.firstOrNull() ?: break
                if(operation.restoresUnknownSnapshot(serverState)) {
                    try { repo.update(id) { it.resolveSyncConflict(serverState,true) } }
                    catch(e: IllegalArgumentException) {
                        repo.update(id) { it.copy(conflict=true,error=e.message) };return@withContext Result.success()
                    }
                    catch(e: IllegalStateException) {
                        repo.update(id) { it.copy(conflict=true,error=e.message) };return@withContext Result.success()
                    }
                    operation=repo.get(id)?.pending?.firstOrNull() ?: break
                }
                val response=api.request(operation.method,operation.path,JSONObject(operation.body))
                serverState=response
                repo.update(id) { current ->
                    val pending=current.pending.toMutableList().apply { remove(operation) }
                    current.copy(pending=pending).withServer(response)
                }
            }
            val response=api.request("GET","/v1/entries/$id")
            repo.update(id) { it.withServer(response) }
            if(repo.get(id)?.status in setOf("queued","transcribing","diarizing","cleaning")) Result.retry() else Result.success()
        } catch(e: ApiException) {
            if(e.code==409) {
                val operation=repo.get(id)?.pending?.firstOrNull()
                val editConflict=operation?.path?.let { it.endsWith("/revisions") || it.endsWith("/speakers") } == true
                if(editConflict) {
                    repo.update(id) { it.copy(conflict=true,error="The Mac has a newer revision. Your local edits are preserved. ${e.message}") }
                    Result.success()
                } else {
                    repo.update(id) { it.copy(error=e.message) }
                    if(operation!=null) Result.retry() else Result.success()
                }
            } else if(e.code in setOf(401,403,404,410,422)) {
                val operation=repo.get(id)?.pending?.firstOrNull()
                val rejectedEdit=e.code==422 && operation?.path?.let { it.endsWith("/revisions") || it.endsWith("/speakers") }==true
                repo.update(id) { it.copy(error=e.message,conflict=it.conflict || rejectedEdit) }; Result.success()
            } else { repo.update(id) { it.copy(error=e.message) }; Result.retry() }
        } catch(e: Exception) {
            repo.update(id) { it.copy(error=e.message ?: "Waiting for the Mac.") }; Result.retry()
        }
    }
    companion object {
        fun enqueue(context: Context,id: String,replace: Boolean=false) {
            if(Repository.get(context).get(id)?.isLocalOnly == true) return
            val work=OneTimeWorkRequestBuilder<SyncWorker>().setInputData(workDataOf("entryId" to id))
                // WorkManager CONNECTED requires validated internet on API 26+.
                // A paired Mac only needs LAN reachability (including Wi-Fi without
                // internet). Try the pinned endpoint and retry connection failures.
                .setBackoffCriteria(BackoffPolicy.LINEAR,30,TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork("sync-$id",if(replace) ExistingWorkPolicy.REPLACE else if(Repository.get(context).get(id)?.liveUpload==true) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,work)
        }
    }
}
