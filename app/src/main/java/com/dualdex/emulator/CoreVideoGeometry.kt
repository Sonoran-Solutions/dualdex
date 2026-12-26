package com.dualdex.emulator

import com.dualdex.system.SystemDescriptor
import com.dualdex.system.SystemId

/**
 * What the core is currently presenting: the raw framebuffer size and the aspect ratio it should be
 * displayed at. The two differ for cores with non-square pixels, so layout must use [displayAspect]
 * and never derive it from the framebuffer on its own.
 */
data class CoreVideoGeometry(val fbWidth: Int, val fbHeight: Int, val displayAspect: Float) {

    companion object {
        /**
         * Bytes to hold any frame the host publishes: `DUALDEX_VIDEO_FRAME_CAPACITY_BYTES` in
         * `libretro_host.h`. The largest is both DS screens at 4x, 1024 x 1536 at 4 bytes a pixel.
         */
        const val MAX_FRAME_BYTES = 8 * 1024 * 1024

        /** Used before the first valid frame, and whenever a frame reports a degenerate size. */
        val GBA_DEFAULT = CoreVideoGeometry(240, 160, 1.5f)

        /** Pass as `displayAspect` to derive the aspect from the framebuffer (square pixels). */
        const val SQUARE_PIXELS = 0f

        /**
         * Geometry for a core frame. A non-positive framebuffer size falls back to [GBA_DEFAULT];
         * a non-finite or non-positive [displayAspect] falls back to the framebuffer's own ratio.
         */
        fun fromFrame(fbWidth: Int, fbHeight: Int, displayAspect: Float = SQUARE_PIXELS): CoreVideoGeometry {
            if (fbWidth <= 0 || fbHeight <= 0) return GBA_DEFAULT
            return CoreVideoGeometry(fbWidth, fbHeight, resolveAspect(fbWidth, fbHeight, displayAspect))
        }

        /** What the core of [descriptor]'s system presents. A DS frame is both screens stacked; [NdsDualScreenLayout] places them. */
        fun forSystem(descriptor: SystemDescriptor): CoreVideoGeometry =
            if (descriptor.id == SystemId.NDS) {
                fromFrame(descriptor.nativeWidth, descriptor.nativeHeight * 2)
            } else {
                fromFrame(descriptor.nativeWidth, descriptor.nativeHeight, descriptor.defaultAspectRatio)
            }

        internal fun resolveAspect(fbWidth: Int, fbHeight: Int, displayAspect: Float): Float =
            if (displayAspect.isFinite() && displayAspect > 0f) displayAspect
            else fbWidth.toFloat() / fbHeight.toFloat()
    }
}

/**
 * Deduplicates per-frame geometry so a consumer is told only about real changes. [update] is
 * called from one thread (the GL thread); [current] may be read from any thread.
 */
class CoreVideoGeometryTracker(initial: CoreVideoGeometry = CoreVideoGeometry.GBA_DEFAULT) {

    @Volatile
    var current: CoreVideoGeometry = initial
        private set

    /**
     * Returns the new geometry when the frame differs from [current], else null. The steady-state
     * path allocates nothing. A degenerate frame is ignored so one bad frame cannot bounce the
     * layout back to the default.
     */
    fun update(
        fbWidth: Int,
        fbHeight: Int,
        displayAspect: Float = CoreVideoGeometry.SQUARE_PIXELS
    ): CoreVideoGeometry? {
        if (fbWidth <= 0 || fbHeight <= 0) return null
        val aspect = CoreVideoGeometry.resolveAspect(fbWidth, fbHeight, displayAspect)
        val last = current
        if (last.fbWidth == fbWidth && last.fbHeight == fbHeight && last.displayAspect == aspect) return null
        return CoreVideoGeometry(fbWidth, fbHeight, aspect).also { current = it }
    }
}
