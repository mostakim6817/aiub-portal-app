package com.alphax.aiubportal.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.alphax.aiubportal.core.auth.PortalAuthenticator
import com.alphax.aiubportal.core.model.PortalAuthState
import com.alphax.aiubportal.core.model.PortalSettings
import com.alphax.aiubportal.core.model.StudentProfile
import com.alphax.aiubportal.core.profile.StudentProfileService
import com.alphax.aiubportal.core.registration.RegistrationHelperConfigParser
import com.alphax.aiubportal.core.registration.RegistrationHelperValidation
import com.alphax.aiubportal.core.security.AppPreferences
import com.alphax.aiubportal.downloads.DownloadRepository
import com.alphax.aiubportal.ui.portal.PortalWebSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PortalViewModel(app: Application) : AndroidViewModel(app) {

    val preferences = AppPreferences(app)
    val authenticator = PortalAuthenticator(app, preferences)

    private val _settings = MutableStateFlow(loadSettingsFromPrefs())
    val settings: StateFlow<PortalSettings> = _settings

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarEvents = _snackbarEvents.asSharedFlow()

    private val _profile = MutableStateFlow<StudentProfile?>(null)
    val profile: StateFlow<StudentProfile?> = _profile

    private var userSignedOutManually = false

    init {
        DownloadRepository.initialize(app)
        PortalWebSession.attachPreferences(preferences)
        viewModelScope.launch {
            authenticator.authState.collect { state ->
                if (state is PortalAuthState.Authenticated) {
                    fetchProfile()
                }
            }
        }
    }

    private fun fetchProfile() {
        viewModelScope.launch {
            runCatching {
                _profile.value = withContext(Dispatchers.IO) { StudentProfileService.loadCurrentProfile() }
            }
        }
    }

    private fun loadSettingsFromPrefs() = PortalSettings(
        themeMode = preferences.themeMode,
        autoSolveCaptcha = preferences.autoSolveCaptcha,
        hapticsEnabled = preferences.hapticsEnabled,
        animationsEnabled = preferences.animationsEnabled,
        autoSignIn = preferences.autoSignIn,
        downloadAlerts = preferences.downloadAlerts,
        captchaAttemptLimit = preferences.captchaAttemptLimit,
        portalPlusActive = preferences.portalPlusActive,
        moduleToggles = preferences.readModuleToggles(),
        registrationHelperEnabled = preferences.registrationHelperEnabled
    )

    fun mutateSettings(transform: (PortalSettings) -> PortalSettings) {
        val before = _settings.value
        val after = transform(before)
        _settings.value = after
        preferences.themeMode = after.themeMode
        preferences.autoSolveCaptcha = after.autoSolveCaptcha
        preferences.hapticsEnabled = after.hapticsEnabled
        preferences.animationsEnabled = after.animationsEnabled
        preferences.autoSignIn = after.autoSignIn
        preferences.downloadAlerts = after.downloadAlerts
        preferences.captchaAttemptLimit = after.captchaAttemptLimit
        preferences.portalPlusActive = after.portalPlusActive
        preferences.writeModuleToggles(after.moduleToggles)
        preferences.registrationHelperEnabled = after.registrationHelperEnabled
        if (before.registrationHelperEnabled != after.registrationHelperEnabled) {
            PortalWebSession.setRegistrationHelperEnabled(after.registrationHelperEnabled)
        }

        if (before.portalPlusActive != after.portalPlusActive || before.moduleToggles != after.moduleToggles) {
            PortalWebSession.notifyExtensionConfigChanged()
        }
    }

    fun syncExtensionTogglesFromStore() {
        _settings.value = _settings.value.copy(
            portalPlusActive = preferences.portalPlusActive,
            moduleToggles = preferences.readModuleToggles()
        )
    }

    fun showMessage(text: String) {
        _snackbarEvents.tryEmit(text)
    }

    fun saveRegistrationHelperConfig(rawJson: String): RegistrationHelperValidation {
        val validation = RegistrationHelperConfigParser.validateAndNormalize(rawJson)
        val config = validation.config ?: return validation
        PortalWebSession.saveRegistrationHelperConfig(config.canonicalJson)
        showMessage("Registration Helper course plan saved")
        return validation
    }

    fun startRegistrationHelper() = PortalWebSession.startRegistrationHelper()

    fun stopRegistrationHelper() = PortalWebSession.stopRegistrationHelper()

    fun signIn(studentId: String, password: String, rememberOnDevice: Boolean) {
        userSignedOutManually = false
        if (rememberOnDevice) {
            preferences.savedUserId = studentId
            preferences.savedPassword = password
            preferences.hasSavedLogin = true
        }
        viewModelScope.launch { authenticator.signIn(studentId, password) }
    }

    fun attemptAutoSignIn() {
        if (!userSignedOutManually &&
            preferences.hasSavedLogin &&
            preferences.autoSignIn &&
            preferences.savedUserId.isNotEmpty()
        ) {
            signIn(preferences.savedUserId, preferences.savedPassword, rememberOnDevice = false)
        }
    }

    fun signOut() {
        userSignedOutManually = true
        resetPortalSession()
    }

    fun handleSessionExpired() {
        resetPortalSession()
        showMessage("Portal session expired")
    }

    private fun resetPortalSession() {
        authenticator.clearSession()
        _profile.value = null
        PortalWebSession.dispose()
        PortalWebSession.wipeWebCookies()
    }
}
