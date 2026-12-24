package com.dfox.onion.account

import com.dfox.onion.BuildConfig
import com.dfox.onion.data.PLANS
import com.dfox.onion.data.PlanId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URL

/** Native client for Onion's web billing contract. The server is always authoritative for money and entitlement. */
class BillingApi(private val auth: AuthRepo) {
    data class Status(val active: Boolean, val plan: PlanId?, val expiresAt: Long, val serverTime: Long, val usdNgnRate: Double)
    data class Checkout(val url: String, val reference: String?, val ticket: String, val encryptionKey: String)
    data class Transaction(val reference: String, val plan: String, val amount: Double, val currency: String, val status: String, val createdAt: Long, val paidAt: Long, val expiresAt: Long)

    val base: String get() = BuildConfig.API_BASE_URL.trimEnd('/')
    val configured: Boolean get() = base.startsWith("https://") && !base.contains("YOUR-DOMAIN")

    private suspend fun tokenOrThrow(): String = auth.token() ?: throw IllegalStateException("Sign in first")
    private fun message(reply: Http.Reply, fallback: String): String = reply.json()?.optString("message")?.takeIf { it.isNotBlank() } ?: fallback

    /** Why the last [status] call failed, for the error box. */
    @Volatile var lastError = ""
        private set

    /** Null means offline/unavailable; an inactive server reply is a definite no. */
    suspend fun status(): Status? {
        if (!configured) { lastError = "No server address in this build (onion.apiBaseUrl)"; return null }
        val t = auth.token() ?: run { lastError = "No sign-in token. Sign out, then sign in again"; return null }
        return withContext(Dispatchers.IO) {
            // A GET is safe to repeat: try once more if the first request never got a reply.
            val r = Http.get("$base/api/billing/status", t).let { if (it.code == -1) Http.get("$base/api/billing/status", t) else it }
            val j = r.json()
            if (!r.ok || j == null) {
                val said = j?.let { it.optString("message").ifBlank { it.optString("error") } }.orEmpty()
                lastError = "GET $base/api/billing/status\n\nHTTP ${r.code}\n\nServer said: ${said.ifBlank { if (r.code == -1) "(no reply: ${r.body})" else "(nothing readable)" }}"
                return@withContext null
            }
            val exp = j.optLong("expiresAt", 0L)
            val now = j.optLong("serverTime", System.currentTimeMillis())
            Status(j.optBoolean("active", false) && exp > now,
                PlanId.entries.firstOrNull { it.name.equals(j.optString("plan"), true) }, exp, now,
                j.optDouble("usdNgnRate", 1500.0).takeIf { it > 0 } ?: 1500.0)
        }
    }

    /** Server creates and prices the hosted order; no amount is accepted from this client. */
    suspend fun checkout(plan: PlanId, currency: String = "USD"): Result<Checkout> {
        if (!configured) return Result.failure(IllegalStateException("Billing server isn't configured in this build"))
        val t = runCatching { tokenOrThrow() }.getOrElse { return Result.failure(it) }
        return withContext(Dispatchers.IO) {
            val r = Http.postJson("$base/api/billing/checkout", JSONObject()
                .put("plan", plan.name.lowercase())
                .put("currency", if (currency.equals("USD", true)) "USD" else "NGN")
                .put("nativeApp", true), t)
            val j = r.json()
            val raw = j?.optString("checkoutUrl").orEmpty()
            val safe = runCatching { URL(raw) }.getOrNull()
            val ticket = j?.optString("paymentTicket").orEmpty().ifBlank { runCatching { URL(raw).ref }.getOrNull().orEmpty() }
            val key = j?.optString("encryptionKey").orEmpty()
            if (r.ok && safe?.protocol == "https" && ticket.isNotBlank() && key.isNotBlank()) Result.success(Checkout(raw, j?.optString("txRef")?.takeIf { it.isNotBlank() }, ticket, key))
            else Result.failure(IllegalStateException(message(r, "Couldn't start checkout (${r.code})")))
        }
    }

    /** Sends already-encrypted card/authorization data to the ticket-scoped charge endpoint. */
    suspend fun charge(ticket: String, payload: JSONObject): Result<JSONObject> = withContext(Dispatchers.IO) {
        val body = JSONObject(payload.toString()).put("ticket", ticket)
        val r = Http.postJson("$base/api/billing/charge", body)
        val j = r.json()
        if (r.ok && j != null) Result.success(j)
        else Result.failure(IllegalStateException(message(r, "Payment could not be processed (${r.code})")))
    }

    suspend fun history(): List<Transaction>? {
        if (!configured) return null
        val t = auth.token() ?: return null
        return withContext(Dispatchers.IO) {
            val r = Http.get("$base/api/billing/history", t); val j = r.json()
            if (!r.ok || j == null) return@withContext null
            val rows = j.optJSONArray("transactions") ?: return@withContext emptyList()
            (0 until rows.length()).mapNotNull { i -> runCatching {
                val o = rows.getJSONObject(i)
                Transaction(o.optString("reference"), o.optString("plan"), o.optDouble("amount"), o.optString("currency", "NGN"), o.optString("status"), o.optLong("createdAt"), o.optLong("paidAt"), o.optLong("expiresAt"))
            }.getOrNull() }
        }
    }

    fun priceUsd(plan: PlanId): Double = PLANS.first { it.id == plan }.usd
}
