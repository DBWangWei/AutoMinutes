package com.autominutes

import org.junit.Assert.*
import org.junit.Test

class TranscriptExportTest {
    private val u=Utterance("u",18000,24000,"s","讨论 demo <script>alert('x')</script> & details")
    private val r=Revision("r","raw","2026-11-04T00:00:00Z",null,null,"model",listOf(u))
    private val e=Entry(title="项目 <notes>",kind="meeting",speakers=listOf(Speaker("s","Alice & Bob")))
    @Test fun htmlPreservesTextWithoutExecutingMarkupOrLoadingAssets() {
        val html=TranscriptExport.html(e,r,true,true)
        assertTrue(html.startsWith("<!doctype html>"))
        assertTrue(html.contains("讨论 demo &lt;script&gt;"))
        assertTrue(html.contains("Alice &amp; Bob"))
        assertFalse(html.contains("<script>"))
        assertFalse(html.contains("https://"))
        assertTrue(html.contains("00:18"))
    }
    @Test fun exportUsesSelectedRevisionAndOptions() {
        val clean=r.copy(id="clean",kind="cleaned",sourceRawId="r",utterances=listOf(u.copy(text="Friday meeting")))
        val text=TranscriptExport.text(e,clean,false,false)
        assertTrue(text.contains("Friday meeting"));assertFalse(text.contains("讨论 demo"))
        assertFalse(text.contains("Alice"));assertFalse(text.contains("00:18"))
    }
    @Test fun memoOmitsSpeakerEvenIfUnexpectedMetadataExists() {
        assertFalse(TranscriptExport.text(e.copy(kind="memo"),r,true,true).contains("Alice"))
    }
}
