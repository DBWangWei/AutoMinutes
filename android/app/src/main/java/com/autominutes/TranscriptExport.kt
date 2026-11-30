package com.autominutes

object TranscriptExport {
    private fun meta(e: Entry,u: Utterance,timestamps: Boolean,speakers: Boolean): String = listOfNotNull(
        if(timestamps) formatTime(u.startMs) else null,
        if(speakers && e.kind=="meeting") u.speakerId?.let { id -> e.speakers.find { it.id==id }?.name ?: "Unassigned speaker" } else null
    ).joinToString(" · ")
    fun text(e: Entry,r: Revision,timestamps: Boolean,speakers: Boolean): String = buildString {
        append(e.title).append('\n').append(e.createdAt).append(" · ").append(if(r.kind=="raw") "Raw transcript" else "Cleaned transcript").append("\n\n")
        r.utterances.forEach { u -> val m=meta(e,u,timestamps,speakers);if(m.isNotEmpty()) append(m).append('\n');append(u.text).append("\n\n") }
    }
    fun markdown(e: Entry,r: Revision,timestamps: Boolean,speakers: Boolean): String = buildString {
        append("# ").append(e.title.replace("\n"," ")).append("\n\n")
        append(e.createdAt).append(" · ").append(r.kind.replaceFirstChar { it.uppercase() }).append(" transcript\n\n")
        r.utterances.forEach { u -> val m=meta(e,u,timestamps,speakers);if(m.isNotEmpty()) append("**").append(m.replace("*","\\*")).append("**\n\n");append(u.text).append("\n\n") }
    }
    private fun escape(s: String) = s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;")
    fun html(e: Entry,r: Revision,timestamps: Boolean,speakers: Boolean): String = buildString {
        append("<!doctype html>\n<html lang=\"zh-Hans\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
        append("<title>").append(escape(e.title)).append("</title><style>body{font:17px/1.75 system-ui,sans-serif;color:#202d29;background:#fafaf6;margin:0}main{max-width:800px;margin:auto;padding:32px 22px}h1{line-height:1.3}p{white-space:pre-wrap;overflow-wrap:anywhere}.meta{font-size:14px;color:#52665c}section{border-top:1px solid #dbe1da;padding:16px 0}@media print{body{background:white}section{break-inside:avoid}}</style></head><body><main>")
        append("<h1>").append(escape(e.title)).append("</h1><p class=\"meta\">").append(escape(e.createdAt)).append(" · ").append(escape(r.kind)).append(" transcript</p>")
        r.utterances.forEach { u -> append("<section>");val m=meta(e,u,timestamps,speakers);if(m.isNotEmpty()) append("<p class=\"meta\">").append(escape(m)).append("</p>");append("<p>").append(escape(u.text)).append("</p></section>") }
        append("</main></body></html>")
    }
}
