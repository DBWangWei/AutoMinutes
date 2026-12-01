package com.autominutes

import android.content.Context
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],manifest=Config.NONE)
class RepositoryTest {
    private lateinit var context: Context
    private lateinit var repo: Repository
    @Before fun setup() {
        context=RuntimeEnvironment.getApplication()
        context.filesDir.resolve("entries").deleteRecursively()
        repo=Repository(context)
    }
    private fun recording(): Entry {
        val e=Entry(status="review",durationMs=1000)
        val file=repo.directory(e.id).resolve("part-0.m4a").apply { writeBytes(byteArrayOf(1,2,3)) }
        return e.copy(parts=listOf(AudioPart(0,file.name,file.length(),Repository.hash(file))))
    }
    @Test fun uploadedAudioCanBeSelectedAndDeliveredIndependently() {
        val original=recording().copy(status="received",audioVerified=true,registered=true,
            destinationId="group-a",destinationName="A",receivedParts=listOf(0))
        repo.put(original)
        assertTrue(original.canUpload)
        val delivery=repo.copyForDelivery(original.id)
        assertNotEquals(original.id,delivery.id)
        assertNotEquals(original.remoteId,delivery.remoteId)
        assertEquals(original.id,delivery.sourceRecordingId)
        assertNull(delivery.destinationId)
        assertFalse(delivery.audioVerified)
        assertTrue(delivery.receivedParts.isEmpty())
        repo.update(delivery.id){it.copy(destinationId="group-b")}
        repo.requestUpload(delivery.id)
        assertEquals(original,repo.get(original.id))
        assertEquals(original.id,Repository(context).get(delivery.id)!!.sourceRecordingId)
        repo.remove(original.id)
        assertEquals(delivery.parts.single().sha256,Repository.hash(repo.file(delivery,delivery.parts.single())))
    }
    @Test fun unsavedOrRemovedAudioCannotBeSelectedForUpload() {
        val draft=recording();repo.put(draft)
        assertFalse(draft.canUpload)
        assertThrows(IllegalArgumentException::class.java){repo.copyForDelivery(draft.id)}
        assertFalse(draft.copy(status="received",localAudioRemoved=true).canUpload)
        assertFalse(Entry(status="local_only").canUpload)
    }
    @Test fun failedDeliveryCopyLeavesOriginalIntact() {
        val original=recording().copy(status="received");repo.put(original)
        repo.file(original,original.parts.single()).writeText("changed")
        assertThrows(IllegalStateException::class.java){repo.copyForDelivery(original.id)}
        assertEquals(listOf(original),Repository(context).entries.value)
    }
    @Test fun finalCheckboxSelectionSurvivesRepositoryRecreation() {
        val draft=recording();repo.put(draft)
        repo.saveDraft(draft.id,"A person joined",true)
        val saved=Repository(context).get(draft.id)!!
        assertEquals("meeting",saved.kind);assertEquals("local_only",saved.status)
        assertEquals(draft.parts,saved.parts);assertTrue(repo.file(saved,saved.parts.single()).exists())
    }

