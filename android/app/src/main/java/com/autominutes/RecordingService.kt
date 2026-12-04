package com.autominutes

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.StatFs
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import org.json.JSONObject

data class CaptureState(val id: String?=null,val paused: Boolean=false,val elapsedMs: Long=0,val level: Float=0f,val stopping: Boolean=false)

class RecordingService: Service() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val repo by lazy { Repository.get(this) }
    private var recorder: MediaRecorder?=null
    private var entryId: String?=null
    private var currentFile: File?=null
    private var nextFile: File?=null
    private var partStartedAt=now()
    private var partIndex=0
    private var accumulated=0L
    private var startedAt=0L
    private var paused=false
    private var stopping=false
    private val finalizations=mutableListOf<Job>()
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("recording","Recording",NotificationManager.IMPORTANCE_LOW))
    }
    override fun onStartCommand(intent: Intent?,flags: Int,startId: Int): Int {
        when(intent?.action) {
            START -> if(recorder==null && !stopping) startCapture(intent.getBooleanExtra("liveUpload",false),intent.getStringExtra("target")?.let { Pairing.parse(JSONObject(it)) },intent.getBooleanExtra("liveTranscript",false))
            PAUSE -> pauseResume()
            STOP -> endCapture()
        }
        return START_NOT_STICKY
    }
    private fun notification(): Notification {
        val activity=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        fun action(name: String,code: Int)=PendingIntent.getService(this,code,Intent(this,RecordingService::class.java).setAction(name),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this,"recording").setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(if(paused) "录音已暂停" else "正在录音")
            .setContentText("点击返回 AutoMinutes").setContentIntent(activity).setOngoing(true)
            .setWhen(System.currentTimeMillis()-elapsed()).setUsesChronometer(!paused)
            .addAction(android.R.drawable.ic_media_pause,if(paused) "继续" else "暂停",action(PAUSE,1))
            .addAction(android.R.drawable.ic_media_pause,"结束录音",action(STOP,2)).build()
    }
    @Suppress("DEPRECATION") private fun newRecorder(): MediaRecorder = if(Build.VERSION.SDK_INT>=31) MediaRecorder(this) else MediaRecorder()
    private fun startCapture(liveUpload: Boolean,target: Pairing?,liveTranscript:Boolean) {
        val draft=Entry(title="录音 ${java.time.LocalDateTime.now().toString().replace('T',' ').take(16)}",status="recording",liveUpload=liveUpload,uploadRequested=liveUpload,liveTranscript=liveUpload&&liveTranscript)
        entryId=draft.id;repo.put(draft)
        try {
            if(liveUpload) {
                requireNotNull(target) { "请先为这次录音选择上传组。" }
                PairingStore(this,"destination-${draft.id}.enc").save(target)
                repo.update(draft.id) { it.copy(destinationId=target.spaceId,destinationName=target.groupLabel()) }
            }
            if(Build.VERSION.SDK_INT>=30) startForeground(42,notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(42,notification())
            check(StatFs(filesDir.path).availableBytes>64L*1024*1024) { "Free at least 64 MB before recording." }
            currentFile=File(repo.directory(draft.id),"part-0.m4a")
            var lastError: Exception?=null
            for(rate in listOf(24000,48000,44100,16000)) {
                val candidate=newRecorder()
                try {
                    candidate.setAudioSource(MediaRecorder.AudioSource.MIC)
                    candidate.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    candidate.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    candidate.setAudioChannels(1);candidate.setAudioSamplingRate(rate);candidate.setAudioEncodingBitRate(48000)
                    candidate.setOutputFile(currentFile!!.absolutePath)
                    candidate.setMaxFileSize(when { draft.liveTranscript -> 28000L; liveUpload -> 60000L; else -> 720000L })
                    candidate.setOnInfoListener { _,what,_ ->
                        if(stopping) return@setOnInfoListener
                        when(what) {
                            MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_APPROACHING -> prepareNext()
                            MediaRecorder.MEDIA_RECORDER_INFO_NEXT_OUTPUT_FILE_STARTED -> rotate()
                            MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED -> endCapture("Recording stopped at an audio segment limit. Review the saved audio.")
                        }
                    }
                    candidate.setOnErrorListener { _,_,_ -> endCapture("Microphone recording was interrupted. Review the saved audio.") }
                    candidate.prepare(); candidate.start();recorder=candidate;lastError=null;break
                } catch(e: Exception) { lastError=e;runCatching { candidate.release() };currentFile?.delete() }
            }
            if(lastError!=null || recorder==null) throw lastError ?: IllegalStateException("No supported AAC recording configuration.")
            partStartedAt=now()
            startedAt=SystemClock.elapsedRealtime()
            repo.update(draft.id) { it.copy(activePartName=currentFile!!.name) }
            mutable.value=CaptureState(draft.id)
            if(liveUpload) {
                SyncWorker.enqueue(this,draft.id)
                scope.launch(Dispatchers.IO) {
                    val target=PairingStore(this@RecordingService,"destination-${draft.id}.enc").load()
                    if(target!=null) {
                        val api=Api(target)
                        while(mutable.value.id==draft.id && !mutable.value.stopping) {
                            val state=mutable.value
                            repo.update(draft.id) { it.copy(durationMs=state.elapsedMs) }
                            runCatching { api.request("POST","/v1/spaces/heartbeat",JSONObject()
                                .put("state",if(state.paused) "paused" else "recording")
                                .put("recordedMs",state.elapsedMs).put("captureId",draft.remoteId)) }
                            delay(15000)
                        }
                    }
                }
            }
            scope.launch {
                while(recorder!=null && !stopping) {
                    val time=elapsed()
                    mutable.value=CaptureState(draft.id,paused,time,if(paused) 0f else runCatching { (recorder?.maxAmplitude ?: 0)/32767f }.getOrDefault(0f))
                    if(time>=2*60*60*1000L) { endCapture("The two-hour recording limit was reached.");break }
                    if(StatFs(filesDir.path).availableBytes<8L*1024*1024) { endCapture("Recording stopped because storage is nearly full.");break }
                    delay(500)
                }
            }
        } catch(e: Exception) {
            runCatching { recorder?.release() };recorder=null
            repo.update(draft.id) { it.copy(status="review",activePartName=null,error=e.message) }
            mutable.value=CaptureState();stopForeground(STOP_FOREGROUND_REMOVE);stopSelf()
        }
    }
    private fun elapsed() = accumulated + if(recorder!=null && !paused) (SystemClock.elapsedRealtime()-startedAt).coerceAtLeast(0) else 0
    private fun prepareNext() {
        try {
            val id=entryId ?: return
            val file=File(repo.directory(id),"part-${partIndex+1}.m4a")
            recorder?.setNextOutputFile(file);nextFile=file
        } catch(e: Exception) { endCapture("Could not prepare the next audio segment: ${e.message}") }
    }
    private fun rotate() {
        val old=currentFile ?: return
        val id=entryId ?: return
        val index=partIndex
        val recordedAt=partStartedAt;partStartedAt=now()
        currentFile=nextFile;nextFile=null;partIndex++
        repo.update(id) { it.copy(activePartName=currentFile?.name,durationMs=elapsed()) }
        finalizations += scope.launch { finalizePart(id,index,old,recordedAt) }
    }
    private suspend fun finalizePart(id: String,index: Int,file: File,recordedAt: String) {
        val part=withContext(Dispatchers.IO) {
            if(playableDuration(file)<=0) null else AudioPart(index,file.name,file.length(),Repository.hash(file),recordedAt)
        }
        if(part!=null) {
            repo.update(id) { e -> e.copy(parts=(e.parts.filterNot { it.index==index }+part).sortedBy { it.index }) }
            if(repo.get(id)?.liveUpload==true) SyncWorker.enqueue(this,id)
        }
    }
    private fun pauseResume() {
        val active=recorder ?: return
        try {
            if(paused) { active.resume();startedAt=SystemClock.elapsedRealtime();paused=false }
            else { val time=elapsed();active.pause();accumulated=time;paused=true }
            entryId?.let { id -> repo.update(id) { it.copy(status=if(paused) "paused" else "recording",durationMs=elapsed()) } }
            getSystemService(NotificationManager::class.java).notify(42,notification())
        } catch(e: Exception) { endCapture("Pause/resume failed: ${e.message}") }
    }
    private fun endCapture(message: String?=null) {
        if(stopping) return
        val id=entryId ?: return
        stopping=true
        val duration=elapsed();val final=currentFile;val index=partIndex
        mutable.value=mutable.value.copy(stopping=true)
        scope.launch {
            var error=message
            try { recorder?.stop() } catch(_: Exception) { error=error ?: "The final audio segment may be incomplete. Earlier saved segments are retained." }
            runCatching { recorder?.release() };recorder=null
            if(final!=null) finalizePart(id,index,final,partStartedAt)
            finalizations.toList().joinAll()
            nextFile?.delete()
            repo.update(id) { it.copy(status=if(it.liveUpload) "waiting_upload" else "review",durationMs=duration,activePartName=null,error=error) }
            if(repo.get(id)?.liveUpload==true) SyncWorker.enqueue(this@RecordingService,id)
            mutable.value=CaptureState();stopForeground(STOP_FOREGROUND_REMOVE);stopSelf()
        }
    }
    override fun onDestroy() { runCatching { recorder?.stop() };runCatching { recorder?.release() };recorder=null;mutable.value=CaptureState();scope.cancel();super.onDestroy() }
    companion object {
        const val START="com.autominutes.START"
        const val PAUSE="com.autominutes.PAUSE"
        const val STOP="com.autominutes.STOP"
        private val mutable=MutableStateFlow(CaptureState())
        val state=mutable.asStateFlow()
        fun start(context: Context,liveUpload: Boolean=false,target: Pairing?=null, liveTranscript:Boolean=false) = context.startForegroundService(Intent(context,RecordingService::class.java).setAction(START).putExtra("liveUpload",liveUpload).putExtra("liveTranscript",liveTranscript).putExtra("target",target?.json()?.toString()))
        fun action(context: Context,action: String) = context.startService(Intent(context,RecordingService::class.java).setAction(action))
        fun playableDuration(file: File): Long {
            val retriever=MediaMetadataRetriever()
            return try { retriever.setDataSource(file.absolutePath);retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0 }
            catch(_: Exception) { 0 }
            finally { runCatching { retriever.release() } }
        }
        suspend fun recover(context: Context) = withContext(Dispatchers.IO) {
            if(state.value.id!=null) return@withContext
            val repo=Repository.get(context)
            repo.entries.value.filter { it.status in setOf("recording","paused") }.forEach { entry ->
                val known=entry.parts.map { it.fileName }.toSet()
                val recovered=repo.directory(entry.id).listFiles()?.filter { it.extension=="m4a" && it.name !in known }?.mapNotNull { file ->
                    val index=file.name.removePrefix("part-").removeSuffix(".m4a").toIntOrNull() ?: return@mapNotNull null
                    if(playableDuration(file)>0) AudioPart(index,file.name,file.length(),Repository.hash(file)) else null
                } ?: emptyList()
                // Reindex only playable finalized parts; a corrupt active part remains on disk for diagnosis.
                val ordered=(entry.parts+recovered).sortedBy { it.index }
                val parts=if(entry.liveUpload) ordered else ordered.mapIndexed { i,p -> p.copy(index=i) }
                val duration=parts.sumOf { playableDuration(File(repo.directory(entry.id),it.fileName)) }
                repo.put(entry.copy(parts=parts,durationMs=duration,status=if(entry.liveUpload) "waiting_upload" else "review",activePartName=null,error="Recording was interrupted. Recovered playable audio is available for review; the unfinished segment may be missing."))
            }
        }
    }
}
