package com.autominutes

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import java.io.File

object ShareExport {
    fun create(context: Context,e: Entry,r: Revision,format: String,timestamps: Boolean,speakers: Boolean): Pair<File,String> {
        val folder=File(context.cacheDir,"exports").apply { mkdirs() }
        val extension=format.lowercase()
        require(extension in setOf("txt","md","pdf","html"))
        val file=File(folder,"${e.id}-${r.id}-${newId().take(8)}.$extension")
        val mime=when(extension) {
            "html" -> { file.writeText(TranscriptExport.html(e,r,timestamps,speakers));"text/html" }
            "md" -> { file.writeText(TranscriptExport.markdown(e,r,timestamps,speakers));"text/markdown" }
            "pdf" -> { pdf(file,TranscriptExport.text(e,r,timestamps,speakers));"application/pdf" }
            else -> { file.writeText(TranscriptExport.text(e,r,timestamps,speakers));"text/plain" }
        }
        return file to mime
    }
    fun share(context: Context,file: File,mime: String) {
        val uri=FileProvider.getUriForFile(context,"${context.packageName}.files",file)
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type=mime;putExtra(Intent.EXTRA_STREAM,uri);addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData=android.content.ClipData.newRawUri("Transcript",uri)
        },"Share transcript"))
    }
    private fun pdf(file: File,text: String) {
        val document=PdfDocument()
        try {
            val paint=TextPaint().apply { color=Color.BLACK;textSize=12f;isAntiAlias=true }
            val layout=StaticLayout.Builder.obtain(text,0,text.length,paint,499).setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(3f,1f).build()
            var line=0;var pageNumber=1
            while(line<layout.lineCount) {
                val page=document.startPage(PdfDocument.PageInfo.Builder(595,842,pageNumber++).create())
                val start=layout.getLineTop(line)
                var last=line
                while(last+1<layout.lineCount && layout.getLineBottom(last+1)-start<=746) last++
                val height=layout.getLineBottom(last)-start
                page.canvas.save();page.canvas.clipRect(48,48,547,48+height)
                page.canvas.translate(48f,48f-start);layout.draw(page.canvas);page.canvas.restore()
                document.finishPage(page);line=last+1
            }
            file.outputStream().use { document.writeTo(it) }
        } finally { document.close() }
    }
}
