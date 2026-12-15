package org.mtransit.parser.mt

import java.io.File

private const val CURRENT_FILE_BASE = "current_"
private const val NEXT_FILE_BASE = "next_"

internal fun findGeneratedFile(
    projectDir: File,
    fileBase: String,
    fileName: String,
): File? = getFallbackFileBases(fileBase)
    .asSequence()
    .flatMap { fallbackFileBase ->
        buildList<File> {
            val generation = fallbackFileBase.removeSuffix("_").takeIf { it.isNotBlank() }
            if (generation != null) {
                add(File(projectDir, "data/$generation/$fileName"))
            }
            add(
                File(
                    projectDir,
                    "app-android/src/main/${getResRelativeDirName(fallbackFileBase)}/raw/" +
                        "$fallbackFileBase$fileName",
                )
            )
            if (generation != null) {
                add(
                    File(
                        projectDir,
                        "app-android/data/${getResRelativeDirName(fallbackFileBase)}/raw/" +
                            "$fallbackFileBase$fileName",
                    )
                )
            }
        }.asSequence()
    }
    .firstOrNull { it.isFile }

private fun getFallbackFileBases(fileBase: String): List<String> = buildList {
    add(fileBase)
    if (NEXT_FILE_BASE == fileBase) add(CURRENT_FILE_BASE)
    if (CURRENT_FILE_BASE == fileBase || NEXT_FILE_BASE == fileBase) add("")
}

private fun getResRelativeDirName(fileBase: String): String = when {
    CURRENT_FILE_BASE.equals(fileBase, ignoreCase = true) -> "res-current"
    NEXT_FILE_BASE.equals(fileBase, ignoreCase = true) -> "res-next"
    else -> "res"
}
