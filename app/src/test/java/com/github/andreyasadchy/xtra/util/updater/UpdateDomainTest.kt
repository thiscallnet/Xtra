package com.github.andreyasadchy.xtra.util.updater

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateDomainTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun semanticVersionAndBuildOrderingDoNotDowngrade() {
        val newer = parse("v2.58.5-build.125")
        val same = parse("v2.58.5-build.125")
        val older = parse("v2.58.5-build.125")

        assertEquals(UpdateDecision.Available, UpdatePolicy.decide("2.58.5", 124, newer, null, automatic = true))
        assertEquals(UpdateDecision.Current, UpdatePolicy.decide("2.58.5", 125, same, null, automatic = true))
        assertEquals(UpdateDecision.Current, UpdatePolicy.decide("2.58.5", 126, older, null, automatic = true))
        assertEquals(
            UpdateDecision.Available,
            UpdatePolicy.decide("2.58.4", 999, parse("v2.58.5-build.1"), null, automatic = true),
        )
    }

    @Test
    fun artifactSha256FollowsTheSelectedAbiInsteadOfUniversalSha256() {
        val universal = "a".repeat(64)
        val digests = mapOf(
            "app-arm64-v8a-release.apk" to "b".repeat(64),
            "app-armeabi-v7a-release.apk" to "c".repeat(64),
            "app-x86-release.apk" to "d".repeat(64),
            "app-x86_64-release.apk" to "e".repeat(64),
        )
        val release = parseWithMetadata(universal, digests.toList())

        digests.forEach { (name, digest) ->
            val asset = release.assets.single { it.name == name }
            assertEquals(digest, release.expectedSha256For(asset))
            assertTrue(release.expectedSha256For(asset) != release.expectedSha256)
        }
        assertEquals(universal, release.expectedSha256For(release.assets.single { it.name == "app-release.apk" }))
    }

    @Test
    fun malformedOrDuplicateArtifactSha256MetadataIsRejected() {
        val malformed = parseMetadata("a".repeat(64), listOf("app-x86-release.apk" to "a".repeat(63)))
        val duplicate = parseMetadata(
            "a".repeat(64),
            listOf(
                "app-x86-release.apk" to "b".repeat(64),
                "app-x86-release.apk" to "c".repeat(64),
            ),
        )

        assertEquals(ReleaseParseResult.Failure(UpdateError.InvalidResponse), malformed)
        assertEquals(ReleaseParseResult.Failure(UpdateError.InvalidResponse), duplicate)
    }

    @Test
    fun fallsBackToUniversalWhenNoAbiAssetMatches() {
        val release = parse("v2.58.5-build.125", assets = listOf("app-x86-release.apk", "app-release.apk"))

        assertEquals("app-release.apk", UpdatePolicy.selectAsset(release, listOf("arm64-v8a")).getOrThrow().name)
    }

    @Test
    fun noRecognizedAbiOrUniversalFailsExplicitly() {
        val release = parse("v2.58.5-build.125", assets = listOf("notes.txt"))

        assertEquals(
            UpdateError.MissingApk,
            (UpdatePolicy.selectAsset(release, listOf("riscv64")).exceptionOrNull() as? UpdateException)?.error,
        )
    }

    @Test
    fun installCallbacksRequireTheCurrentReleaseAndSession() {
        assertTrue(UpdatePolicy.installCallbackMatches("v2.58.5-build.125", 17, "v2.58.5-build.125", 17))
        assertFalse(UpdatePolicy.installCallbackMatches("v2.58.5-build.125", 17, "v2.58.4-build.124", 17))
        assertFalse(UpdatePolicy.installCallbackMatches("v2.58.5-build.125", 17, "v2.58.5-build.125", 16))
    }

    @Test
    fun remoteBuildNumberIsIndependentFromAndroidVersionCode() {
        val release = parse("v2.58.5-build.132")

        assertEquals(132L, release.buildNumber)
        assertEquals("2.58.5 (build 132)", release.displayVersion)
        assertEquals("2.58.5 (build 132)", UpdateVersionDisplay.installed("2.58.5", 132L))
        assertEquals(132L, UpdateVersionDisplay.installedBuildNumber(132L))
        assertTrue(UpdatePolicy.isNewer("2.58.5", 132L, parse("v2.59.0-build.1")))
        assertTrue(UpdatePolicy.isNewer("2.58.5", 132L, parse("v2.58.5-build.133")))
        assertTrue(UpdatePolicy.isCompatibleArchive("com.github.andreyasadchy.xtra", 10000L, "com.github.andreyasadchy.xtra", 10000L))
        assertFalse(UpdatePolicy.isCompatibleArchive("com.github.andreyasadchy.xtra", 9999L, "com.github.andreyasadchy.xtra", 10000L))
        assertNull(UpdateVersionDisplay.installedBuildNumber(0L))
        // Compatibility boundaries can advance independently of the release build number.
        assertTrue(UpdatePolicy.isCompatibleArchive("com.github.andreyasadchy.xtra", 1001L, "com.github.andreyasadchy.xtra", 253L))
        assertFalse(UpdatePolicy.isCompatibleArchive("com.other.app", 1001L, "com.github.andreyasadchy.xtra", 253L))
        assertTrue(
            UpdatePolicy.isCompatibleArchive(
                archivePackageName = "com.github.andreyasadchy.xtra",
                archiveVersionName = "2.59.0",
                archiveVersionCode = 1001L,
                installedPackageName = "com.github.andreyasadchy.xtra",
                installedVersionCode = 253L,
                releaseVersionName = "2.59.0",
                expectedVersionCode = 1001L,
            ),
        )
        assertFalse(
            UpdatePolicy.isCompatibleArchive(
                archivePackageName = "com.github.andreyasadchy.xtra",
                archiveVersionName = "2.58.5",
                archiveVersionCode = 1001L,
                installedPackageName = "com.github.andreyasadchy.xtra",
                installedVersionCode = 253L,
                releaseVersionName = "2.59.0",
                expectedVersionCode = 1002L,
            ),
        )
    }

    @Test
    fun pendingInstallerRecoveryDistinguishesCommittedPreparedAndTerminalSessions() {
        val committed = UpdateInstallSessionSnapshot(committed = true, sealed = true, terminal = false)
        val prepared = UpdateInstallSessionSnapshot(committed = false, sealed = false, terminal = false)
        val uncertain = UpdateInstallSessionSnapshot(
            committed = false,
            sealed = false,
            terminal = false,
            commitStateKnown = false,
        )
        val terminal = UpdateInstallSessionSnapshot(committed = true, sealed = true, terminal = true)

        assertEquals(
            UpdateInstallRecoveryState.COMMITTED,
            UpdatePolicy.installRecoveryState(committed, pendingIntentPersisted = false, commitStarted = false),
        )
        assertEquals(
            UpdateInstallRecoveryAction.RESUME,
            UpdatePolicy.installRecoveryAction(committed, pendingIntentPersisted = false, commitStarted = false),
        )
        assertEquals(
            UpdateInstallRecoveryState.AWAITING_USER_ACTION,
            UpdatePolicy.installRecoveryState(committed, pendingIntentPersisted = true, commitStarted = false),
        )
        assertEquals(
            UpdateInstallRecoveryAction.RETRY,
            UpdatePolicy.installRecoveryAction(prepared, pendingIntentPersisted = false, commitStarted = false),
        )
        assertEquals(
            UpdateInstallRecoveryAction.RETRY,
            UpdatePolicy.installRecoveryAction(terminal, pendingIntentPersisted = true, commitStarted = false),
        )
        assertEquals(
            UpdateInstallRecoveryAction.RETRY,
            UpdatePolicy.installRecoveryAction(snapshot = null, pendingIntentPersisted = true, commitStarted = true),
        )
        assertEquals(
            UpdateInstallRecoveryState.COMMIT_UNCERTAIN,
            UpdatePolicy.installRecoveryState(prepared, pendingIntentPersisted = false, commitStarted = true),
        )
        assertEquals(
            UpdateInstallRecoveryAction.RECOMMIT,
            UpdatePolicy.installRecoveryAction(prepared, pendingIntentPersisted = false, commitStarted = true),
        )
        assertEquals(
            UpdateInstallRecoveryState.COMMIT_UNCERTAIN,
            UpdatePolicy.installRecoveryState(uncertain, pendingIntentPersisted = false, commitStarted = true),
        )
        assertEquals(
            UpdateInstallRecoveryAction.RECOMMIT,
            UpdatePolicy.installRecoveryAction(uncertain, pendingIntentPersisted = false, commitStarted = true),
        )
    }

    private fun parse(
        tag: String,
        assets: List<String> = listOf("app-release.apk"),
        body: String = "Fix something",
    ): UpdateRelease {
        val result = ReleaseParser.parse(
            json.parseToJsonElement(response(tag, assets, body)).jsonObject,
            "https://example.test/releases/1",
        )
        assertTrue(result is ReleaseParseResult.Success)
        return (result as ReleaseParseResult.Success).release
    }

    private fun parseWithMetadata(universalSha: String, artifacts: List<Pair<String, String>>): UpdateRelease {
        val result = parseMetadata(universalSha, artifacts)
        assertTrue(result is ReleaseParseResult.Success)
        return (result as ReleaseParseResult.Success).release
    }

    private fun parseMetadata(universalSha: String, artifacts: List<Pair<String, String>>): ReleaseParseResult {
        val response = JsonObject(
            json.parseToJsonElement(
                response("v2.58.6", assets = listOf("app-release.apk") + artifacts.map { it.first }),
            ).jsonObject +
                (RELEASE_METADATA_RESPONSE_KEY to buildJsonObject {
                    put("versionName", "2.58.6")
                    put("versionCode", 294L)
                    put("sha256", universalSha)
                    put("artifacts", buildJsonArray {
                        artifacts.forEach { (name, digest) ->
                            add(buildJsonObject {
                                put("name", name)
                                put("sha256", digest)
                            })
                        }
                    })
                }),
        )
        return ReleaseParser.parse(response, "https://example.test/releases/1")
    }

    private fun response(tag: String, assets: List<String> = listOf("app-release.apk"), body: String = "Fix something"): String {
        val assetJson = assets.joinToString(",") { name ->
            val mime = if (name.endsWith(".apk")) "application/vnd.android.package-archive" else "text/plain"
            asset(name, mime)
        }
        return """
            {
              "tag_name": "$tag",
              "name": "Xtra 2.58.5",
              "body": ${JsonPrimitive(body)},
              "html_url": "https://example.test/releases/1",
              "draft": false,
              "prerelease": false,
              "assets": [$assetJson]
            }
        """.trimIndent()
    }

    private fun asset(name: String, contentType: String = "application/vnd.android.package-archive"): String =
        """{"name":"$name","content_type":"$contentType","browser_download_url":"https://example.test/$name","size":10}"""
}
