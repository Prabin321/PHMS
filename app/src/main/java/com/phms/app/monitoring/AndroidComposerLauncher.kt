package com.phms.app.monitoring

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner

/**
 * Designee Delivery Stage 1: opens the device's own SMS or e-mail composer with the message filled
 * in (ACTION_SENDTO, so only messaging or e-mail apps can handle it). Needs a resumed [Activity]:
 * it cannot be built from an application context, a service or WorkManager, so no composer is
 * ever opened in the background. It sends nothing and requests no permission; Android or the
 * user's app does whatever happens next. Destinations and text are never logged.
 */
internal class AndroidComposerLauncher(private val activity: Activity) : ComposerLauncher {
    override fun launch(request: ComposerRequest): LaunchResult = launchAuthorized(request) { block -> block(); true }

    /**
     * The launch's authorization point, all synchronous on the main thread: the Activity must be
     * resumed (not paused, stopping or finishing); then, inside [authorize] (the session lock), the
     * activity is started. A logout, account switch or idle expiry either happens before (nothing
     * starts) or after `startActivity` returned.
     */
    override fun launchAuthorized(request: ComposerRequest, authorize: (() -> Unit) -> Boolean): LaunchResult {
        if (Looper.myLooper() != Looper.getMainLooper()) return LaunchResult.NOT_STARTED
        if (activity.isFinishing || activity.isDestroyed) return LaunchResult.NOT_STARTED
        val lifecycle = (activity as? LifecycleOwner)?.lifecycle
        if (lifecycle != null && !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return LaunchResult.NOT_STARTED
        val intent = intent(request)
        var result = LaunchResult.NOT_STARTED
        val authorized = authorize {
            result = try {
                activity.startActivity(intent)
                LaunchResult.OPENED
            } catch (_: ActivityNotFoundException) {
                LaunchResult.NO_COMPATIBLE_APP
            } catch (_: SecurityException) {
                LaunchResult.NO_COMPATIBLE_APP // The only matching app does not accept PHMS's intent.
            }
        }
        return if (authorized) result else LaunchResult.NOT_STARTED
    }

    companion object {
        /** The composer intent for [request]: one recipient, URI-encoded, with the generic text. */
        fun intent(request: ComposerRequest): Intent = when (request.channel) {
            DeliveryChannel.DESIGNEE_SMS -> Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(request.destination)))
                .putExtra("sms_body", request.body)
            DeliveryChannel.DESIGNEE_EMAIL -> Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + Uri.encode(request.destination)))
                .putExtra(Intent.EXTRA_SUBJECT, request.subject)
                .putExtra(Intent.EXTRA_TEXT, request.body)
            DeliveryChannel.LOCAL_NOTIFICATION -> throw IllegalArgumentException("Not a designee channel")
        }
    }
}
