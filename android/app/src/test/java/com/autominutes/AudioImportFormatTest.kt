package com.autominutes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioImportFormatTest {
    @Test fun recognizesM4aWithoutFilenameOrAudioMime() {
        assertEquals("m4a", audioExtension("Recording", "application/octet-stream", "....ftypM4A ".toByteArray()))
    }

    @Test fun resolvesM4aAliasAndPreservesCompatibleMp4Extension() {
        assertEquals("m4a", audioExtension("Recording.M4A", "application/octet-stream", byteArrayOf()))
        assertEquals("m4a", audioExtension("Recording", "audio/x-m4a", byteArrayOf()))
        assertEquals("mp4", audioExtension("Recording.mp4", "video/mp4", "....ftypisom".toByteArray()))
    }

    @Test fun prefersKnownContainerOverMisleadingSuffixAndRejectsUnsupportedFiles() {
        assertEquals("wav", audioExtension("Recording.mp3", "audio/mpeg", "RIFF....WAVE".toByteArray()))
        assertNull(audioExtension("Document.pdf", "application/pdf", "%PDF".toByteArray()))
    }
}
