package com.alphax.aiubportal.core.auth

import android.content.Context
import android.graphics.Bitmap
import com.alphax.aiubportal.core.model.PortalAuthState
import com.alphax.aiubportal.core.network.PortalSessionClient
import com.alphax.aiubportal.core.ocr.CaptchaEngine
import com.alphax.aiubportal.core.security.AppPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.jsoup.nodes.Document

/**
 * Handles fresh session authentication against portal.aiub.edu, including CSRF
 * token extraction, automated OCR captcha solving with refresh loops, and manual
 * fallback if OCR cannot solve within the user's configured attempt budget.
 */
class PortalAuthenticator(
    private val context: Context,
    private val prefs: AppPreferences
) {
    private val _authState = MutableStateFlow<PortalAuthState>(PortalAuthState.Idle)
    val authState: StateFlow<PortalAuthState> = _authState

    private var csrfToken = ""
    private var challengeId = ""
    private var challengeImage: Bitmap? = null
    private var pendingManualInput: CompletableDeferred<String>? = null

    var entryUrl: String = "/"
        private set

    var signedInUser: String = ""
        private set

    suspend fun signIn(
        studentId: String,
        password: String,
        maxCaptchaAttempts: Int? = null,
        requestTimeoutMillis: Long? = null
    ) = withContext(Dispatchers.IO) {
        try {
            _authState.value = PortalAuthState.Busy("Connecting to portal…")
            PortalSessionClient.resetSession()

            val (loginPage, _) = PortalSessionClient.fetchHtml("/", timeoutMillis = requestTimeoutMillis)
            csrfToken = loginPage.selectFirst("input[name=__RequestVerificationToken]")?.attr("value").orEmpty()
            challengeId = loginPage.selectFirst("#CaptchaDeText")?.attr("value").orEmpty()

            val captchaReply = resolveChallengeAnswer(maxCaptchaAttempts, requestTimeoutMillis)
            if (captchaReply == null) {
                _authState.value = PortalAuthState.Failed("Captcha could not be solved. Try again or solve it manually.")
                return@withContext
            }

            _authState.value = PortalAuthState.Busy("Signing in…")
            val formFields = mapOf(
                "__RequestVerificationToken" to csrfToken,
                "UserName" to studentId,
                "Password" to password,
                "fingerPrint" to "-",
                "CaptchaDeText" to challengeId,
                "CaptchaInputText" to captchaReply
            )
            val (resultDoc, finalUrl) = PortalSessionClient.submitForm(
                "/",
                formFields,
                refererPath = "/",
                timeoutMillis = requestTimeoutMillis
            )

            if (finalUrl.contains("/Student")) {
                signedInUser = studentId
                entryUrl = finalUrl
                _authState.value = PortalAuthState.Authenticated
            } else {
                _authState.value = PortalAuthState.Failed(
                    extractServerError(resultDoc) ?: "Login failed. Check your credentials."
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Throwable) {
            _authState.value = PortalAuthState.Failed(formatNetworkError(err))
        }
    }

    private suspend fun resolveChallengeAnswer(
        maxCaptchaAttempts: Int?,
        requestTimeoutMillis: Long?
    ): String? {
        if (challengeId.isEmpty()) return ""
        downloadChallengeBitmap(requestTimeoutMillis)

        if (prefs.autoSolveCaptcha) {
            val budget = (maxCaptchaAttempts ?: prefs.captchaAttemptLimit).coerceAtLeast(1)
            for (tryIndex in 1..budget) {
                _authState.value = PortalAuthState.Busy(
                    if (tryIndex == 1) "Solving captcha…" else "Retrying captcha… ($tryIndex/$budget)"
                )
                val bmp = challengeImage ?: break
                val solved = CaptchaEngine.solve(context, bmp)
                if (solved != null) return solved.toString()
                if (tryIndex < budget) {
                    delay(400)
                    reloadChallengeInternal(requestTimeoutMillis)
                }
            }
        }

        val manualBmp = challengeImage ?: return null
        val wait = CompletableDeferred<String>()
        pendingManualInput = wait
        _authState.value = PortalAuthState.ChallengeRequired(manualBmp, 0)
        val entered = wait.await()
        pendingManualInput = null
        return entered.ifBlank { null }
    }

    private fun downloadChallengeBitmap(timeoutMillis: Long? = null) {
        val rawBytes = PortalSessionClient.fetchBytes(
            "/DefaultCaptcha/Generate?t=$challengeId",
            refererPath = "/",
            timeoutMillis = timeoutMillis
        )
        challengeImage = CaptchaEngine.decodeCaptchaBitmap(rawBytes)
    }

    private fun reloadChallengeInternal(timeoutMillis: Long? = null) {
        runCatching {
            val script = PortalSessionClient.postAjaxText(
                "/DefaultCaptcha/Refresh",
                "t=$challengeId&__m__=0",
                "application/x-www-form-urlencoded",
                refererPath = "/",
                timeoutMillis = timeoutMillis
            )
            val nextToken = Regex("""attr\("value",\s*"([^"]+)"""").find(script)?.groupValues?.get(1)
            if (!nextToken.isNullOrEmpty()) challengeId = nextToken
            downloadChallengeBitmap(timeoutMillis)
        }
    }

    suspend fun requestFreshCaptcha() = withContext(Dispatchers.IO) {
        reloadChallengeInternal()
        val bmp = challengeImage ?: return@withContext
        _authState.value = PortalAuthState.ChallengeRequired(bmp, 0)
    }

    fun submitManualAnswer(answer: String) {
        pendingManualInput?.complete(answer)
    }

    fun clearSession() {
        PortalSessionClient.resetSession()
        entryUrl = "/"
        signedInUser = ""
        _authState.value = PortalAuthState.Idle
    }

    fun clearError() {
        if (_authState.value is PortalAuthState.Failed) {
            _authState.value = PortalAuthState.Idle
        }
    }

    private fun extractServerError(doc: Document): String? {
        val summary = doc.select(".validation-summary-errors li, .validation-summary-errors")
            .map { it.text().trim() }
            .filter { it.isNotEmpty() }
        if (summary.isNotEmpty()) return summary.joinToString("\n")

        val fieldErrors = doc.select(".field-validation-error")
            .map { it.text().trim() }
            .filter { it.isNotEmpty() }
        if (fieldErrors.isNotEmpty()) return fieldErrors.joinToString("\n")

        val bodyText = doc.body()?.text().orEmpty()
        if (bodyText.contains("locked", ignoreCase = true)) {
            return "Account is locked. Contact the registrar."
        }
        return null
    }

    private fun formatNetworkError(err: Throwable): String {
        val msg = err.message.orEmpty()
        return when {
            msg.contains("Unable to resolve host", ignoreCase = true) -> "No internet connection."
            msg.contains("timeout", ignoreCase = true) -> "Portal timed out. Try again."
            msg.contains("SSL", ignoreCase = true) -> "Secure connection failed."
            else -> msg.ifBlank { "Something went wrong." }
        }
    }
}
