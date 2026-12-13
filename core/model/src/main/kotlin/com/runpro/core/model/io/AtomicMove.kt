package com.runpro.core.model.io

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Replaces [target] with [temp] by an atomic rename, so a reader sees the old file or the new one, never a
 * partial write (R2). A file system that cannot rename atomically gets a plain replacing move; callers that
 * need more verify the result themselves. Any other [java.io.IOException] reaches the caller, and [temp] is
 * then left for the caller to delete.
 */
fun moveAtomically(temp: Path, target: Path) = moveAtomically(temp, target, ::atomicRename)

internal fun moveAtomically(temp: Path, target: Path, atomicMove: (Path, Path) -> Unit) {
    try {
        atomicMove(temp, target)
    } catch (@Suppress("SwallowedException") e: AtomicMoveNotSupportedException) {
        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
    }
}

private fun atomicRename(temp: Path, target: Path) {
    Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
}
