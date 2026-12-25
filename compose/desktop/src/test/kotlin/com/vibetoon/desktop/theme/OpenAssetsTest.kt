package com.vibetoon.desktop.theme

import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The assets must remain the bytes taken from the pinned upstream revisions. */
class OpenAssetsTest {
    @Test fun vendoredIconsAndSchemeMatchPinnedSha256() {
        val expected = mapOf(
            "catppuccin/CatppuccinFrappeBlue.colors" to "f0f0bf5e0d685006c7be45c7b068c9a82ea1c372b67876e8a68baddbd5369186",
            "catppuccin/LICENSE" to "814096d2c34cc216c624738a49356f32b7237733b4f7edb0685f4e50ef5074ba",
            "tabler/LICENSE" to "b740a1d46122672da62833e97f7e7c8a13fa85cbc7445b584b297cc00dde93db",
            "tabler/arrow-back-up.svg" to "42a20a833068ac155cc2e3a4176a9e80a918cc62c8bf48d3f826a2c47bde739d",
            "tabler/arrow-forward-up.svg" to "fd66d62f72c9c638108fbb97738d9ca1f969b4cf2cb54ece6f79b44d586409ad",
            "tabler/brush.svg" to "3067f83bfe52f9e09b631b0ef414b4c7c072cab6dd8bb5f4aed167de5d37ab97",
            "tabler/device-floppy.svg" to "332fb64778e96e0de3ef6a4262baa8bf2c1983d478bb14d284c4a2450f9e0130",
            "tabler/eraser.svg" to "8bc50a8fa57161602f922f08ba7e24833155c3e531fcda56836df646b23d76ee",
            "tabler/eye-off.svg" to "7fd56939026b76c23b64597bab2ad0b6aab824eef4e0edd772626126b8b20433",
            "tabler/eye.svg" to "45bdbd35bb18e9997a86dad8db6eb90931d1d53884484baf2c65e34d6f6e4f93",
            "tabler/player-pause.svg" to "d9be9ab25e52cdcae17def18d41edc0855fa44caa8492cde2b5b8cd085e8c5a6",
            "tabler/player-play.svg" to "e2bff69284f1dc77224c47c03798017206a29d4ef665549db724b0a4534d8e5c",
            "tabler/stack-2.svg" to "fbe45033ef093505d88dd56cc421290aebc51a5e9dd6c49b68bda588f4d952d9",
        )
        for ((path, hash) in expected) {
            val data = checkNotNull(javaClass.getResourceAsStream("/assets/$path")) { "Missing $path" }.use { it.readBytes() }
            val actual = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it.toInt() and 255) }
            assertEquals(hash, actual, path)
            if (path.endsWith(".svg")) assertTrue(data.toString(Charsets.UTF_8).contains("<svg"), path)
        }
    }
}
