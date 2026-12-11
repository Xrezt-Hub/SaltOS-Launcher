/*
 * Copyright (c) 2026 Xrezt-Hub. All rights reserved.
 * Proprietary and Confidential - SaltOS Launcher (com.saltos.launcher).
 * Unauthorized copying, distribution, or modification of this file is strictly prohibited.
 */

package com.saltos.mcengine.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Clean-room Microsoft OAuth2 (Device Code & Authorization Code + PKCE) -> Xbox Live -> XSTS ->
 * Minecraft Services authentication pipeline for SaltOS Launcher.
 */
class MicrosoftAuthManager(
    private val clientId: String,
    private val redirectUri: String = DEFAULT_REDIRECT_URI,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val json: Json = defaultJson()
) {
    companion object {
        private const val MSA_AUTHORIZE_URL =
            "https://login.microsoftonline.com/consumers/oauth2/v2.0/authorize"
        private const val MSA_DEVICE_CODE_URL =
            "https://login.microsoftonline.com/consumers/oauth2/v2.0/devicecode"
        private const val MSA_TOKEN_URL =
            "https://login.microsoftonline.com/consumers/oauth2/v2.0/token"

        private const val XBOX_LIVE_AUTH_URL =
            "https://user.auth.xboxlive.com/user/authenticate"
        private const val XSTS_AUTH_URL =
            "https://xsts.auth.xboxlive.com/xsts/authorize"

        private const val MC_LOGIN_WITH_XBOX_URL =
            "https://api.minecraftservices.com/authentication/login_with_xbox"
        private const val MC_ENTITLEMENTS_URL =
            "https://api.minecraftservices.com/entitlements/mcstore"
        private const val MC_PROFILE_URL =
            "https://api.minecraftservices.com/minecraft/profile"

        const val OAUTH_SCOPE = "XboxLive.signin offline_access"
        const val DEFAULT_REDIRECT_URI = "saltos://auth/callback"
        private const val TOKEN_EXPIRY_SKEW_MS = 60_000L

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()

        fun defaultJson(): Json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            explicitNulls = false
        }
    }

    // -------------------------------------------------------------------------
    // PKCE (Authorization Code Flow)
    // -------------------------------------------------------------------------

    /**
     * Generates an RFC 7636 PKCE verifier/challenge pair using SHA-256 (S256).
     */
    fun generatePkceChallenge(): PkceChallenge {
        val verifierBytes = ByteArray(64)
        SecureRandom().nextBytes(verifierBytes)
        val verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(verifierBytes)
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        val stateBytes = ByteArray(24)
        SecureRandom().nextBytes(stateBytes)
        val state = Base64.getUrlEncoder().withoutPadding().encodeToString(stateBytes)
        return PkceChallenge(
            codeVerifier = verifier,
            codeChallenge = challenge,
            state = state
        )
    }

    /**
     * Constructs the official Microsoft OAuth2 authorization URL for browser / Custom Tab PKCE login.
     */
    fun buildPkceAuthorizationUrl(pkce: PkceChallenge): String {
        return MSA_AUTHORIZE_URL.toHttpUrl().newBuilder()
            .addQueryParameter("client_id", clientId)
            .addQueryParameter("response_type", "code")
            .addQueryParameter("redirect_uri", redirectUri)
            .addQueryParameter("response_mode", "query")
            .addQueryParameter("scope", OAUTH_SCOPE)
            .addQueryParameter("code_challenge", pkce.codeChallenge)
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("state", pkce.state)
            .addQueryParameter("prompt", "select_account")
            .build()
            .toString()
    }

    /**
     * Exchanges an authorization code obtained from the PKCE redirect callback for a full
     * authenticated [MinecraftSession].
     */
    suspend fun authenticateWithPkceCode(
        authorizationCode: String,
        codeVerifier: String
    ): MinecraftSession = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("client_id", clientId)
            .add("grant_type", "authorization_code")
            .add("code", authorizationCode)
            .add("redirect_uri", redirectUri)
            .add("code_verifier", codeVerifier)
            .add("scope", OAUTH_SCOPE)
            .build()

        val msaToken = executeTokenRequest(form)
        completeMinecraftAuthChain(msaToken)
    }

    // -------------------------------------------------------------------------
    // OAuth2 Device Code Flow
    // -------------------------------------------------------------------------

    /**
     * Initiates an OAuth2 Device Code authorization request for headless or TV/controller sign-in.
     */
    suspend fun requestDeviceCode(): DeviceCodeResponse = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("client_id", clientId)
            .add("scope", OAUTH_SCOPE)
            .build()

        val request = Request.Builder()
            .url(MSA_DEVICE_CODE_URL)
            .post(form)
            .header("Accept", "application/json")
            .build()

        val body = executeForBody(request, "Microsoft device code request")
        json.decodeFromString<DeviceCodeResponse>(body)
    }

    /**
     * Polls Microsoft's token endpoint until the user completes device code sign-in, cancels,
     * or the device code expires, then runs the full Xbox Live -> XSTS -> Minecraft chain.
     */
    suspend fun pollDeviceCodeAndAuthenticate(
        deviceCode: DeviceCodeResponse,
        onPollTick: (suspend (elapsedSeconds: Int) -> Unit)? = null
    ): MinecraftSession = withContext(Dispatchers.IO) {
        var pollIntervalSec = deviceCode.intervalSeconds.coerceAtLeast(2)
        val deadlineMs = System.currentTimeMillis() + (deviceCode.expiresInSeconds * 1000L)
        val startMs = System.currentTimeMillis()

        while (System.currentTimeMillis() < deadlineMs) {
            delay(pollIntervalSec * 1000L)
            onPollTick?.invoke(((System.currentTimeMillis() - startMs) / 1000L).toInt())

            val form = FormBody.Builder()
                .add("client_id", clientId)
                .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
                .add("device_code", deviceCode.deviceCode)
                .build()

            val request = Request.Builder()
                .url(MSA_TOKEN_URL)
                .post(form)
                .header("Accept", "application/json")
                .build()

            httpClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val msaToken = json.decodeFromString<MicrosoftTokenResponse>(rawBody)
                    return@withContext completeMinecraftAuthChain(msaToken)
                }

                val oauthError = runCatching {
                    json.decodeFromString<OAuthErrorResponse>(rawBody)
                }.getOrNull()

                when (oauthError?.error) {
                    "authorization_pending" -> return@use
                    "slow_down" -> {
                        pollIntervalSec += 5
                        return@use
                    }
                    "expired_token" -> throw AuthException.DeviceCodeExpired(
                        oauthError.errorDescription ?: "Device code expired before sign-in completed."
                    )
                    "access_denied" -> throw AuthException.UserCancelled(
                        oauthError.errorDescription ?: "Sign-in was declined by the user."
                    )
                    else -> throw AuthException.MicrosoftOAuthFailure(
                        httpCode = response.code,
                        errorCode = oauthError?.error,
                        message = oauthError?.errorDescription ?: "Microsoft token polling failed (HTTP ${response.code})."
                    )
                }
            }
        }

        throw AuthException.DeviceCodeExpired("Device code timed out before sign-in completed.")
    }

    // -------------------------------------------------------------------------
    // Token Refresh
    // -------------------------------------------------------------------------

    /**
     * Checks whether the Minecraft access token is expired or within the safety skew window.
     */
    fun isSessionExpired(session: MinecraftSession, nowEpochMs: Long = System.currentTimeMillis()): Boolean {
        return nowEpochMs >= (session.minecraftExpiresAtEpochMs - TOKEN_EXPIRY_SKEW_MS)
    }

    /**
     * Refreshes an existing [MinecraftSession] using its Microsoft refresh token and re-acquires
     * fresh Xbox Live, XSTS, and Minecraft Services tokens plus updated profile metadata.
     */
    suspend fun refreshSession(session: MinecraftSession): MinecraftSession = withContext(Dispatchers.IO) {
        if (session.microsoftRefreshToken.isBlank()) {
            throw AuthException.RefreshTokenMissing("Session does not contain a Microsoft refresh token.")
        }

        val form = FormBody.Builder()
            .add("client_id", clientId)
            .add("grant_type", "refresh_token")
            .add("refresh_token", session.microsoftRefreshToken)
            .add("scope", OAUTH_SCOPE)
            .build()

        val refreshedMsa = executeTokenRequest(form)
        // Preserve previous refresh token if Microsoft does not rotate it in the response.
        val mergedMsa = if (refreshedMsa.refreshToken.isNullOrBlank()) {
            refreshedMsa.copy(refreshToken = session.microsoftRefreshToken)
        } else {
            refreshedMsa
        }
        completeMinecraftAuthChain(mergedMsa)
    }

    // -------------------------------------------------------------------------
    // Core Auth Pipeline: MSA -> Xbox Live -> XSTS -> Minecraft Services
    // -------------------------------------------------------------------------

    private suspend fun completeMinecraftAuthChain(msaToken: MicrosoftTokenResponse): MinecraftSession {
        val nowMs = System.currentTimeMillis()
        val xbl = authenticateXboxLive(msaToken.accessToken)
        val xsts = authorizeXsts(xbl.token)
        val mcAuth = loginMinecraftWithXbox(userHash = xsts.userHash, xstsToken = xsts.token)
        val ownsGame = verifyMinecraftEntitlement(mcAuth.accessToken)
        if (!ownsGame) {
            throw AuthException.GameNotOwned(
                "This Microsoft account does not own Minecraft: Java Edition."
            )
        }
        val profile = fetchMinecraftProfile(mcAuth.accessToken)

        return MinecraftSession(
            profile = profile,
            minecraftAccessToken = mcAuth.accessToken,
            minecraftExpiresAtEpochMs = nowMs + (mcAuth.expiresInSeconds * 1000L),
            microsoftAccessToken = msaToken.accessToken,
            microsoftRefreshToken = msaToken.refreshToken.orEmpty(),
            microsoftExpiresAtEpochMs = nowMs + (msaToken.expiresInSeconds * 1000L),
            xboxUserHash = xsts.userHash
        )
    }

    private fun authenticateXboxLive(msaAccessToken: String): XboxTokenResult {
        val payload = buildJsonObject {
            put(
                "Properties",
                buildJsonObject {
                    put("AuthMethod", JsonPrimitive("RPS"))
                    put("SiteName", JsonPrimitive("user.auth.xboxlive.com"))
                    put("RpsTicket", JsonPrimitive("d=$msaAccessToken"))
                }
            )
            put("RelyingParty", JsonPrimitive("http://auth.xboxlive.com"))
            put("TokenType", JsonPrimitive("JWT"))
        }

        val request = Request.Builder()
            .url(XBOX_LIVE_AUTH_URL)
            .post(json.encodeToString(payload).toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .build()

        val body = executeForBody(request, "Xbox Live authentication")
        return parseXboxTokenResult(body, stage = "Xbox Live")
    }

    private fun authorizeXsts(xblToken: String): XboxTokenResult {
        val payload = buildJsonObject {
            put(
                "Properties",
                buildJsonObject {
                    put("SandboxId", JsonPrimitive("RETAIL"))
                    put("UserTokens", buildJsonArray { add(JsonPrimitive(xblToken)) })
                }
            )
            put("RelyingParty", JsonPrimitive("rp://api.minecraftservices.com/"))
            put("TokenType", JsonPrimitive("JWT"))
        }

        val request = Request.Builder()
            .url(XSTS_AUTH_URL)
            .post(json.encodeToString(payload).toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .build()

        httpClient.newCall(request).execute().use { response ->
            val rawBody = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val xErr = runCatching {
                    json.parseToJsonElement(rawBody).jsonObject["XErr"]?.jsonPrimitive?.content?.toLongOrNull()
                }.getOrNull()
                throw mapXstsError(xErr, response.code)
            }
            return parseXboxTokenResult(rawBody, stage = "XSTS")
        }
    }

    private fun loginMinecraftWithXbox(userHash: String, xstsToken: String): MinecraftAuthResponse {
        val payload = buildJsonObject {
            put("identityToken", JsonPrimitive("XBL3.0 x=$userHash;$xstsToken"))
        }

        val request = Request.Builder()
            .url(MC_LOGIN_WITH_XBOX_URL)
            .post(json.encodeToString(payload).toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .build()

        val body = executeForBody(request, "Minecraft Services Xbox login")
        return json.decodeFromString<MinecraftAuthResponse>(body)
    }

    /**
     * Checks official Minecraft Store entitlements to confirm the account holds a valid license.
     */
    suspend fun verifyMinecraftEntitlement(minecraftAccessToken: String): Boolean = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(MC_ENTITLEMENTS_URL)
            .get()
            .header("Authorization", "Bearer $minecraftAccessToken")
            .header("Accept", "application/json")
            .build()

        val body = executeForBody(request, "Minecraft entitlements check")
        val entitlements = json.decodeFromString<MinecraftEntitlementsResponse>(body)
        entitlements.items.any { item ->
            item.name == "product_minecraft" || item.name == "game_minecraft"
        }
    }

    /**
     * Fetches the authenticated player's UUID, username, skins, and capes from Minecraft Services.
     */
    suspend fun fetchMinecraftProfile(minecraftAccessToken: String): MinecraftProfile = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(MC_PROFILE_URL)
            .get()
            .header("Authorization", "Bearer $minecraftAccessToken")
            .header("Accept", "application/json")
            .build()

        httpClient.newCall(request).execute().use { response ->
            val rawBody = response.body?.string().orEmpty()
            if (response.code == 404) {
                throw AuthException.GameNotOwned(
                    "No Minecraft: Java Edition profile exists for this Microsoft account."
                )
            }
            if (!response.isSuccessful) {
                throw AuthException.HttpFailure(
                    stage = "Minecraft profile retrieval",
                    httpCode = response.code,
                    message = "Failed to retrieve Minecraft profile (HTTP ${response.code})."
                )
            }
            json.decodeFromString<MinecraftProfile>(rawBody)
        }
    }

    // -------------------------------------------------------------------------
    // Internal Helpers
    // -------------------------------------------------------------------------

    private fun executeTokenRequest(formBody: FormBody): MicrosoftTokenResponse {
        val request = Request.Builder()
            .url(MSA_TOKEN_URL)
            .post(formBody)
            .header("Accept", "application/json")
            .build()

        httpClient.newCall(request).execute().use { response ->
            val rawBody = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val err = runCatching { json.decodeFromString<OAuthErrorResponse>(rawBody) }.getOrNull()
                throw AuthException.MicrosoftOAuthFailure(
                    httpCode = response.code,
                    errorCode = err?.error,
                    message = err?.errorDescription ?: "Microsoft OAuth token request failed (HTTP ${response.code})."
                )
            }
            return json.decodeFromString<MicrosoftTokenResponse>(rawBody)
        }
    }

    private fun executeForBody(request: Request, stage: String): String {
        return try {
            httpClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw AuthException.HttpFailure(
                        stage = stage,
                        httpCode = response.code,
                        message = "$stage failed with HTTP ${response.code}."
                    )
                }
                rawBody
            }
        } catch (e: IOException) {
            throw AuthException.NetworkFailure("$stage network error: ${e.message}", e)
        }
    }

    private fun parseXboxTokenResult(rawJson: String, stage: String): XboxTokenResult {
        val root: JsonObject = json.parseToJsonElement(rawJson).jsonObject
        val token = root["Token"]?.jsonPrimitive?.content
            ?: throw AuthException.MalformedResponse("$stage response missing Token field.")
        val xuiArray = root["DisplayClaims"]?.jsonObject?.get("xui")?.jsonArray
        val uhs = xuiArray?.firstOrNull()?.jsonObject?.get("uhs")?.jsonPrimitive?.content
            ?: throw AuthException.MalformedResponse("$stage response missing DisplayClaims.xui[0].uhs.")
        return XboxTokenResult(token = token, userHash = uhs)
    }

    private fun mapXstsError(xErr: Long?, httpCode: Int): AuthException {
        return when (xErr) {
            2148916233L -> AuthException.XstsFailure(
                xErr = xErr,
                message = "This Microsoft account does not have an Xbox profile. Create one at xbox.com first."
            )
            2148916235L -> AuthException.XstsFailure(
                xErr = xErr,
                message = "Xbox Live is not available in this account's country or region."
            )
            2148916236L, 2148916237L -> AuthException.XstsFailure(
                xErr = xErr,
                message = "Account requires adult age verification on Xbox Live."
            )
            2148916238L -> AuthException.XstsFailure(
                xErr = xErr,
                message = "Child account must be added to a Microsoft Family group before signing in."
            )
            else -> AuthException.XstsFailure(
                xErr = xErr,
                message = "XSTS authorization failed (HTTP $httpCode, XErr=$xErr)."
            )
        }
    }
}

