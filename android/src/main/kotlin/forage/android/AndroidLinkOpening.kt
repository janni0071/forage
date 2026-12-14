package forage.android

import android.content.Context
import android.content.Intent
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState
import android.net.Uri
import android.provider.Settings
import forage.app.LinkOpening

/**
 * YouTube's links opening in Forage: Android opens a website's links in an app only where the app
 * is verified for the site (YouTube's own) or the user added them for it in "Open by default".
 * Forage asks Android which it has, and opens that page for adding them.
 */
class AndroidLinkOpening(private val context: Context) : LinkOpening {
    override val hosts = listOf("www.youtube.com", "youtube.com", "m.youtube.com", "youtu.be")

    override fun openedHere(): Set<String> = runCatching {
        val state = context.getSystemService(DomainVerificationManager::class.java)?.getDomainVerificationUserState(context.packageName)
            ?: return emptySet()
        state.hostToStateMap.filterValues { it == DomainVerificationUserState.DOMAIN_STATE_SELECTED || it == DomainVerificationUserState.DOMAIN_STATE_VERIFIED }.keys
    }.getOrDefault(emptySet())

    override fun openSettings() {
        val intent = Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure {
            // Older or unusual systems: the app's own page, where "Open by default" is.
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
