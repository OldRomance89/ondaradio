package it.ondaradio.tv

import android.app.Activity
import android.app.UiModeManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle

/**
 * Punto di ingresso unico: sulla TV apre l'interfaccia per telecomando,
 * su telefono e tablet quella touch. Non mostra nulla e si chiude subito.
 */
class RouterActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val target = if (isTelevision()) MainActivity::class.java else PhoneActivity::class.java
        startActivity(Intent(this, target))
        finish()
    }

    private fun isTelevision(): Boolean {
        val uiMode = getSystemService(UiModeManager::class.java)?.currentModeType
        return uiMode == Configuration.UI_MODE_TYPE_TELEVISION ||
            packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
            packageManager.hasSystemFeature("amazon.hardware.fire_tv")
    }
}
