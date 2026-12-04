package com.autominutes

import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.json.JSONObject

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28])
class TranscriptCacheTest {
    @Test fun groupCachesNeverMixAndFinalCannotRegressToLive() {
        val ctx=RuntimeEnvironment.getApplication()
        val a=Pairing("test",443,"","alice",spaceId="a")
        val b=a.copy(token="bravo",spaceId="b")
        val first=TranscriptCache(ctx,a,"record")
        val second=TranscriptCache(ctx,b,"record")
        first.write(JSONObject().put("status","live").put("text","draft"))
        assertNull(second.read())
        first.write(JSONObject().put("status","ready").put("text","final"))
        first.write(JSONObject().put("status","live").put("text","old draft"))
        assertEquals("final",first.read()!!.getString("text"))
        second.write(JSONObject().put("status","ready").put("text","other group"))
        first.clear()
        assertNull(first.read())
        assertEquals("other group",second.read()!!.getString("text"))
    }
    @Test fun renewedPersonalCredentialKeepsOwnCache() {
        val ctx=RuntimeEnvironment.getApplication()
        val a=Pairing("test",443,"","old",spaceId="personal:one")
        TranscriptCache(ctx,a,"personal-record").write(JSONObject().put("status","ready").put("text","mine"))
        assertEquals("mine",TranscriptCache(ctx,a.copy(token="renewed"),"personal-record").read()!!.getString("text"))
        assertNull(TranscriptCache(ctx,a.copy(spaceId="personal:two"),"personal-record").read())
    }
}
