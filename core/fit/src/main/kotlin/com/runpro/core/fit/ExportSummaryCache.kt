package com.runpro.core.fit

import com.runpro.core.recording.EngineConfig
import com.runpro.core.recording.RunState
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/** A bounded, disposable handoff of the latest export's totals to history (#243). No samples retained. */
internal class ExportSummaryCache {
    data class Stamp(val size: Long, val modified: FileTime, val key: Any?)

    private class Summary(
        val file: Path,
        val config: EngineConfig,
        val stamp: Stamp,
        val state: RunState
    )

    // Readers never wait for the export monitor, even while a long run is being rebuilt.
    @Volatile private var latest: Summary? = null

    fun get(file: Path, config: EngineConfig): RunState? = latest?.takeIf {
        it.file == file.toAbsolutePath().normalize() && it.config == config &&
            it.stamp == stamp(file)
    }?.state

    fun remember(file: Path, config: EngineConfig, before: Stamp?, state: RunState) {
        if (before != null && before == stamp(file)) {
            latest = Summary(file.toAbsolutePath().normalize(), config, before, state)
        }
    }

    @Suppress("SwallowedException")
    fun stamp(file: Path): Stamp? = try {
        val attributes = Files.readAttributes(file, BasicFileAttributes::class.java)
        Stamp(attributes.size(), attributes.lastModifiedTime(), attributes.fileKey())
    } catch (e: IOException) {
        null
    }
}
