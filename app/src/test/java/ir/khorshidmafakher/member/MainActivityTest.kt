package ir.khorshidmafakher.member

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class MainActivityTest {
    @Test
    fun mergeNoticesDeduplicatesByIdAndPrefersSecondarySource() {
        val primary = JSONArray()
            .put(JSONObject().put("id", "notice-1").put("title", "نسخه قدیمی"))
            .put(JSONObject().put("id", "notice-2").put("title", "اطلاعیه دوم"))
        val secondary = JSONArray()
            .put(JSONObject().put("id", "notice-1").put("title", "نسخه جدید"))
            .put(JSONObject().put("id", "notice-3").put("title", "اطلاعیه سوم"))

        val merged = mergeNotices(primary, secondary)

        assertEquals(3, merged.length())
        assertEquals("نسخه جدید", merged.getJSONObject(0).getString("title"))
        assertEquals("اطلاعیه دوم", merged.getJSONObject(1).getString("title"))
        assertEquals("اطلاعیه سوم", merged.getJSONObject(2).getString("title"))
    }

    @Test
    fun mergeNoticesUsesFallbackIdentityWhenIdIsMissing() {
        val primary = JSONArray().put(
            JSONObject().put("title", "اطلاعیه").put("createdAt", "2026-11-01")
        )
        val secondary = JSONArray().put(
            JSONObject().put("title", "اطلاعیه").put("createdAt", "2026-11-01").put("body", "به‌روزرسانی")
        )

        val merged = mergeNotices(primary, secondary)

        assertEquals(1, merged.length())
        assertNotNull(merged.getJSONObject(0).optString("body"))
        assertEquals("به‌روزرسانی", merged.getJSONObject(0).getString("body"))
    }
    @Test
    fun extractNoticesReadsPublicWebsiteContentAndPublicationDate() {
        val payload = JSONObject()
            .put("ok", true)
            .put("notices", JSONArray().put(
                JSONObject()
                    .put("id", "site-1")
                    .put("title", "اطلاعیه مهم")
                    .put("content", JSONArray().put("بخش اول").put("بخش دوم"))
                    .put("isoDate", "2026-11-29T10:00:00Z")
            ))

        val notices = extractNotices(payload)

        assertEquals(1, notices.length())
        assertEquals("اطلاعیه مهم", notices.getJSONObject(0).getString("title"))
        assertEquals("بخش اول\n\nبخش دوم", notices.getJSONObject(0).getString("body"))
        assertEquals("2026-11-29T10:00:00Z", notices.getJSONObject(0).getString("publishedAt"))
    }

    @Test
    fun messageConversationNotificationsAreNotShownAsGeneralAnnouncements() {
        assertEquals(true, isMessageNotification(JSONObject().put("category", "CONVERSATION_REPLY")))
        assertEquals(true, isMessageNotification(JSONObject().put("category", "PORTAL_MESSAGE")))
        assertEquals(false, isMessageNotification(JSONObject().put("category", "MEMBERSHIP")))
    }

}