data class PkceChallenge(
    val codeVerifier: String,
    val codeChallenge: String,
    val state: String
)

@Serializable
data class DeviceCodeResponse(
    @SerialName("device_code") val deviceCode: String,
    @SerialName("user_code") val userCode: String,
    @SerialName("verification_uri") val verificationUri: String,
    @SerialName("expires_in") val expiresInSeconds: Int,
    @SerialName("interval") val intervalSeconds: Int = 5,
    @SerialName("message") val message: String? = null
)

@Serializable
data class MicrosoftTokenResponse(
    @SerialName("token_type") val tokenType: String = "Bearer",
    @SerialName("scope") val scope: String = "",
    @SerialName("expires_in") val expiresInSeconds: Long,
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String? = null
)

@Serializable
private data class OAuthErrorResponse(
    @SerialName("error") val error: String? = null,
    @SerialName("error_description") val errorDescription: String? = null
)

private data class XboxTokenResult(
    val token: String,
    val userHash: String
)

@Serializable
private data class MinecraftAuthResponse(
    @SerialName("username") val username: String? = null,
    @SerialName("access_token") val accessToken: String,
    @SerialName("token_type") val tokenType: String = "Bearer",
    @SerialName("expires_in") val expiresInSeconds: Long
)

@Serializable
private data class MinecraftEntitlementsResponse(
    @SerialName("items") val items: List<EntitlementItem> = emptyList()
)

