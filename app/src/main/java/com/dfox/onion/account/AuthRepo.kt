package com.dfox.onion.account

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.dfox.onion.BuildConfig
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Google sign-in (Credential Manager) exchanged for a Firebase session over the Firebase Auth REST API, so no Firebase SDK
 * or google-services plugin is needed. The refresh token is kept in app-private storage.
 */
class AuthRepo(private val ctx: Context) {
    sealed class SignIn { data class Ok(val email: String) : SignIn(); object Cancelled : SignIn(); data class Failed(val reason: String) : SignIn() }

    private val prefs = ctx.getSharedPreferences("onion_auth", Context.MODE_PRIVATE)
    private var idToken: String? = null
    private var idExpiresAt = 0L

    val email: String? get() = prefs.getString("email", null)
    val signedIn: Boolean get() = prefs.getString("refresh", null) != null
    val configured: Boolean get() = BuildConfig.FIREBASE_API_KEY.isNotBlank() && BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()

    suspend fun signIn(activity: Activity): SignIn {
        if (!configured) return SignIn.Failed("Google sign-in isn't configured in this build")
        var picked = ""
        val googleToken = try {
            // The option meant for a sign-in button. It reports setup errors that GetGoogleIdOption hides as "no credential".
            val option = GetSignInWithGoogleOption.Builder(BuildConfig.GOOGLE_WEB_CLIENT_ID).build()
            val res = CredentialManager.create(activity).getCredential(activity, GetCredentialRequest.Builder().addCredentialOption(option).build())
            val cred = res.credential
            if (cred is CustomCredential && cred.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) GoogleIdTokenCredential.createFrom(cred.data).also { picked = it.id }.idToken
            else return SignIn.Failed("Unexpected sign-in response")
        } // A setup fault (wrong SHA-1, consent screen) can also arrive as a "cancellation" after an account is picked, so show it.
        catch (e: GetCredentialCancellationException) { return SignIn.Failed(diagnose(e)) }
        catch (e: GetCredentialException) { return SignIn.Failed(diagnose(e)) }
        return withContext(Dispatchers.IO) {
            val body = JSONObject().put("postBody", "id_token=$googleToken&providerId=google.com").put("requestUri", "http://localhost")
                .put("returnSecureToken", true).put("returnIdpCredential", true)
            val r = Http.postJson("https://identitytoolkit.googleapis.com/v1/accounts:signInWithIdp?key=${BuildConfig.FIREBASE_API_KEY}", body)
            val j = r.json()
            if (!r.ok || j == null) return@withContext SignIn.Failed("Couldn't complete sign-in (${r.code}${j?.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""}). Check that Google is enabled under Firebase Authentication and the API key matches the project.")
            store(j.optString("idToken"), j.optString("refreshToken"), j.optString("expiresIn", "3600").toLongOrNull() ?: 3600, j.optString("email").ifBlank { picked })
            SignIn.Ok(j.optString("email").ifBlank { picked })
        }
    }

    /** Google's own error plus the values Firebase has to match, read from the installed app. */
    private fun diagnose(e: GetCredentialException) = listOf(
        "Error: ${e.javaClass.simpleName}",
        "Type: ${e.type}",
        "Message: ${e.errorMessage ?: "(none given)"}",
        "Package: ${ctx.packageName}",
        "Installed SHA-1: ${installedSha1()}",
        "Web client ID: ${BuildConfig.GOOGLE_WEB_CLIENT_ID}",
    ).joinToString("\n\n")

    private fun installedSha1(): String = runCatching {
        val pm = ctx.packageManager
        val certs = if (Build.VERSION.SDK_INT >= 28)
            pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
        else @Suppress("DEPRECATION") pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES).signatures
        MessageDigest.getInstance("SHA-1").digest(certs!!.first().toByteArray()).joinToString(":") { "%02X".format(it) }
    }.getOrDefault("unreadable")

    private fun store(id: String, refresh: String, expiresInSec: Long, email: String?) {
        idToken = id; idExpiresAt = System.currentTimeMillis() + (expiresInSec - 60) * 1000
        prefs.edit().putString("refresh", refresh).apply { if (!email.isNullOrEmpty()) putString("email", email) }.apply()
    }

    /** A valid Firebase ID token, refreshed when needed; null if signed out or offline. */
    suspend fun token(): String? = withContext(Dispatchers.IO) {
        idToken?.takeIf { System.currentTimeMillis() < idExpiresAt }?.let { return@withContext it }
        val refresh = prefs.getString("refresh", null) ?: return@withContext null
        val r = Http.postForm("https://securetoken.googleapis.com/v1/token?key=${BuildConfig.FIREBASE_API_KEY}", mapOf("grant_type" to "refresh_token", "refresh_token" to refresh))
        val j = r.json()
        if (r.ok && j != null) { store(j.optString("id_token"), j.optString("refresh_token", refresh), j.optString("expires_in", "3600").toLongOrNull() ?: 3600, null); idToken }
        else { if (r.code == 400 || r.code == 401) clear(); null }   // revoked/invalid -> signed out; network errors keep the session
    }

    private fun clear() { idToken = null; idExpiresAt = 0; prefs.edit().clear().apply() }

    suspend fun signOut(activity: Activity?) {
        clear()
        if (activity != null) runCatching { CredentialManager.create(activity).clearCredentialState(ClearCredentialStateRequest()) }
    }

    /** Asks the server to erase this user's records, then deletes the Firebase user. True when the account is gone. */
    suspend fun deleteAccount(apiBase: String): Boolean = withContext(Dispatchers.IO) {
        val t = token() ?: return@withContext false
        val srv = Http.postJson("$apiBase/api/account/delete", JSONObject(), t)
        if (!srv.ok || srv.json()?.optBoolean("deleted", false) != true) return@withContext false // never delete Firebase identity until server cleanup is confirmed
        val r = Http.postJson("https://identitytoolkit.googleapis.com/v1/accounts:delete?key=${BuildConfig.FIREBASE_API_KEY}", JSONObject().put("idToken", t))
        if (r.ok) { clear(); true } else false
    }
}
