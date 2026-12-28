package com.lifeops.desktop

import java.io.File

private const val NAME = "Invoke-Judgment.ps1"

/** Where this program's own classes or jar are: inside the checkout it was built from. */
private fun codeLocation(): File? = runCatching {
    File(Watcher::class.java.protectionDomain.codeSource.location.toURI())
}.getOrNull()

/**
 * assistant/Invoke-Judgment.ps1 whatever the working directory is. [explicit]
 * (--script) wins. Otherwise the folders above the jar are searched, then those
 * above [workingDir]. When nothing is found the path is returned anyway, and
 * [ScriptJudge] reports it.
 */
fun judgmentScript(
    explicit: String?,
    codeLocation: File? = codeLocation(),
    workingDir: File = File("").absoluteFile,
): File {
    if (explicit != null) return File(explicit).absoluteFile
    return listOfNotNull(codeLocation, workingDir)
        .asSequence()
        .flatMap { start -> generateSequence(start.absoluteFile) { it.parentFile } }
        .flatMap { sequenceOf(File(it, "assistant/$NAME"), File(it, "android/desktop/assistant/$NAME")) }
        .firstOrNull { it.isFile }
        ?: File(workingDir, "assistant/$NAME").absoluteFile
}
