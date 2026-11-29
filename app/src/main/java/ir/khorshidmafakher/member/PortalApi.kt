package ir.khorshidmafakher.member

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.ByteArrayOutputStream
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private class SessionCookieVault(context: Context) {
    private val prefs = context.getSharedPreferences("portal_session_vault", Context.MODE_PRIVATE)
    private val alias = "khorshid_portal_session_aes"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build())
        return generator.generateKey()
    }

    fun save(value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val packed = cipher.iv + encrypted
        prefs.edit().putString("cookie", Base64.encodeToString(packed, Base64.NO_WRAP)).apply()
    }

    fun read(): String? {
        val encoded = prefs.getString("cookie", null) ?: return null
        return try {
            val packed = Base64.decode(encoded, Base64.NO_WRAP)
            require(packed.size > 12)
            val iv = packed.copyOfRange(0, 12)
            val ciphertext = packed.copyOfRange(12, packed.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (_: Exception) {
            clear()
            null
        }
    }

    fun clear() { prefs.edit().remove("cookie").apply() }
}

class PortalApi(context: Context) {
    private val vaultContext = context.applicationContext
    private val base = "https://portal.khorshid-mafakher.ir"
    private val vault = SessionCookieVault(context.applicationContext)
    private val cookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            cookies.firstOrNull { it.name == "khorshid_session" }?.let { vault.save(it.toString()) }
        }
        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            // The authenticated portal session must never be sent to the public website host.
            if (url.host != "portal.khorshid-mafakher.ir") return emptyList()
            val raw = vault.read() ?: return emptyList()
            val cookie = runCatching { Cookie.parse(url, raw) }.getOrNull() ?: return emptyList()
            if (cookie.expiresAt <= System.currentTimeMillis()) {
                vault.clear()
                return emptyList()
            }
            return listOf(cookie)
        }
    }
    private val client = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(35, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder()
                .header("Accept", "application/json")
                .header("Origin", base)
                .header("X-Requested-With", "XMLHttpRequest")
                .build())
        }.build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private suspend fun execute(request: Request): JSONObject = withContext(Dispatchers.IO) {
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            val payload = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
            if (!response.isSuccessful || payload.optBoolean("ok") == false) {
                val code = payload.optString("error").ifBlank { "HTTP_${response.code}" }
                throw PortalException(response.code, code, friendlyError(code))
            }
            payload
        }
    }

    suspend fun login(username: String, password: String) {
        val body = JSONObject().put("username", username.trim()).put("password", password)
        execute(Request.Builder().url("$base/api/auth/login")
            .post(body.toString().toRequestBody(jsonType)).build())
        if (!checkSession()) throw PortalException(401, "SESSION_INVALID", "نشست ورود تأیید نشد.")
    }

    suspend fun checkSession(): Boolean = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("$base/api/auth/session").get().build()
        runCatching {
            client.newCall(request).execute().use {
                if (!it.isSuccessful) return@use false
                JSONObject(it.body?.string().orEmpty()).optBoolean("authenticated")
            }
        }.getOrDefault(false)
    }

    suspend fun accountDisplayName(): JSONObject =
        execute(Request.Builder().url("$base/api/account/display-name").get().build())

    suspend fun updateDisplayName(displayName: String): JSONObject = execute(
        Request.Builder().url("$base/api/account/display-name")
            .patch(JSONObject().put("displayName", displayName.trim()).toString().toRequestBody(jsonType))
            .build()
    )

    suspend fun changePassword(currentPassword: String, newPassword: String, confirmPassword: String) {
        execute(Request.Builder().url("$base/api/auth/change-password")
            .post(JSONObject().put("currentPassword", currentPassword)
                .put("newPassword", newPassword).put("confirmPassword", confirmPassword)
                .toString().toRequestBody(jsonType)).build())
        vault.clear()
    }

    suspend fun startMembershipPayment(invoiceId: String): JSONObject = post(
        "$base/api/membership-dues/$invoiceId/start", JSONObject()
    )

    suspend fun dashboard() = execute(Request.Builder().url("$base/api/workspace/member").get().build())
    suspend fun publicNotices(): JSONArray =
        extractNotices(execute(Request.Builder().url("$base/api/public/notices").get().build()))

    // Fetch the public website feed directly as a fallback if the portal's server-side proxy fails.
    suspend fun publicWebsiteNotices(): JSONArray =
        extractNotices(execute(Request.Builder()
            .url("https://www.khorshid-mafakher.ir/api/public/portal-notices")
            .get().build()))
    suspend fun conversations(folder: String = "inbox"): JSONArray {
        val payload = execute(Request.Builder()
            .url("$base/api/workspace/messages?folder=$folder")
            .get().build())
        return payload.optJSONArray("conversations") ?: JSONArray()
    }

    suspend fun conversationDetail(conversationId: String): JSONObject =
        execute(Request.Builder()
            .url("$base/api/workspace/messages?id=$conversationId")
            .get().build()).optJSONObject("conversation") ?: JSONObject()

    suspend fun conversationAction(action: String, conversationId: String) = post(
        "$base/api/workspace/messages",
        JSONObject().put("action", action).put("conversationId", conversationId)
    )

    suspend fun messageContacts(query: String = ""): JSONArray =
        execute(Request.Builder()
            .url("$base/api/workspace/messages?contacts=1&q=${Uri.encode(query.trim())}")
            .get().build()).optJSONArray("contacts") ?: JSONArray()

    suspend fun createConversation(recipientType: String, recipientId: String, subject: String, body: String) = post(
        "$base/api/workspace/messages",
        JSONObject().put("action", "CREATE")
            .put("recipientType", recipientType)
            .put("recipientId", recipientId)
            .put("subject", subject.trim())
            .put("body", body.trim())
    )

    suspend fun createDepartmentConversation(recipientRole: String, subject: String, body: String) =
        createConversation("DEPARTMENT", recipientRole, subject, body)

    suspend fun replyToConversation(conversationId: String, body: String) = post(
        "$base/api/workspace/messages",
        JSONObject().put("action", "REPLY")
            .put("conversationId", conversationId)
            .put("body", body.trim())
    )
    suspend fun submitMemberContent(title: String, contentType: String, body: String): String {
        val response = post("$base/api/workspace/member", JSONObject()
            .put("action", "CREATE_MEMBER_CONTENT")
            .put("title", title.trim())
            .put("contentType", contentType)
            .put("body", body.trim()))
        val result = response.optJSONObject("result") ?: response
        return result.optString("id").takeIf(String::isNotBlank)
            ?: throw PortalException(500, "CONTENT_ID_MISSING", "پرونده محتوا ایجاد شد اما شناسه آن دریافت نشد.")
    }

    suspend fun resubmitMemberContent(id: String, title: String, contentType: String, body: String) = post(
        "$base/api/workspace/member",
        JSONObject().put("action", "RESUBMIT_MEMBER_CONTENT")
            .put("id", id).put("title", title.trim())
            .put("contentType", contentType).put("body", body.trim())
    )

    suspend fun archiveMemberContent(id: String) = post(
        "$base/api/workspace/member",
        JSONObject().put("action", "ARCHIVE_MEMBER_CONTENT").put("id", id)
    )

    suspend fun requestContentPoints(id: String, reason: String) = post(
        "$base/api/workspace/member",
        JSONObject().put("action", "REQUEST_CONTENT_POINTS")
            .put("id", id).put("reason", reason.trim())
    )

    suspend fun uploadMemberContentFile(submissionId: String, uri: Uri, category: String) = withContext(Dispatchers.IO) {
        val resolver = vaultContext.contentResolver
        val mime = resolver.getType(uri) ?: throw PortalException(422, "FILE_TYPE_UNKNOWN", "نوع فایل انتخاب‌شده قابل تشخیص نیست.")
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: "attachment"
        val maxBytes = 4 * 1024 * 1024
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) throw PortalException(413, "FILE_TOO_LARGE", "حجم هر فایل باید حداکثر ۴ مگابایت باشد.")
                output.write(buffer, 0, read)
            }
            output.toByteArray()
        } ?: throw PortalException(400, "FILE_READ_FAILED", "خواندن فایل انتخاب‌شده ناموفق بود.")
        if (bytes.isEmpty()) throw PortalException(400, "FILE_EMPTY", "فایل انتخاب‌شده خالی است.")
        val multipart = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("contentSubmissionId", submissionId)
            .addFormDataPart("category", category)
            .addFormDataPart("file", name, bytes.toRequestBody(mime.toMediaType()))
            .build()
        execute(Request.Builder().url("$base/api/member/files").post(multipart).build())
    }

    suspend fun projects(): JSONArray =
        execute(Request.Builder().url("$base/api/projects").get().build()).optJSONArray("projects") ?: JSONArray()

    @Deprecated("Use createDepartmentConversation with subject")
    suspend fun sendMessage(recipientRole: String, body: String) =
        createDepartmentConversation(recipientRole, "پیام عضو", body)

    @Deprecated("Use replyToConversation")
    suspend fun reply(conversationId: String, body: String) =
        replyToConversation(conversationId, body)

    suspend fun requestClubMembership(clubId: String) = post(
        "$base/api/workspace/member",
        JSONObject().put("action", "REQUEST_CLUB_MEMBERSHIP").put("clubId", clubId)
    )

    suspend fun cancelClubMembership(clubId: String) = post(
        "$base/api/workspace/member",
        JSONObject().put("action", "CANCEL_CLUB_MEMBERSHIP").put("clubId", clubId)
    )

    suspend fun registerProgram(programId: String) = post(
        "$base/api/workspace/member",
        JSONObject().put("action", "REGISTER_PROGRAM").put("programId", programId)
    )

    suspend fun cancelProgramRegistration(programId: String) = post(
        "$base/api/workspace/member",
        JSONObject().put("action", "CANCEL_PROGRAM_REGISTRATION").put("programId", programId)
    )

    suspend fun expressProgramInterest(programId: String, note: String = "") = post(
        "$base/api/member/growth",
        JSONObject().put("action", "EXPRESS_PROGRAM_INTEREST").put("programId", programId).put("note", note)
    )

    suspend fun withdrawProgramInterest(programId: String) = post(
        "$base/api/member/growth",
        JSONObject().put("action", "WITHDRAW_PROGRAM_INTEREST").put("programId", programId)
    )

    suspend fun memberGrowth(): JSONObject = execute(
        Request.Builder().url("$base/api/member/growth").get().build()
    )

    suspend fun requestMembershipUpgrade(requestedType: String, message: String) = post(
        "$base/api/workspace/member",
        JSONObject().put("action", "REQUEST_MEMBERSHIP_UPGRADE")
            .put("requestedType", requestedType).put("message", message.trim())
    )

    suspend fun requestMembershipExit() = post(
        "$base/api/workspace/member",
        JSONObject().put("action", "REQUEST_MEMBERSHIP_EXIT")
    )

    suspend fun markNotificationRead(id: String) = post(
        "$base/api/workspace/member",
        JSONObject().put("action", "MARK_NOTIFICATION_READ").put("id", id)
    )

    suspend fun submitProposal(
        title: String, objective: String, description: String, impact: String,
        audience: String, location: String, timeline: String, budget: String
    ) = post("$base/api/projects", JSONObject()
        .put("action", "SUBMIT_PROPOSAL")
        .put("title", title).put("objective", objective)
        .put("description", description).put("impact", impact)
        .put("audience", audience).put("location", location)
        .put("timeline", timeline).put("budget", budget)
    )

    private suspend fun post(url: String, payload: JSONObject) =
        execute(Request.Builder().url(url).post(payload.toString().toRequestBody(jsonType)).build())

    suspend fun logout() {
        try {
            val body = "{}".toRequestBody(jsonType)
            client.newCall(Request.Builder().url("$base/api/auth/logout").post(body).build())
                .execute().close()
        } finally {
            vault.clear()
        }
    }

    private fun friendlyError(code: String): String = when (code) {
        "UNAUTHENTICATED", "SESSION_INVALID" -> "نشست شما پایان یافته است. دوباره وارد شوید."
        "FORBIDDEN" -> "دسترسی به این بخش مجاز نیست."
        "RECIPIENT_UNAVAILABLE" -> "در حال حاضر مسئول این واحد در سامانه فعال نیست."
        "CONVERSATION_CLOSED" -> "این مکاتبه بسته شده و امکان پاسخ ندارد."
        "ALREADY_A_MEMBER" -> "عضویت شما در این باشگاه قبلاً ثبت شده است."
        "MEMBERSHIP_TYPE_ALREADY_ACTIVE" -> "نوع عضویت انتخاب‌شده از قبل برای شما فعال است."
        "UPGRADE_REQUEST_ALREADY_SUBMITTED" -> "در ۳۰ روز گذشته درخواست مشابهی ثبت کرده‌اید."
        "POINTS_REQUEST_ALREADY_PENDING" -> "درخواست بررسی امتیاز این محتوا قبلاً ثبت شده است."
        "POINTS_ALREADY_AWARDED" -> "برای این محتوا قبلاً امتیاز ثبت شده است."
        "APPROVED_CONTENT_NOT_FOUND" -> "محتوای تأییدشده برای این درخواست پیدا نشد."
        "ACTIVE_CLUB_NOT_FOUND" -> "این باشگاه دیگر فعال نیست یا در دسترس قرار ندارد."
        "EXIT_REQUEST_ALREADY_SUBMITTED" -> "در ۳۰ روز گذشته درخواست خروج ثبت کرده‌اید؛ درخواست تکراری پذیرفته نمی‌شود."
        "MEMBERS_DEPUTY_UNAVAILABLE" -> "در حال حاضر معاونت اعضا برای دریافت درخواست در دسترس نیست."
        "PROGRAM_NOT_AVAILABLE" -> "این برنامه دیگر منتشرشده یا قابل ثبت‌نام نیست."
        "ALREADY_REGISTERED" -> "ثبت‌نام شما قبلاً انجام شده است."
        "REGISTRATION_NOT_FOUND" -> "ثبت‌نام فعالی برای لغو پیدا نشد."
        "EXTERNAL_REGISTRATION_REQUIRED" -> "ثبت‌نام این برنامه باید از طریق پیوند برگزارکننده انجام شود."
        "NOT_A_MEMBER" -> "عضویت فعال شما در این باشگاه پیدا نشد."
        "MEMBER_ONLY" -> "این قابلیت فقط برای حساب عضو فعال در دسترس است."
        "ACCOUNT_INACTIVE" -> "حساب کاربری شما غیرفعال است."
        "MEMBER_NOT_FOUND" -> "پرونده عضویت فعال شما در سامانه پیدا نشد."
        "VALIDATION_FAILED", "INVALID_REQUEST" -> "اطلاعات واردشده معتبر نیست."
        "PROJECTS_UNAVAILABLE", "WORKSPACE_UNAVAILABLE" -> "سامانه موقتاً پاسخ‌گو نیست. کمی بعد تلاش کنید."
        else -> "ارتباط با پورتال ناموفق بود. کد خطا: $code"
    }
}

