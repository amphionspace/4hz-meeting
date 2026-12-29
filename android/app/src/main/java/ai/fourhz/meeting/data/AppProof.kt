package ai.fourhz.meeting.data

import ai.fourhz.meeting.BuildConfig
import android.content.Context
import com.google.android.gms.tasks.Task
import com.google.android.play.core.integrity.IntegrityManagerFactory
import com.google.android.play.core.integrity.StandardIntegrityManager.PrepareIntegrityTokenRequest
import com.google.android.play.core.integrity.StandardIntegrityManager.StandardIntegrityTokenRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Base64
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** 注册来源证明：由 Google Play 签发，绑定服务端的一次性挑战和注册邮箱，别人拿去也不能用于其他账号。 */
object AppProof {
    /** 与服务端 meetingBinding 一致。 */
    internal fun binding(challenge: String, email: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest((challenge + "\n" + email.trim().lowercase()).toByteArray()))

    /** 设备没有 Play 服务或暂时取不到时返回 null：仍可注册和使用，只是不能领取应用专属优惠。 */
    suspend fun create(context: Context, email: String): JSONObject? {
        if (BuildConfig.PLAY_PROJECT == 0L) return null
        return try {
            withTimeout(20_000) {
                val challenge = GlobalPortal.challenge()
                if (challenge.isEmpty()) return@withTimeout null
                val provider = IntegrityManagerFactory.createStandard(context.applicationContext).prepareIntegrityToken(
                    PrepareIntegrityTokenRequest.builder().setCloudProjectNumber(BuildConfig.PLAY_PROJECT).build()).result()
                val token = provider.request(
                    StandardIntegrityTokenRequest.builder().setRequestHash(binding(challenge, email)).build()).result().token()
                JSONObject().put("challenge", challenge).put("evidence", token)
            }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun <T> Task<T>.result(): T = suspendCancellableCoroutine { next ->
        addOnSuccessListener { next.resume(it) }
        addOnFailureListener { next.resumeWithException(it) }
    }
}
