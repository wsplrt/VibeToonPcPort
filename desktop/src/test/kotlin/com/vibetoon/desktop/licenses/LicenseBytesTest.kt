package com.vibetoon.desktop.licenses

import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Pinned upstream texts must not change due to Windows checkout conversion. */
class LicenseBytesTest {
    @Test fun licenseAndNoticeBytesRemainPinned() {
        val expected = mapOf(
            "chromium/LICENSE" to "368cca1106be99d39ecd32a38d8305585d802a475effb66380b91ffc9bcf709b",
            "chromium-zlib/LICENSE" to "e1cfcc55c325b3f78cf55df9664abaa066e2271dffe8213347d9fccdfbac8f2c",
            "angle-xxhash/LICENSE" to "86ec6953794503942b70fcd4f35b565d44f63f703b7037ce44dad965c4aaae91",
            "apache-2.0/LICENSE" to "c71d239df91726fc519c6eb72d318ec65820627232b2f796219e87dcf35d0ab4",
            "jcodec/LICENSE" to "6efafe168148923d10c15f222c737e4b64afede7414dd2372b48471fb1f37274",
            "jsr305/LICENSE" to "f1aaf45844a32fefb9cf7eca8088bc4fe8ee3c4518ec944c89627ef4881d073b",
            "commons-codec/NOTICE.txt" to "fc5bececcc4708ba23267644c1dbca212cfb015f21713f8080f99e441592d2e2",
            "commons-compress/NOTICE.txt" to "28a309fd415da6e802ecf85061a451f7ac4353f3610f2982f7af29e9d1529289",
            "commons-io/NOTICE.txt" to "67c72e54966f6545bd78b068b6f8ab1cabb5dd040d8a299e5ce00401ebdd030c",
            "commons-lang/NOTICE.txt" to "2254574ad82687764e97a182763118379a948d6d6408cce25f0ba716a7b9ac08",
        )
        for ((path, hash) in expected) {
            val bytes = checkNotNull(javaClass.getResourceAsStream("/licenses/$path")) { "Missing $path" }.use { it.readBytes() }
            val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
            assertEquals(hash, actual, path)
        }
    }
}
