package com.github.andreyasadchy.xtra.util.updater

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseNotesTest {
    @Test
    fun generatedBodyKeepsTheTwoAppChangesInBuild3220() {
        val body = """
            ## What's Changed
            * Build Android test APKs in parallel with emulator startup by @author in https://github.com/owner/repo/pull/754
            * Skip unaffected Android work inside parallel pull request jobs by @author in https://github.com/owner/repo/pull/764
            * Prevent data loss during download conversion, chat finalization and video upgrades by @author in https://github.com/owner/repo/pull/769
            * Run CodeQL only for affected languages on pull requests by @author in https://github.com/owner/repo/pull/755
            * Restore both CodeQL results on every pull request by @author in https://github.com/owner/repo/pull/772
            * Let viewers turn off live buffering popups by @author in https://github.com/owner/repo/pull/773

            **Full Changelog**: https://github.com/owner/repo/compare/old...new
        """.trimIndent()
        val release = parse(3220, body)
        assertEquals(body, release.rawBody)
        assertEquals(
            listOf(
                "Prevent data loss during download conversion, chat finalization and video upgrades",
                "Let viewers turn off live buffering popups",
            ),
            release.releaseNotes,
        )
    }

    @Test
    fun compactHistoryFromBuild3198FiltersOfflineWithoutShiftingKindsOrChangingStorage() {
        val cached = Json.decodeFromString<CachedUpdateRelease>(
            """{
                "tagName":"v2.58.6-build.3198", "versionName":"2.58.6", "buildNumber":3198,
                "releaseNotes":[
                    "Stop uploading four Gradle caches on every pull request",
                    "Check review readiness before pushing related fixes together",
                    "Select local debug tasks for compile, unit, device and final checks",
                    "Dock reply threads in chat and count messages below the viewport",
                    "Separate host contention from emulator benchmark results",
                    "Wait for the chat row to consume thumbnail failures before retrying",
                    "Resume investigations with revision and evidence checks",
                    "Summarize long diagnostic logs and support line-range follow-up",
                    "Retry recognized Gradle resolution failures once in Android CI",
                    "Offer bounded Kotlin heap profiles for local Windows builds",
                    "Build for one emulator and skip identical debug installs",
                    "Keep VOD chat scrolling when replay cursor requests fail",
                    "Report Gradle configuration misses separately from task cache hits"
                ],
                "releaseNoteKinds":["OTHER","OTHER","OTHER","NEW","OTHER","OTHER","OTHER","OTHER","OTHER","OTHER","OTHER","FIXED"]
            }""",
        )
        val release = cached.toUpdateRelease()
        assertEquals(
            listOf(
                ChangeItem("Dock reply threads in chat and count messages below the viewport", ChangeKind.NEW),
                ChangeItem("Keep VOD chat scrolling when replay cursor requests fail", ChangeKind.FIXED),
            ),
            release.structuredReleaseNotes.items,
        )
        assertEquals(cached, release.toCachedHistory())
        assertEquals(
            "2.58.6 (build 3198)\n• Dock reply threads in chat and count messages below the viewport\n" +
                "• Keep VOD chat scrolling when replay cursor requests fail",
            UpdateReleaseHistory.formatGrouped(listOf(release), "None"),
        )
    }

    @Test
    fun packagingFeatureSurvivesFilteringAndCompactHistoryReload() {
        val feature = "Reduce app download size using Gradle packaging"
        val body = """
            * feat: $feature by @author in https://github.com/owner/repo/pull/42
            * Reduce Gradle startup time by @author in https://github.com/owner/repo/pull/43
            * Rearrange callbacks by @author in https://github.com/owner/repo/pull/44 <!-- xtra-internal -->
        """.trimIndent()
        val release = parse(42, body)
        val expected = listOf(ChangeItem(feature, ChangeKind.NEW))
        assertEquals(expected, release.structuredReleaseNotes.items)
        val saved = Json.encodeToString(release.toCachedHistory())
        val restored = Json.decodeFromString<CachedUpdateRelease>(saved).toUpdateRelease()
        assertEquals(expected, restored.structuredReleaseNotes.items)
        assertEquals(listOf(restored), UpdateReleaseHistory.notesForUpdate(true, listOf(restored), restored))
    }

    @Test
    fun internalBodyDoesNotFallBackToImplementationCommits() {
        val commits = listOf("Rearrange callbacks")
        val marked = "* Wait for the next frame by @a in https://github.com/org/repo/pull/4 <!-- xtra-internal -->"
        assertTrue(ReleaseNotes.normalize(marked, commits).isEmpty())
        assertTrue(ReleaseNotes.normalize("* internal: rearrange fixtures", commits).isEmpty())
        assertTrue(ReleaseNotes.normalize("* Run CodeQL on pull requests", commits).isEmpty())
        assertEquals(listOf("Fixed playback"), ReleaseNotes.normalize("$marked\n* Fix playback", commits))
    }

    @Test
    fun boilerplateStillFallsBackToFilteredCommitSubjects() {
        val commits = listOf(
            "abc01234 ci(android): speed up checks", "test: cover retries", "docs: setup", "build: pin plugin",
            "chore: bump version", "Merge branch main", "abc01234 Fix replay stalls (#123)\nImplementation details",
        )
        val body = "## What's Changed\n**Full Changelog**: https://github.com/org/repo/compare/old...new"
        assertEquals(listOf("Fixed replay stalls"), ReleaseNotes.normalize(body, commits))
    }

    @Test
    fun ambiguousWordsAndMixedChangesRemainVisible() {
        val titles = listOf(
            "Reduce Android startup work and speed up CI packaging",
            "Speed up CI and reduce Android startup work",
            "Let viewers test notifications", "Build playlists offline", "Show release builds in diagnostics",
            "Restore emulator playback", "Use the smaller offline caption runtime in Android releases",
            "Allow users to install compatible older GitHub releases",
        )
        val notes = ReleaseNotes.structured("### Improved\n" + titles.joinToString("\n") { "* $it" })
        assertEquals(titles.map { ChangeItem(it, ChangeKind.IMPROVED) }, notes.items)
    }

    @Test
    fun internalBuildsStayEligibleForUpdatesButDoNotOccupyVisibleGroups() {
        val latest = parse(3, "* ci: build tests")
        val previous = parse(2, "* Fix playback")
        val history = listOf(latest, previous)
        assertTrue(UpdatePolicy.isNewer("2.58.6", 2, latest))
        assertEquals(history, UpdateReleaseHistory.retainForInstalled(history, "2.58.6", 2))
        assertEquals(listOf(previous), UpdateReleaseHistory.notesForUpdate(true, history, latest))
        assertTrue(UpdateReleaseHistory.notesForUpdate(false, history, latest).isEmpty())
        assertTrue(UpdateReleaseHistory.notesForUpdate(true, listOf(latest), latest).isEmpty())
        assertEquals(listOf(previous), UpdateReleaseHistory.recent(history, "2.58.6", 3))
    }

    private fun parse(build: Int, body: String): UpdateRelease {
        val response = buildJsonObject {
            put("tag_name", "v2.58.6-build.$build")
            put("body", body)
            putJsonArray("assets") {}
        }
        return (ReleaseParser.parse(response, "") as ReleaseParseResult.Success).release
    }
}