@Serializable
private data class EntitlementItem(
    @SerialName("name") val name: String,
    @SerialName("signature") val signature: String? = null
)

@Serializable
data class MinecraftProfile(
    @SerialName("id") val uuid: String,
    @SerialName("name") val username: String,
    @SerialName("skins") val skins: List<MinecraftSkin> = emptyList(),
    @SerialName("capes") val capes: List<MinecraftCape> = emptyList()
)

@Serializable
data class MinecraftSkin(
    @SerialName("id") val id: String,
    @SerialName("state") val state: String,
    @SerialName("url") val url: String,
    @SerialName("variant") val variant: String = "CLASSIC"
)

@Serializable
data class MinecraftCape(
    @SerialName("id") val id: String,
    @SerialName("state") val state: String,
    @SerialName("url") val url: String,
    @SerialName("alias") val alias: String = ""
)

@Serializable
data class MinecraftSession(
    val profile: MinecraftProfile,
    val minecraftAccessToken: String,
    val minecraftExpiresAtEpochMs: Long,
    val microsoftAccessToken: String,
    val microsoftRefreshToken: String,
    val microsoftExpiresAtEpochMs: Long,
    val xboxUserHash: String
)

sealed class AuthException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class NetworkFailure(message: String, cause: Throwable? = null) : AuthException(message, cause)
    class HttpFailure(val stage: String, val httpCode: Int, message: String) : AuthException(message)
    class MicrosoftOAuthFailure(val httpCode: Int, val errorCode: String?, message: String) : AuthException(message)
    class XstsFailure(val xErr: Long?, message: String) : AuthException(message)
    class DeviceCodeExpired(message: String) : AuthException(message)
    class UserCancelled(message: String) : AuthException(message)
    class RefreshTokenMissing(message: String) : AuthException(message)
    class GameNotOwned(message: String) : AuthException(message)
    class MalformedResponse(message: String) : AuthException(message)
}
