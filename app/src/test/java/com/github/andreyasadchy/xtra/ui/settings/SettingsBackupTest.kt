package com.github.andreyasadchy.xtra.ui.settings

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import com.github.andreyasadchy.xtra.model.ChannelStreamStart
import com.github.andreyasadchy.xtra.repository.StreamStartsBackup
import com.github.andreyasadchy.xtra.util.C
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files

class SettingsBackupTest {
    @Test
    fun `preparation failures never open the destination`() {
        val directory = Files.createTempDirectory("backup-preflight").toFile()
        try {
            val destination = directory.resolve("backup.zip").apply { writeText("prior backup") }
            val source = directory.resolve("source")
            val proxy = directory.resolve("proxy").apply { writeBytes(ByteArray(65537)) }
            var opens = 0
            fun write(values: Map<String, *>, includeProxy: Boolean = false) = SettingsBackup.writeArchive(
                openOutput = { opens++; destination.outputStream() },
                preferences = values,
                settingsSchemaVersion = 27,
                database = source,
                databaseSchemaVersion = 1,
                proxy = proxy.takeIf { includeProxy },
            )
            check(runCatching { write(emptyMap<String, Int>()) }.isFailure)
            source.writeText("database")
            check(runCatching { write(mapOf("bad" to Float.NaN)) }.isFailure)
            check(runCatching { write(mapOf("valid" to true), true) }.isFailure)
            assertEquals(0, opens)
            assertEquals("prior backup", destination.readText())
            write(mapOf("valid" to true))
            assertEquals(1, opens)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `provider close failures are reported`() {
        val source = Files.createTempFile("source", ".db").toFile()
        try {
            val failure = java.io.IOException("close failed")
            val output = object : ByteArrayOutputStream() {
                override fun close() = throw failure
            }
            val result = runCatching {
                SettingsBackup.writeArchive({ output }, mapOf("test" to true), 27, source, 1)
            }
            assertEquals(failure, result.exceptionOrNull())
        } finally {
            source.delete()
        }
    }

    @Test
    fun `v2 archive round trip verifies typed settings and database`() {
        val directory = Files.createTempDirectory("xtra-backup").toFile()
        try {
            val database = directory.resolve("source.db").apply { writeBytes("SQLite format 3\u0000payload".toByteArray()) }
            val archive = ByteArrayOutputStream()

            SettingsBackup.writeArchive(
                openOutput = { archive },
                preferences = mapOf(
                    "enabled" to true,
                    "columns" to 4,
                    "pages" to setOf("home", "saved"),
                    "settings_version" to 26,
                    "token" to "must-remain-local",
                ),
                settingsSchemaVersion = 27,
                database = database,
                databaseSchemaVersion = 52,
                appVersionCode = 400,
            )
            val restoredDirectory = directory.resolve("restored").apply { mkdirs() }
            val restored = SettingsBackup.extractArchive(ByteArrayInputStream(archive.toByteArray()), restoredDirectory)

            assertEquals(2, restored.formatVersion)
            assertEquals(27, restored.settingsSchemaVersion)
            assertEquals(52, restored.databaseSchemaVersion)
            assertEquals(
                mapOf("enabled" to true, "columns" to 4, "pages" to setOf("home", "saved")),
                restored.preferenceValues,
            )
            assertEquals(
                mapOf("token" to "must-remain-local"),
                SettingsBackup.localPreferences(mapOf("settings_version" to 26, "token" to "must-remain-local")),
            )
            assertArrayEquals(database.readBytes(), restored.database!!.readBytes())
            assertEquals(SettingsBackup.FileType.ARCHIVE, directory.resolve("backup.zip").apply { writeBytes(archive.toByteArray()) }.let(SettingsBackup::detectType))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `restore keeps the source schema cursor while preserving local secrets`() {
        val navigation = "0:1:1,4:0:0,1:0:0,2:0:1,3:0:0,5:0:1,6:0:1"

        val restored = SettingsBackup.restoredPreferences(
            imported = mapOf(
                C.UI_NAVIGATION_TAB_LIST to navigation,
                "token" to "must-not-import",
            ),
            existingLocal = mapOf(
                "token" to "keep-current-token",
                "proxy_password" to "keep-current-proxy-password",
            ),
            schemaVersion = 27,
        )

        assertEquals(27, restored[C.SETTINGS_VERSION])
        assertEquals(navigation, restored[C.UI_NAVIGATION_TAB_LIST])
        assertEquals("keep-current-token", restored["token"])
        assertEquals("keep-current-proxy-password", restored["proxy_password"])
    }

    @Test
    fun `private proxy rollback snapshot preserves encrypted backing values`() {
        val file = Files.createTempFile("xtra-proxy-before", ".json").toFile()
        try {
            val encryptedValue = "enc:v1:opaque-ciphertext"
            SettingsBackup.writeTypedPreferences(
                file,
                mapOf("proxy_password" to encryptedValue),
                schemaVersion = 0,
                includeExcluded = true,
            )

            assertEquals(
                encryptedValue,
                SettingsBackup.readTypedPreferences(file, includeExcluded = true)["proxy_password"],
            )
            assertEquals(true, file.readText().contains(encryptedValue))
        } finally {
            file.delete()
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `v2 settings reject a duplicate schema marker in the payload`() {
        val file = Files.createTempFile("xtra-duplicate-schema", ".json").toFile()
        try {
            file.writeText("""{"schemaVersion":27,"values":{"settings_version":{"type":"int","value":26}}}""")
            SettingsBackup.readTypedPreferences(file, expectedSchemaVersion = 27)
        } finally {
            file.delete()
        }
    }

    @Test
    fun `v1 archive remains readable`() {
        val directory = Files.createTempDirectory("xtra-v1-backup").toFile()
        try {
            val preferences = directory.resolve("source.xml").apply {
                writeText("<?xml version='1.0'?><map><boolean name='enabled' value='true'/><int name='settings_version' value='10'/></map>")
            }
            val database = directory.resolve("source.db").apply { writeBytes("SQLite format 3\u0000payload".toByteArray()) }
            val archive = ByteArrayOutputStream()
            SettingsBackup.writeLegacyArchive(archive, preferences, database)

            val restored = SettingsBackup.extractArchive(
                ByteArrayInputStream(archive.toByteArray()),
                directory.resolve("restored").apply { mkdirs() },
            )
            assertEquals(1, restored.formatVersion)
            assertArrayEquals(preferences.readBytes(), directory.resolve("restored").resolve(SettingsBackup.PREFERENCES_ENTRY).readBytes())
            val legacyValues = requireNotNull(restored.preferenceValues)
            assertEquals(mapOf("enabled" to true, "settings_version" to 10), legacyValues)
            assertEquals(10, SettingsBackup.legacySettingsSchemaVersion(legacyValues))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `archive round trip carries stream start history alongside proxy`() {
        val directory = Files.createTempDirectory("xtra-stream-starts-backup").toFile()
        try {
            val database = directory.resolve("source.db").apply { writeBytes("SQLite format 3\u0000payload".toByteArray()) }
            val proxy = directory.resolve("proxy.json").apply { writeText("{\"enabled\":false}") }
            val starts = listOf(
                ChannelStreamStart("123", 1_700_000_000_000L),
                ChannelStreamStart("456", 1_700_086_400_000L),
            )
            val streamStarts = directory.resolve("stream-starts.json")
            StreamStartsBackup.write(streamStarts, starts)
            val archive = ByteArrayOutputStream()
            SettingsBackup.writeArchive(
                openOutput = { archive },
                preferences = mapOf("columns" to 3),
                settingsSchemaVersion = 27,
                database = database,
                databaseSchemaVersion = 52,
                proxy = proxy,
                streamStarts = streamStarts,
                appVersionCode = 400,
            )

            val restored = SettingsBackup.extractArchive(
                ByteArrayInputStream(archive.toByteArray()),
                directory.resolve("restored").apply { mkdirs() },
            )
            assertEquals(starts.toSet(), StreamStartsBackup.read(restored.streamStarts!!).toSet())
            assertEquals(proxy.readText(), restored.proxy!!.readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `archive extraction rejects malformed history even with a valid checksum`() {
        val directory = Files.createTempDirectory("xtra-invalid-history").toFile()
        try {
            val archive = ByteArrayOutputStream()
            SettingsBackup.writeArchive(
                openOutput = { archive },
                preferences = mapOf("columns" to 3),
                settingsSchemaVersion = 27,
                database = directory.resolve("source.db").apply { writeText("fixture") },
                databaseSchemaVersion = 52,
                streamStarts = directory.resolve("history.json").apply {
                    writeText("""{"version":1,"starts":[["123"]]}""")
                },
                appVersionCode = 400,
            )
            val error = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                SettingsBackup.extractArchive(
                    ByteArrayInputStream(archive.toByteArray()),
                    directory.resolve("restored").apply { mkdirs() },
                )
            }
            assertEquals("Stream start history has a malformed row", error.message)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `stream start history validation rejects a malformed row`() {
        val file = Files.createTempFile("xtra-stream-starts", ".json").toFile()
        try {
            file.writeText("{\"version\":1,\"starts\":[[\"123\"]]}")
            StreamStartsBackup.read(file)
        } finally {
            file.delete()
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `preferences validation rejects unrelated xml`() {
        val file = Files.createTempFile("xtra-invalid", ".xml").toFile()
        try {
            file.writeText("<html/>")
            SettingsBackup.readLegacyPreferences(file)
        } finally {
            file.delete()
        }
    }

    @Test
    fun `manifest schema and malformed values are rejected during decoding`() {
        val file = Files.createTempFile("xtra-invalid-settings", ".json").toFile()
        try {
            for (json in listOf(
                """{"schemaVersion":26,"values":{}}""",
                """{"schemaVersion":27,"values":{"bad":{"type":"unknown","value":1}}}""",
                """{"schemaVersion":27,"values":{"bad":{"type":"float","value":1e60}}}""",
            )) {
                file.writeText(json)
                org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                    SettingsBackup.readTypedPreferences(file, expectedSchemaVersion = 27)
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun `legacy decoding rejects duplicate keys and invalid sets`() {
        val file = Files.createTempFile("xtra-invalid-settings", ".xml").toFile()
        try {
            for (xml in listOf(
                "<map><string name='x'>one</string><string name='x'>two</string></map>",
                "<map><set name='x'><int value='1'/></set></map>",
            )) {
                file.writeText(xml)
                org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                    SettingsBackup.readLegacyPreferences(file)
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun `large archive returns decoded preferences and preserves loose file warning`() {
        val directory = Files.createTempDirectory("xtra-large-backup").toFile()
        try {
            val database = directory.resolve("source.db").apply { writeText("fixture") }
            val values = (0 until 5000).associate { "key$it" to "value$it" }
            val archive = ByteArrayOutputStream()
            SettingsBackup.writeArchive(
                openOutput = { archive },
                preferences = values,
                settingsSchemaVersion = 27,
                database = database,
                databaseSchemaVersion = 52,
                appVersionCode = 400,
            )
            val restored = SettingsBackup.extractArchive(
                ByteArrayInputStream(archive.toByteArray()),
                directory.resolve("restored").apply { mkdirs() },
                ignoredLooseFiles = true,
            )
            assertEquals(true, restored.ignoredLooseFiles)
            assertEquals(values, restored.preferenceValues)
        } finally {
            directory.deleteRecursively()
        }
    }
}
