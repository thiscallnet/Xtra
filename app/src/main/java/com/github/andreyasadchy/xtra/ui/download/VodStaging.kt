package com.github.andreyasadchy.xtra.ui.download

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.util.concurrent.ConcurrentHashMap

/** Stable lock files outlive writers. Android releases their locks on process death. */
internal class VodStaging(parent: File) {
    private val root = File(parent, "vod-staging-v1")

    private companion object {
        // Closing another descriptor to the same inode can drop a process's POSIX lock.
        // Exclude local contenders before they even open the lock file.
        val active = ConcurrentHashMap.newKeySet<File>()
        val slotName = Regex("batch-[0-9]+")
        val partName = Regex("vod-[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}[.]part")
    }

    private fun claim(dir: File): Closeable? {
        if (!active.add(dir)) return null
        var claimed = false
        try {
            val channel = FileChannel.open(File(dir, "owner.lock").toPath(), CREATE, WRITE, NOFOLLOW_LINKS)
            try {
                if (channel.tryLock() == null) return null
                claimed = true
                return Closeable {
                    try {
                        channel.close()
                    } finally {
                        active.remove(dir)
                    }
                }
            } finally {
                if (!claimed) channel.close()
            }
        } finally {
            if (!claimed) active.remove(dir)
        }
    }

    private fun clearParts(dir: File) {
        for (file in dir.listFiles() ?: throw IOException("Cannot read VOD staging directory")) {
            if (partName.matches(file.name) && Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) {
                Files.deleteIfExists(file.toPath())
            }
        }
    }

    fun reclaim() {
        if (!Files.isDirectory(root.toPath(), NOFOLLOW_LINKS)) return
        for (dir in root.listFiles().orEmpty()) {
            if (slotName.matches(dir.name) && Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS)) {
                claim(dir)?.use { clearParts(dir) }
            }
        }
    }

    suspend fun <T> withBatch(write: suspend (File) -> T): T {
        if (!root.mkdir() && !Files.isDirectory(root.toPath(), NOFOLLOW_LINKS)) throw IOException("Invalid VOD staging root")
        var index = 0
        while (true) {
            val dir = File(root, "batch-${index++}")
            if (!dir.mkdir() && !Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS)) throw IOException("Invalid VOD staging slot")
            val lease = claim(dir) ?: continue
            lease.use {
                clearParts(dir)
                try {
                    return write(dir)
                } finally {
                    clearParts(dir)
                }
            }
        }
    }
}
