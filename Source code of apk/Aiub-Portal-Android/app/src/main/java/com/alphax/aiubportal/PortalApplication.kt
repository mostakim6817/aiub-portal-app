package com.alphax.aiubportal

import android.app.Application
import android.webkit.CookieManager
import com.alphax.aiubportal.core.network.PortalSessionClient
import com.alphax.aiubportal.downloads.DownloadForegroundService
import com.alphax.aiubportal.downloads.DownloadRepository

class PortalApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        DownloadRepository.initialize(this)
        DownloadForegroundService.registerChannels(this)
        // Keep portal cookies session-only; the encrypted offline Home snapshot is separate.
        PortalSessionClient.resetSession()
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
    }
}
