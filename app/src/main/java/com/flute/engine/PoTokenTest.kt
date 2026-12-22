package com.flute.engine

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * PoToken A/B proof test (2026-12-22) — LAB ONLY, Flute untouched.
 *
 * Sawal teen hain:
 *  1. Token mint hota hai ya nahi (cold / warm time)?
 *  2. ANDROID_VR aur IOS leg token ke saath vs bina token —
 *     LOGIN_REQUIRED / HTTP 400 aata hai ya jaata hai?
 *  3. pot= wala audio URL asal me bajta hai (206) ya 403 deta hai?
 *
 * Har line [POTOKEN] tag se log hoti hai taaki Copy Log me
 * token ready / timeout / rejected alag-alag dikhe. Token ki
 * value kabhi log nahi hoti, sirf length.
 */
object PoTokenTest {
    private val running = AtomicBoolean(false)

    suspend fun run(context: Context, videoId: String, title: String, secondVideoId: String?) {
        if (!running.compareAndSet(false, true)) {
            EngineLog.log("POTOKEN", "test pehle se chal raha hai, ruko")
            return
        }
        try {
            withContext(Dispatchers.IO) { runBlockingTest(context, videoId, title, secondVideoId) }
        } catch (t: Throwable) {
            EngineLog.log("POTOKEN", "test FAIL ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            running.set(false)
        }
    }

    private fun runBlockingTest(context: Context, videoId: String, title: String, secondVideoId: String?) {
        val client = StreamResolver.innerTubeClient
        EngineLog.log("POTOKEN", "=== TEST START \"$title\" $videoId ===")

        // 1) visitorData (token ka sessionId yahi hai)
        var start = System.currentTimeMillis()
        val visitorData = client.visitorDataSync()
        EngineLog.log(
            "POTOKEN",
            "visitorData ${if (visitorData.isEmpty()) "MISSING" else "mila len=${visitorData.length}"} " +
                "${System.currentTimeMillis() - start}ms"
        )
        if (visitorData.isEmpty()) {
            EngineLog.log("POTOKEN", "VERDICT: visitorData nahi mila, token test aage nahi badh sakta")
            return
        }

        // 2) Bina token dono leg (baseline)
        EngineLog.log("POTOKEN", client.testPlayerLegSync(videoId, "ANDROID_VR", "", ""))
        EngineLog.log("POTOKEN", client.testPlayerLegSync(videoId, "IOS", "", ""))

        // 3) Token mint — cold (pehli baar WebView + BotGuard)
        FlutePoTokenManager.initialize(context)
        start = System.currentTimeMillis()
        val cold = FlutePoTokenManager.getTokens(videoId, visitorData, 25_000L)
        val coldMs = System.currentTimeMillis() - start
        if (cold == null) {
            EngineLog.log("POTOKEN", "token TIMEOUT/FAIL cold ${coldMs}ms — token nahi bana")
            EngineLog.log("POTOKEN", "VERDICT: token mint fail, Flute me lagana bekaar jab tak ye theek na ho")
            return
        }
        EngineLog.log(
            "POTOKEN",
            "token READY cold ${coldMs}ms playerLen=${cold.playerRequestPoToken.length} " +
                "streamingLen=${cold.streamingDataPoToken.length}"
        )

        // 4) Warm mint — dusra gaana ho to uska token (generator garam),
        //    nahi to wahi gaana cache se.
        start = System.currentTimeMillis()
        val warmId = secondVideoId?.takeIf { it.isNotEmpty() && it != videoId }
        val warm = FlutePoTokenManager.getTokens(warmId ?: videoId, visitorData, 25_000L)
        EngineLog.log(
            "POTOKEN",
            if (warm == null) "token TIMEOUT/FAIL warm ${System.currentTimeMillis() - start}ms"
            else "token READY warm${if (warmId == null) " (cache)" else " dusra-gaana"} " +
                "${System.currentTimeMillis() - start}ms"
        )

        // 5) Token ke saath dono leg + pot= URL probe
        EngineLog.log(
            "POTOKEN",
            client.testPlayerLegSync(
                videoId, "ANDROID_VR",
                cold.playerRequestPoToken, cold.streamingDataPoToken
            )
        )
        EngineLog.log(
            "POTOKEN",
            client.testPlayerLegSync(
                videoId, "IOS",
                cold.playerRequestPoToken, cold.streamingDataPoToken
            )
        )

        EngineLog.log(
            "POTOKEN",
            "=== TEST KHATAM — upar bina-token vs token-ke-saath status milao; " +
                "URL-probe HTTP 206/200 = bajega, 403 = reject. Copy Log bhej do ==="
        )
    }
}
