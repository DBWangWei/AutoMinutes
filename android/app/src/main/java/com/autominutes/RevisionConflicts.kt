package com.autominutes

import org.json.JSONObject

fun PendingOperation.restoresUnknownSnapshot(remote: JSONObject): Boolean {
    if(!path.endsWith("/revisions")) return false
    val value=JSONObject(body)
    if(value.optString("origin")!="restore") return false
    val target=value.getJSONArray("utterances").objects().map(Utterance::parse)
    return remote.getJSONArray("revisions").objects().map(Revision::parse).none {
        it.kind==value.getString("kind") && it.sourceRawId==value.stringOrNull("sourceRawId") && it.utterances==target
    }
}

/** Retain the shared source snapshot before replaying an offline edit over a newer Mac result. */
fun Entry.resolveSyncConflict(remote: JSONObject, keepLocal: Boolean): Entry {
    if (!keepLocal) return copy(pending=emptyList(),conflict=false).withServer(remote)
    val operation=pending.firstOrNull() ?: return copy(conflict=false).withServer(remote)
    val body=JSONObject(operation.body)
    val isRevision=operation.path.endsWith("/revisions")
    val isAttribution=operation.path.endsWith("/speakers") && body.has("baseRawId")
    require(isRevision || isAttribution) { "This change cannot be rebased. Select Use Mac version to clear it; your text stays in History." }
    val revisionKind=if(isRevision) body.getString("kind") else "raw"
    val pointer=if(revisionKind=="raw") "currentRawId" else "currentCleanedId"
    val baseField=if(isRevision) "baseRevisionId" else "baseRawId"
    val remoteId=remote.stringOrNull(pointer) ?: error("The Mac transcript is not available yet.")
    val remoteRevisions=remote.getJSONArray("revisions").objects().map(Revision::parse)
    val baseId=body.stringOrNull(baseField)
    val originalBase=(revisions+remoteRevisions).find { it.id==baseId }
        ?: error("The original source revision is unavailable. Your local text remains in History.")
    val restoring=isRevision && body.getString("origin")=="restore"
    val target=if(isRevision) body.getJSONArray("utterances").objects().map(Utterance::parse) else originalBase.utterances
    val sourceRawId=if(isRevision) body.stringOrNull("sourceRawId") else null
    val knownRestore=restoring && remoteRevisions.any { it.kind==revisionKind && it.sourceRawId==sourceRawId && it.utterances==target }
    // A discarded, unsent edit still exists in local history. Recreate its text as
    // an edit of a shared snapshot, because the Mac cannot restore an unknown one.
    val localOnlyRestore=restoring && !knownRestore
    val anchors={ items: List<Utterance> -> items.map { Triple(it.id,it.startMs,it.endMs) }.toSet() }
    val base=if(localOnlyRestore) remoteRevisions.lastOrNull {
        it.kind==revisionKind && it.sourceRawId==sourceRawId && anchors(it.utterances)==anchors(target)
    } ?: error("The source audio links are unavailable on the Mac. Your local text remains in History.") else originalBase
    if(localOnlyRestore) body.put("origin","edit")
    val prefix=mutableListOf<PendingOperation>()
    val restored=if(knownRestore) {
        // Restore is already an explicit snapshot selection and may use different anchors.
        body.put(baseField,remoteId)
        null
    } else if(base.id!=remoteId) {
        require(remoteRevisions.any { it.kind==base.kind && it.sourceRawId==base.sourceRawId && it.utterances==base.utterances }) {
            "The Mac no longer has the source snapshot. Your local text remains in History."
        }
        val restore=base.copy(id=newId(),createdAt=now(),parentId=remoteId,origin="restore")
        val payload=restore.json().put("baseRevisionId",remoteId).apply { remove("createdAt");remove("parentId") }
        prefix+=PendingOperation("POST","/v1/entries/$id/revisions",payload.toString())
        body.put(baseField,restore.id)
        restore
    } else { body.put(baseField,remoteId);null }
    val rebased=operation.copy(body=body.toString())
    val newRaw=if(isAttribution && restored!=null && currentRawId==baseId) restored.id else currentRawId
    return copy(pending=prefix+rebased+pending.drop(1),conflict=false,error=null,
        revisions=revisions+listOfNotNull(restored),currentRawId=newRaw,
        needsUpdate=cleaned?.let { it.sourceRawId!=newRaw } ?: false).withServer(remote)
}
