package com.dfox.onion.account

import com.dfox.onion.BuildConfig
import com.dfox.onion.data.PlanId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Client for the server contract in BILLING-SERVER.md. The app never grants Pro itself: it only reads what the server says. */
class BillingApi(private val auth: AuthRepo) {
    data class Status(val active: Boolean, val plan: PlanId?, val expiresAt: Long, val serverTime: Long, val usdNgnRate: Double)

    val base: String get() = BuildConfig.API_BASE_URL
    val configured: Boolean get() = base.startsWith("https://") && !base.contains("YOUR-DOMAIN")

    /** Null when the server couldn't be reached or the user is signed out. */
    suspend fun status(): Status? {
        if (!configured) return null
        val t = auth.token() ?: return null
        return withContext(Dispatchers.IO) {
            val r = Http.get("$base/api/billing/status", t); val j = r.json()
            if (!r.ok || j == null) return@withContext null
            val exp = j.optLong("expiresAt", 0); val now = j.optLong("serverTime", System.currentTimeMillis())
            Status(active = exp > now && j.optBoolean("active", false), plan = PlanId.entries.firstOrNull { it.name.equals(j.optString("plan"), true) }, expiresAt = exp, serverTime = now, usdNgnRate = j.optDouble("usdNgnRate", 1500.0).takeIf { it > 0 } ?: 1500.0)
        }
    }

    /** Returns the hosted checkout URL, or an error message. */
    suspend fun checkout(plan: PlanId, currency: String = "NGN"): Result<String> {
        if (!configured) return Result.failure(IllegalStateException("Billing server isn't configured in this build"))
        val t = auth.token() ?: return Result.failure(IllegalStateException("Sign in first"))
        return withContext(Dispatchers.IO) {
            val r = Http.postJson("$base/api/billing/checkout", JSONObject().put("plan", plan.name.lowercase()).put("currency", if (currency == "USD") "USD" else "NGN"), t)
            val url = r.json()?.optString("checkoutUrl").orEmpty()
            if (r.ok && url.startsWith("https://")) Result.success(url) else Result.failure(IllegalStateException("Couldn't start checkout (${r.code})"))
        }
    }
}
