package com.phms.app

import android.app.Activity
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import java.util.UUID

internal fun traceDrive(event: String, error: Exception? = null) {
    if (!BuildConfig.DEBUG) return
    val category = when (error) {
        is ApiException -> " apiStatus=${error.statusCode}"
        null -> ""
        else -> " errorClass=${error.javaClass.simpleName}"
    }
    Log.d("PHMSDriveDiag", event + category)
}

/** Each resolution owns a unique registry key and can deliver only one result. */
internal fun requestDriveAuthorization(
    activity: ComponentActivity,
    registry: ActivityResultRegistry,
    complete: (DriveAuthorizationResult) -> Unit
) {
    val client = Identity.getAuthorizationClient(activity)
    fun completeGrant(grant: AuthorizationResult) {
        val token = grant.accessToken
        traceDrive("authorization token present=${!token.isNullOrBlank()}")
        complete(if (token.isNullOrBlank()) DriveAuthorizationResult.Failed else DriveAuthorizationResult.Granted(token))
    }

    val request = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive.appdata")))
        .build()
    traceDrive("authorization request started")
    try {
        client.authorize(request)
            .addOnSuccessListener { result ->
                if (activity.lifecycle.currentState == Lifecycle.State.DESTROYED) return@addOnSuccessListener
                try {
                    if (result.hasResolution()) {
                        val pending = checkNotNull(result.pendingIntent)
                        launchDriveResolution(registry, activity.lifecycle,
                            IntentSenderRequest.Builder(pending.intentSender).build()) { response ->
                            try {
                                val data = response.data
                                traceDrive("authorization callback ok=${response.resultCode == Activity.RESULT_OK} intentPresent=${data != null}")
                                when {
                                    response.resultCode == Activity.RESULT_CANCELED ->
                                        complete(DriveAuthorizationResult.Canceled)
                                    response.resultCode != Activity.RESULT_OK || data == null ->
                                        complete(DriveAuthorizationResult.Failed)
                                    else -> {
                                        val grant = client.getAuthorizationResultFromIntent(data)
                                        completeGrant(grant)
                                    }
                                }
                            } catch (error: Exception) {
                                traceDrive("authorization result failed", error)
                                complete(DriveAuthorizationResult.Failed)
                            }
                        }
                    } else completeGrant(result)
                } catch (error: Exception) {
                    traceDrive("authorization resolution failed", error)
                    complete(DriveAuthorizationResult.Failed)
                }
            }
            .addOnFailureListener { error ->
                if (activity.lifecycle.currentState != Lifecycle.State.DESTROYED) {
                    traceDrive("authorization API failed", error)
                    complete(DriveAuthorizationResult.Failed)
                }
            }
    } catch (error: Exception) {
        traceDrive("authorization request failed", error)
        complete(DriveAuthorizationResult.Failed)
    }
}

internal fun launchDriveResolution(
    registry: ActivityResultRegistry,
    lifecycle: Lifecycle,
    request: IntentSenderRequest,
    complete: (ActivityResult) -> Unit
) {
    // A recreated Activity will never register this key or replay the pending operation.
    val key = "phms-drive-${UUID.randomUUID()}"
    val contract = ActivityResultContracts.StartIntentSenderForResult()
    var cleanup = {}
    val launcher = registry.register(key, contract) { result ->
        cleanup()
        complete(result)
    }
    val observer = object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) = cleanup()
    }
    cleanup = {
        launcher.unregister()
        lifecycle.removeObserver(observer)
    }
    lifecycle.addObserver(observer)
    try {
        launcher.launch(request)
    } catch (error: Exception) {
        cleanup()
        throw error
    }
}
