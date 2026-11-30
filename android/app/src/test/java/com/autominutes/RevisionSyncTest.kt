package com.autominutes

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RevisionSyncTest {
    private fun revision(id: String,text: String)=Revision(id,"raw",now(),null,null,"edit",listOf(Utterance("u",0,1000,null,text)))
    @Test fun serverRefreshPreservesUnsentLocalEditAndImportsRemoteHistory() {
        val local=revision("local","my correction")
        val remote=revision("remote","server correction")
        val e=Entry(revisions=listOf(local),currentRawId="local",pending=listOf(PendingOperation("POST","/edit","{}")),needsUpdate=true)
        val body=JSONObject().put("status","ready").put("currentRawId","remote").put("needsUpdate",false)
            .put("revisions",listOf(remote).jsonArray { it.json() })
        val merged=e.withServer(body)
        assertEquals("local",merged.currentRawId);assertEquals(2,merged.revisions.size)
        assertEquals("my correction",merged.raw!!.utterances.single().text);assertTrue(merged.needsUpdate)
    }
    @Test fun conflictPreservesLocalDraftEvenWhenQueueIsEmpty() {
        val local=revision("local","keep me")
        val e=Entry(revisions=listOf(local),currentRawId="local",conflict=true)
        assertEquals("local",e.withServer(JSONObject().put("currentRawId","server")).currentRawId)
    }
    @Test fun serializedEntryRetainsRevisionAndPendingOperations() {
        val e=Entry(revisions=listOf(revision("r","中文 English")),currentRawId="r",pending=listOf(PendingOperation("POST","/edit","{}")))
        assertEquals(e,Entry.parse(JSONObject(e.json().toString())))
    }
}
