package com.autominutes

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RevisionConflictsTest {
    private fun raw(id: String,anchor: String="u",text: String=id)=Revision(id,"raw",now(),null,null,"model",listOf(Utterance(anchor,0,1000,null,text)))
    private fun operation(entryId: String,r: Revision,base: String)=PendingOperation("POST","/v1/entries/$entryId/revisions",
        r.json().put("baseRevisionId",base).apply { remove("createdAt");remove("parentId") }.toString())

    @Test fun keepCleanedEditRestoresSharedSourceBeforeApplyingOfflineText() {
        val oldRaw=raw("raw-old");val newRaw=raw("raw-new")
        val old=oldRaw.copy(id="clean-old",kind="cleaned",sourceRawId=oldRaw.id)
        val latest=newRaw.copy(id="clean-new",kind="cleaned",sourceRawId=newRaw.id)
        val local=old.copy(id="local",origin="edit",parentId=old.id,utterances=old.utterances.map { it.copy(text="my offline correction") })
        val e=Entry(revisions=listOf(oldRaw,old,local),currentRawId=oldRaw.id,currentCleanedId=local.id,conflict=true)
        val tail=PendingOperation("POST","/v1/entries/${e.id}/cleanup","{}")
        val remote=e.copy(revisions=listOf(oldRaw,old,newRaw,latest),currentRawId=newRaw.id,currentCleanedId=latest.id,pending=emptyList()).json()
        val resolved=e.copy(pending=listOf(operation(e.id,local,old.id),tail)).resolveSyncConflict(remote,true)
        assertEquals(3,resolved.pending.size)
        val restore=JSONObject(resolved.pending[0].body);val edit=JSONObject(resolved.pending[1].body)
        assertEquals("restore",restore.getString("origin"));assertEquals(latest.id,restore.getString("baseRevisionId"))
        assertEquals(old.utterances,restore.getJSONArray("utterances").objects().map(Utterance::parse))
        assertEquals(oldRaw.id,restore.getString("sourceRawId"));assertEquals(oldRaw.id,edit.getString("sourceRawId"))
        assertEquals(restore.getString("id"),edit.getString("baseRevisionId"))
        assertEquals("my offline correction",edit.getJSONArray("utterances").getJSONObject(0).getString("text"))
        assertEquals(tail,resolved.pending.last());assertFalse(resolved.conflict)
        assertEquals(local.id,resolved.currentCleanedId)
    }

    @Test fun reprocessingWithNewAnchorsDoesNotRebaseEditDirectlyOntoThem() {
        val old=raw("old","old-anchor");val latest=raw("new","new-anchor")
        val local=old.copy(id="local",parentId=old.id,origin="edit",utterances=old.utterances.map { it.copy(text="edited") })
        val e=Entry(revisions=listOf(old,local),currentRawId=local.id,conflict=true)
        val remote=e.copy(revisions=listOf(old,latest),currentRawId=latest.id).json()
        val resolved=e.copy(pending=listOf(operation(e.id,local,old.id))).resolveSyncConflict(remote,true)
        val restore=JSONObject(resolved.pending.first().body);val edit=JSONObject(resolved.pending.last().body)
        assertEquals(latest.id,restore.getString("baseRevisionId"))
        assertEquals("old-anchor",restore.getJSONArray("utterances").getJSONObject(0).getString("id"))
        assertEquals(restore.getString("id"),edit.getString("baseRevisionId"))
        assertEquals("old-anchor",edit.getJSONArray("utterances").getJSONObject(0).getString("id"))
    }

    @Test fun explicitRestoreUsesTheNewBaseAndRetainsItsHistoricalSnapshot() {
        val old=raw("old","old-anchor");val latest=raw("new","new-anchor")
        val restore=old.copy(id="restore",origin="restore",parentId=old.id)
        val e=Entry(revisions=listOf(old,restore),currentRawId=restore.id,conflict=true)
        val result=e.copy(pending=listOf(operation(e.id,restore,old.id))).resolveSyncConflict(e.copy(revisions=listOf(old,latest),currentRawId=latest.id).json(),true)
        assertEquals(1,result.pending.size)
        val body=JSONObject(result.pending.single().body)
        assertEquals("restore",body.getString("origin"));assertEquals(latest.id,body.getString("baseRevisionId"))
        assertEquals(old.utterances,body.getJSONArray("utterances").objects().map(Utterance::parse))
    }

    @Test fun usingMacClearsQueueAndKeepsOfflineTextInHistory() {
        val local=raw("local");val latest=raw("new")
        val e=Entry(revisions=listOf(local),currentRawId=local.id,conflict=true,pending=listOf(PendingOperation("POST","/edit","{}")))
        val result=e.resolveSyncConflict(e.copy(revisions=listOf(latest),currentRawId=latest.id).json(),false)
        assertFalse(result.conflict);assertTrue(result.pending.isEmpty());assertEquals(latest.id,result.currentRawId)
        assertNotNull(result.revisions.find { it.id==local.id })
    }
    @Test fun restoringUnsentLocalHistoryRecreatesItAsAnEditOfSharedAnchors() {
        val oldRaw=raw("raw-old");val newRaw=raw("raw-new","new-anchor")
        val old=oldRaw.copy(id="clean-old",kind="cleaned",sourceRawId=oldRaw.id)
        val latest=newRaw.copy(id="clean-new",kind="cleaned",sourceRawId=newRaw.id)
        val unsent=old.copy(id="unsent",origin="edit",parentId=old.id,utterances=old.utterances.map { it.copy(text="never synced") })
        val restore=unsent.copy(id="restore",origin="restore",parentId=latest.id)
        val e=Entry(revisions=listOf(oldRaw,old,newRaw,latest,unsent,restore),currentRawId=newRaw.id,currentCleanedId=restore.id,conflict=true)
        val remote=e.copy(revisions=listOf(oldRaw,old,newRaw,latest),currentCleanedId=latest.id,pending=emptyList()).json()
        val pending=operation(e.id,restore,latest.id)
        assertTrue(pending.restoresUnknownSnapshot(remote))
        val resolved=e.copy(pending=listOf(pending)).resolveSyncConflict(remote,true)
        assertEquals(2,resolved.pending.size)
        assertFalse(resolved.pending.first().restoresUnknownSnapshot(remote))
        val shared=JSONObject(resolved.pending.first().body);val edit=JSONObject(resolved.pending.last().body)
        assertEquals(old.utterances,shared.getJSONArray("utterances").objects().map(Utterance::parse))
        assertEquals("edit",edit.getString("origin"));assertEquals("never synced",edit.getJSONArray("utterances").getJSONObject(0).getString("text"))
        assertEquals(shared.getString("id"),edit.getString("baseRevisionId"));assertEquals(oldRaw.id,edit.getString("sourceRawId"))
    }
}