class PortalException(val status: Int, val code: String, message: String) : IOException(message)


internal fun extractNotices(payload: JSONObject): JSONArray {
    val data = payload.optJSONObject("data") ?: payload
    val source = data.optJSONArray("notices")
        ?: data.optJSONArray("announcements")
        ?: data.optJSONArray("items")
        ?: data.optJSONArray("results")
        ?: JSONArray()
    val normalized = JSONArray()
    for (index in 0 until source.length()) {
        val item = source.optJSONObject(index) ?: continue
        val title = item.optString("title").ifBlank { item.optString("headline") }.trim()
        val contentValue = item.opt("content")
        val content = when (contentValue) {
            is JSONArray -> (0 until contentValue.length()).mapNotNull { contentValue.optString(it).takeIf(String::isNotBlank) }.joinToString("\n\n")
            is JSONObject -> contentValue.optString("text").ifBlank { contentValue.toString() }
            else -> contentValue?.toString().orEmpty()
        }
        val body = item.optString("body")
            .ifBlank { content }
            .ifBlank { item.optString("excerpt") }
            .ifBlank { item.optString("description") }
            .ifBlank { item.optString("message") }
        val publishedAt = item.optString("publishAt")
            .ifBlank { item.optString("publishedAt") }
            .ifBlank { item.optString("isoDate") }
        val createdAt = item.optString("createdAt")
        val id = item.optString("id").ifBlank { "$title|$publishedAt|$createdAt" }
        if (title.isNotBlank() || body.isNotBlank()) {
            normalized.put(JSONObject()
                .put("id", id)
                .put("title", title.ifBlank { "اطلاعیه" })
                .put("body", body)
                .put("publishAt", publishedAt)
                .put("publishedAt", publishedAt)
                .put("createdAt", createdAt)
                .put("image", item.optString("image"))
                .put("desktopImage", item.optString("desktopImage"))
                .put("mobileImage", item.optString("mobileImage"))
                .put("imageAlt", item.optString("imageAlt").ifBlank { title })
                .put("href", item.optString("href"))
                .put("mediaItems", item.optJSONArray("mediaItems") ?: JSONArray()))
        }
    }
    return normalized
}
