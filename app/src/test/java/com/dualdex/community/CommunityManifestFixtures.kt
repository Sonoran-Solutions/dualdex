package com.dualdex.community

import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.RomHackProfile
import java.io.File

/** Shared vectors, the real bundled catalog, and small manifest builders. */
internal object CommunityManifestFixtures {

    val repositoryRoot: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "app/src/main/assets/profiles").isDirectory }

    val builtIns: List<RomHackProfile> =
        ProfileLoader.loadAllProfiles(File(repositoryRoot, "app/src/main/assets/profiles"))

    @Suppress("UNCHECKED_CAST")
    val vectors: Map<String, Any?> = StrictJson.parse(
        File(repositoryRoot, "app/src/test/resources/community/manifest_vectors.json").readText(), 32
    ) as Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    val cases: List<Map<String, Any?>> = vectors["cases"] as List<Map<String, Any?>>

    val baseDigest: String = vectors["baseDigest"] as String

    /** The base manifest with `[path, value]` assignments and `[path]` deletions applied. */
    fun tree(edits: List<List<Any?>> = emptyList()): Map<String, Any?> {
        val doc = mutable(vectors["base"]) as MutableMap<String, Any?>
        for (edit in edits) {
            val keys = (edit[0] as String).split(".")
            var node = doc
            for (key in keys.dropLast(1)) {
                @Suppress("UNCHECKED_CAST")
                node = node[key] as MutableMap<String, Any?>
            }
            if (edit.size == 1) node.remove(keys.last()) else node[keys.last()] = edit[1]
        }
        return doc
    }

    @Suppress("UNCHECKED_CAST")
    private fun mutable(node: Any?): Any? = when (node) {
        is Map<*, *> -> LinkedHashMap<String, Any?>().apply { node.forEach { (k, v) -> put(k as String, mutable(v)) } }
        else -> node
    }

    fun bytes(vararg edits: List<Any?>): ByteArray = StrictJson.canonical(tree(edits.toList())).toByteArray()

    fun manifest(vararg edits: List<Any?>): CommunityManifestV1 =
        when (val result = CommunityManifestValidator.validate(bytes(*edits), builtIns)) {
            is ManifestValidation.Valid -> result.manifest
            is ManifestValidation.Invalid -> throw AssertionError("fixture must be valid: ${result.errors}")
        }

    fun codes(result: ManifestValidation): List<String> = when (result) {
        is ManifestValidation.Valid -> emptyList()
        is ManifestValidation.Invalid -> result.errors.map { it.code }.distinct().sorted()
    }
}
