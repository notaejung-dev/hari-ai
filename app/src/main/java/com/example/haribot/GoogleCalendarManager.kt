package com.example.haribot

import android.app.Activity
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// 구글 계정으로 로그인해 캘린더에 일정을 등록하는 관리자
class GoogleCalendarManager(private val activity: Activity) {

    private val client = OkHttpClient()
    private var accessToken: String? = null
    private var pendingCallback: ((Boolean, String) -> Unit)? = null

    companion object {
        const val REQUEST_CODE = 9001
        private const val SCOPE = "https://www.googleapis.com/auth/calendar.events"
    }

    // 구글 계정 권한을 요청한다. 이미 허용돼 있으면 바로 토큰을 받는다
    fun connect(onResult: (Boolean, String) -> Unit) {
        pendingCallback = onResult
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(SCOPE)))
            .build()
        Identity.getAuthorizationClient(activity)
            .authorize(request)
            .addOnSuccessListener { result -> handleResult(result) }
            .addOnFailureListener { e ->
                onResult(false, "구글 연결에 실패했어요: ${e.message}")
            }
    }

    // 권한 화면에서 돌아온 결과를 처리한다
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQUEST_CODE) return
        try {
            val result = Identity.getAuthorizationClient(activity)
                .getAuthorizationResultFromIntent(data)
            handleResult(result)
        } catch (e: Exception) {
            pendingCallback?.invoke(false, "구글 연결이 취소됐어요.")
        }
    }

    // 토큰을 받았는지 확인하고 콜백을 부른다
    private fun handleResult(result: AuthorizationResult) {
        if (result.hasResolution()) {
            // 사용자가 권한 화면에서 허용해야 하는 경우
            val pendingIntent = result.pendingIntent
            if (pendingIntent != null) {
                activity.startIntentSenderForResult(
                    pendingIntent.intentSender, REQUEST_CODE, null, 0, 0, 0
                )
            } else {
                pendingCallback?.invoke(false, "구글 권한 화면을 열 수 없어요.")
            }
        } else {
            accessToken = result.accessToken
            pendingCallback?.invoke(accessToken != null, "구글 캘린더가 연결됐어요.")
        }
    }

    // 연결된 계정의 기본 캘린더에 일정을 등록한다
    fun insertEvent(title: String, startMillis: Long, onResult: (Boolean, String) -> Unit) {
        val token = accessToken
        if (token == null) {
            onResult(false, "먼저 설정에서 구글 캘린더를 연결해 주세요.")
            return
        }
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.KOREA).apply {
            timeZone = TimeZone.getTimeZone("Asia/Seoul")
        }
        val body = JSONObject().apply {
            put("summary", title)
            put("start", JSONObject().apply {
                put("dateTime", format.format(Date(startMillis)))
                put("timeZone", "Asia/Seoul")
            })
            put("end", JSONObject().apply {
                put("dateTime", format.format(Date(startMillis + 60 * 60 * 1000)))
                put("timeZone", "Asia/Seoul")
            })
        }
        val request = Request.Builder()
            .url("https://www.googleapis.com/calendar/v3/calendars/primary/events")
            .header("Authorization", "Bearer $token")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                onResult(false, "일정 등록에 실패했어요.")
            }

            override fun onResponse(call: Call, response: Response) {
                if (response.isSuccessful) {
                    onResult(true, "네, 캘린더에 등록했어요.")
                } else {
                    onResult(false, "일정 등록에 실패했어요. 구글 연결을 다시 확인해 주세요.")
                }
            }
        })
    }
}
