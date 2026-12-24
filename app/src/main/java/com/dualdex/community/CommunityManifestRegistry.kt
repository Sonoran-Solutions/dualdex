package com.dualdex.community

import com.dualdex.romhack.RomHackProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.io.InputStream

/**
 * The installed community manifests of this process, validated against the bundled [builtIns].
 * Every mutating call does file I/O and belongs on a background dispatcher.
 */
class CommunityManifestRegistry(
    private val store: CommunityManifestStore,
    private val builtIns: List<RomHackProfile>
) {
    data class State(
        val listing: CommunityManifestListing = CommunityManifestListing(),
        /** Why storage could not be read at all; no community profile is active then. */
        val storageError: CommunityManifestError? = null,
        val lastImport: ManifestValidation? = null
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    init {
        reload()
    }

    @Synchronized
    fun reload(lastImport: ManifestValidation? = _state.value.lastImport) {
        _state.value = try {
            State(store.list(builtIns), null, lastImport)
        } catch (e: IOException) {
            State(CommunityManifestListing(), e.toError(), lastImport)
        }
    }

    /** Validates and installs one manifest; [open] supplies the picked document's bytes. */
    @Synchronized
    fun importFrom(open: () -> InputStream?): ManifestValidation {
        val result = try {
            val input = open() ?: throw IOException("No document stream")
            // Null means the document kept going past the limit; it is never read to its end.
            val bytes = input.use { CommunityManifestStore.readBounded(it, CommunityManifestValidator.MAX_BYTES) }
            if (bytes == null) {
                CommunityManifestValidator.OVERSIZED
            } else {
                CommunityManifestValidator.validate(bytes, builtIns)
                    .also { if (it is ManifestValidation.Valid) install(it.manifest) }
            }
        } catch (e: IOException) {
            ManifestValidation.Invalid(listOf(e.toError()))
        } catch (_: SecurityException) {
            ManifestValidation.Invalid(listOf(IOException().toError()))
        }
        reload(lastImport = result)
        return result
    }

    private fun install(manifest: CommunityManifestV1) {
        val claimed = store.list(builtIns).installed
            .filter { it.manifest.manifestId != manifest.manifestId }
            .flatMapTo(HashSet()) { it.manifest.sha256 }
        if (manifest.sha256.any { it in claimed }) {
            throw CommunityManifestStoreException("DUPLICATE_SHA256", "Another installed community profile already covers this ROM hash")
        }
        store.add(manifest)
    }

    /** Null on success, otherwise the reason nothing changed. */
    @Synchronized
    fun setEnabled(manifestId: String, enabled: Boolean): CommunityManifestError? =
        mutate { store.setEnabled(manifestId, enabled, builtIns) }

    /** The enabled flag as stored, whatever a control on screen currently shows. */
    fun isEnabled(manifestId: String): Boolean =
        state.value.listing.installed.any { it.manifest.manifestId == manifestId && it.enabled }

    /** Null on success, otherwise the reason nothing changed. */
    @Synchronized
    fun remove(manifestId: String): CommunityManifestError? = mutate { store.remove(manifestId) }

    private fun mutate(action: () -> Unit): CommunityManifestError? {
        val error = try {
            action()
            null
        } catch (e: IOException) {
            e.toError()
        }
        reload(lastImport = null)
        return error
    }

    fun enabledProfiles(): List<RomHackProfile> =
        state.value.listing.installed.filter { it.enabled }.map { it.manifest.toProfile() }

    companion object {
        @Volatile
        var active: CommunityManifestRegistry? = null

        /** Opens the system document picker; set by the hosting activity while it is alive. */
        @Volatile
        var requestImport: (() -> Unit)? = null

        /** [builtIns] followed by the enabled community profiles, which never replace or precede them. */
        fun withCommunityProfiles(builtIns: List<RomHackProfile>): List<RomHackProfile> =
            if (builtIns.isEmpty()) builtIns else builtIns + active?.enabledProfiles().orEmpty()

        /** Platform I/O messages can contain paths, so only this package's own wording is shown. */
        private fun IOException.toError(): CommunityManifestError =
            (this as? CommunityManifestStoreException)?.toError()
                ?: CommunityManifestError("<storage>", "IO_ERROR", "The file could not be read or saved")
    }
}
