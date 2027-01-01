package com.corejbh.pocketcorelite.place

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.corejbh.pocketcorelite.archive.DriveAccess
import com.corejbh.pocketcorelite.archive.DriveStore
import com.corejbh.pocketcorelite.archive.PlaceException
import com.corejbh.pocketcorelite.archive.PlaceProblem
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Permission for one Google account of this phone, given by Google Play services.
 *
 * The app never sees a password and holds no secret: Google recognises it by its
 * package name and signature, which the app's owner registered. What it asks for
 * is access to files it created itself. The permission can be withdrawn in the
 * Google account at any time; the archive then waits until it is given again.
 */
internal class GoogleAccess(private val context: Context, private val account: String) : DriveAccess {
    private val request = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope(SCOPE)))
        .setAccount(Account(account, ACCOUNT_TYPE))
        .build()

    /** Null when access is already given, otherwise Google's page to show to the owner. */
    fun ask(): PendingIntent? = authorize().let { if (it.hasResolution()) it.pendingIntent else null }

    fun finish(answer: Intent?) {
        val result = try {
            Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(answer)
        } catch (error: ApiException) {
            throw explained(error)
        }
        if (SCOPE !in result.grantedScopes || result.accessToken == null) {
            throw PlaceException(PlaceProblem.SIGN_IN, "Access to Google Drive was not allowed")
        }
    }

    override fun token(): String {
        val result = authorize()
        // Google wants to ask the owner, and there may be no screen to do that on.
        if (result.hasResolution()) throw PlaceException(PlaceProblem.SIGN_IN, DriveStore.CONNECT_AGAIN)
        return result.accessToken ?: throw PlaceException(PlaceProblem.SIGN_IN, DriveStore.CONNECT_AGAIN)
    }

    override fun renew(refused: String): String {
        wait(Identity.getAuthorizationClient(context).clearToken(ClearTokenRequest.builder().setToken(refused).build()))
        return token()
    }

    private fun authorize(): AuthorizationResult = wait(Identity.getAuthorizationClient(context).authorize(request))

    private fun <T> wait(task: Task<T>): T = try {
        Tasks.await(task, 60, TimeUnit.SECONDS)
    } catch (error: ExecutionException) {
        throw (error.cause as? ApiException)?.let(::explained) ?: PlaceException(PlaceProblem.SIGN_IN, "Google did not answer", error)
    } catch (error: TimeoutException) {
        throw PlaceException(PlaceProblem.OFFLINE, "Google did not answer", error)
    }

    private fun explained(error: ApiException): PlaceException = when (error.statusCode) {
        CommonStatusCodes.NETWORK_ERROR, CommonStatusCodes.TIMEOUT ->
            PlaceException(PlaceProblem.OFFLINE, "Google cannot be reached", error)
        CommonStatusCodes.CANCELED -> PlaceException(
            PlaceProblem.SIGN_IN,
            "Google did not give access. If its page said that the app is being tested, only accounts on its list of testers can use it for now",
            error
        )
        CommonStatusCodes.API_NOT_CONNECTED, ConnectionResult.SERVICE_MISSING, ConnectionResult.SERVICE_DISABLED,
        ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED ->
            PlaceException(PlaceProblem.UNSUITABLE, "Google Play services are missing or too old on this phone", error)
        else -> PlaceException(
            PlaceProblem.SIGN_IN,
            "Google refused this copy of the app (code ${error.statusCode}). Its package name and signature may not be registered yet", error
        )
    }

    companion object {
        const val ACCOUNT_TYPE = "com.google"

        /** Files this app created, and nothing else in the owner's Drive. */
        private const val SCOPE = "https://www.googleapis.com/auth/drive.file"
    }
}