    @Test fun localSaveAndUploadChoiceSurviveRestart() {
        val draft=recording();repo.put(draft)
        repo.saveDraft(draft.id,"Private discussion",false)
        val other=recording();repo.put(other);repo.saveDraft(other.id,"Unselected",true)
        val recreated=Repository(context)
        assertTrue(recreated.get(draft.id)!!.isLocalOnly)
        assertFalse(recreated.get(draft.id)!!.isDraft)
        assertFalse(recreated.get(draft.id)!!.registered)
        recreated.requestUpload(draft.id)
        val queued=Repository(context).get(draft.id)!!
        assertEquals("waiting_upload",queued.status)
        assertFalse(queued.isLocalOnly)
        assertTrue(queued.uploadRequested)
        assertEquals(draft.parts,queued.parts)
        assertTrue(Repository(context).get(other.id)!!.isLocalOnly)
        recreated.requestUpload(draft.id)
        assertEquals(queued,Repository(context).get(draft.id))
    }
    @Test fun legacyUnsentRecordingsRequireSelectionAfterUpgrade() {
        val legacy=recording().copy(status="waiting_upload").json().apply { remove("uploadRequested") }
        assertTrue(Entry.parse(legacy).isLocalOnly)
        // Already registered recordings continue syncing their existing server copy.
        assertFalse(Entry.parse(legacy.put("registered",true)).isLocalOnly)
    }
    @Test fun cannotUploadAnUnsavedDraft() {
        val draft=recording();repo.put(draft)
        assertThrows(IllegalArgumentException::class.java) { repo.requestUpload(draft.id) }
        assertEquals("review",Repository(context).get(draft.id)!!.status)
    }
    @Test fun phoneRemovalRequiresVerifiedMacAndRetainsTranscripts() {
        val draft=recording()
        val revision=Revision(newId(),"raw",now(),null,null,"model",listOf(Utterance("u",0,1000,null,"中文 English")))
        val e=draft.copy(status="ready",revisions=listOf(revision),currentRawId=revision.id)
        repo.put(e)
        assertThrows(IllegalArgumentException::class.java) { repo.removePhoneAudio(e.id) }
        assertTrue(repo.file(e,e.parts.single()).exists())
        repo.put(e.copy(audioVerified=true,registered=true));repo.removePhoneAudio(e.id)
        val stored=Repository(context).get(e.id)!!
        assertTrue(stored.localAudioRemoved);assertFalse(repo.file(stored,stored.parts.single()).exists())
        assertEquals("中文 English",stored.raw!!.utterances.single().text)
    }
    @Test fun rawEditKeepsOriginalAndQueuesValidPersistentApiPayload() {
        val raw=Revision(newId(),"raw",now(),null,null,"model",listOf(Utterance("u",0,1000,null,"tomorrow")))
        val clean=raw.copy(id=newId(),kind="cleaned",sourceRawId=raw.id)
        val e=recording().copy(status="ready",revisions=listOf(raw,clean),currentRawId=raw.id,currentCleanedId=clean.id)
        repo.put(e);repo.edit(e.id,raw,listOf(raw.utterances.single().copy(text="this Friday")))
        val saved=Repository(context).get(e.id)!!
        assertTrue(saved.needsUpdate);assertEquals("tomorrow",saved.revisions.first { it.id==raw.id }.utterances.single().text)
        assertEquals("this Friday",saved.raw!!.utterances.single().text)
        val body=JSONObject(saved.pending.single().body)
        assertEquals(raw.id,body.getString("baseRevisionId"));assertFalse(body.has("createdAt"));assertFalse(body.has("parentId"))
        assertEquals(saved.raw!!.id,body.getString("id"))
    }
    @Test fun costlyJobRequestIdIsStableAcrossRestart() {
        val e=recording();repo.put(e)
        repo.command(e.id,"reprocess",JSONObject())
        val before=JSONObject(repo.get(e.id)!!.pending.single().body).getString("requestId")
        val after=JSONObject(Repository(context).get(e.id)!!.pending.single().body).getString("requestId")
        assertEquals(before,after)
    }
    @Test fun historicalSnapshotMustBeRestoredBeforeEditing() {
        val old=Revision(newId(),"raw",now(),null,null,"model",listOf(Utterance("old",0,1000,null,"old")))
        val latest=old.copy(id=newId(),utterances=listOf(Utterance("new",0,1000,null,"new")))
        val e=recording().copy(status="ready",revisions=listOf(old,latest),currentRawId=latest.id)
        repo.put(e)
        assertThrows(IllegalArgumentException::class.java) { repo.edit(e.id,old,old.utterances) }
        assertTrue(repo.get(e.id)!!.pending.isEmpty())
        repo.edit(e.id,old,old.utterances,"restore")
        val restored=repo.get(e.id)!!
        assertEquals("restore",JSONObject(restored.pending.single().body).getString("origin"))
        assertEquals(old.utterances,restored.raw!!.utterances)
        repo.edit(e.id,restored.raw!!,old.utterances.map { it.copy(text="corrected") })
        assertEquals(2,repo.get(e.id)!!.pending.size)
    }
    @Test fun restoringOldCleanupMarksItStaleAgainstCurrentRaw() {
        val old=Revision(newId(),"raw",now(),null,null,"model",listOf(Utterance("u",0,1000,null,"old")))
        val latest=old.copy(id=newId())
        val clean=old.copy(id=newId(),kind="cleaned",sourceRawId=old.id)
        val e=recording().copy(status="ready",revisions=listOf(old,latest,clean),currentRawId=latest.id,needsUpdate=false)
        repo.put(e);repo.edit(e.id,clean,clean.utterances,"restore")
        assertTrue(repo.get(e.id)!!.needsUpdate)
    }
}
