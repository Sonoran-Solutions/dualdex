package com.dualdex.companion.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.os.Build
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.EditText
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.LayerDrawable
import android.widget.ProgressBar
import com.dualdex.pokemon.PokemonType
import androidx.annotation.DrawableRes

enum class DualDexButtonStyle { PRIMARY, SECONDARY, GHOST, DESTRUCTIVE }

object DualDexComponents {
    private data class ControlStateColors(
        val normal: Int,
        val pressed: Int,
        val selected: Int,
        val focused: Int,
        val disabled: Int,
        val stroke: Int
    )

    fun surface(context: Context, elevated: Boolean = false): Drawable {
        val color = if (elevated) DualDexTheme.Color.elevatedSurface else DualDexTheme.Color.surface
        return if (DualDexTheme.isNavigator) {
            lcdPanel(context, color)
        } else {
            roundedDrawable(context, color, DualDexTheme.Radius.surface, DualDexTheme.Color.border)
        }
    }

    /** Navigator LCD panel: chamfered corners, thin outline, optional header strip in the border. */
    fun lcdPanel(
        context: Context,
        color: Int = DualDexTheme.Color.elevatedSurface,
        strokeColor: Int = DualDexTheme.Color.border,
        headerColor: Int? = null,
        maskColor: Int? = null
    ): Drawable = NavigatorPanelDrawable(
        fillColor = color,
        strokeColor = strokeColor,
        strokePx = context.dp(DualDexTheme.Control.defaultStroke).toFloat().coerceAtLeast(1f),
        chamferPx = context.dp(DualDexTheme.Control.chamfer).toFloat(),
        headerColor = headerColor,
        maskColor = maskColor
    )

    /**
     * Uppercase device micro-label (e.g. "TEAM", "LOCATION"). Presentational only: callers keep
     * full names in content descriptions, so TalkBack never reads the abbreviation.
     */
    fun microLabel(context: Context, text: CharSequence, color: Int = DualDexTheme.Color.accent): TextView = TextView(context).apply {
        this.text = text
        setTextColor(color)
        textSize = DualDexTheme.Type.micro
        typeface = DualDexTheme.Type.device
        letterSpacing = 0.12f
        isSingleLine = true
        includeFontPadding = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun surfaceCard(context: Context, elevated: Boolean = false): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = surface(context, elevated)
        setPadding(
            context.dp(DualDexTheme.Spacing.section),
            context.dp(DualDexTheme.Spacing.section),
            context.dp(DualDexTheme.Spacing.section),
            context.dp(DualDexTheme.Spacing.section)
        )
    }

    /**
     * Shows a dialog from any companion context. The companion often lives in a Presentation on the
     * secondary display, whose window context only accepts TYPE_PRESENTATION windows; a plain
     * `Builder.show()` there throws "Window type mismatch" and crashes the app.
     */
    // WindowManager.LayoutParams.TYPE_PRESENTATION is @hide; 2037 is the type the Presentation's window context requires.
    private const val TYPE_PRESENTATION = 2037

    internal fun presentationDialogWindowType(displayId: Int?): Int? =
        if (displayId != null && displayId != android.view.Display.DEFAULT_DISPLAY) TYPE_PRESENTATION else null

    internal var onDialogVisibilityChanged: ((android.app.AlertDialog, Boolean) -> Unit)? = null

    /** A dialog bound to an owner that has already left its window must never be shown. */
    internal fun mayShowForOwner(ownerAttached: Boolean?): Boolean = ownerAttached != false

    /**
     * Returns the dialog it showed. When [owner] is already detached (its screen or Presentation is
     * gone) nothing is shown and [onDismiss] runs on the next main-loop turn, matching Dialog's own
     * asynchronous dismiss callback; callers must treat `getButton()` on the result as nullable.
     */
    fun showDialog(
        builder: android.app.AlertDialog.Builder,
        owner: View? = null,
        onDismiss: () -> Unit = {}
    ): android.app.AlertDialog {
        val dialog = builder.create()
        // The detach listener below can never fire for an owner that is already detached, so such a
        // dialog would hold the DIALOG input state with no owner to close it, and on Display 1 it
        // would target a Presentation window that may already be gone (BadTokenException).
        if (!mayShowForOwner(owner?.isAttachedToWindow)) {
            android.os.Handler(android.os.Looper.getMainLooper()).post { onDismiss() }
            return dialog
        }
        // Context.display was added in API 30. Earlier releases do not have display-scoped
        // window contexts, so keep their normal Dialog behavior without invoking a missing API.
        val displayId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { builder.context.display?.displayId }.getOrNull()
        } else null
        presentationDialogWindowType(displayId)?.let { dialog.window?.setType(it) }
        val detachListener = owner?.let { host ->
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) = Unit
                override fun onViewDetachedFromWindow(view: View) {
                    dialog.dismiss()
                }
            }.also(host::addOnAttachStateChangeListener)
        }
        // Pair dismissal with the original activity even across recreation.
        val observer = onDialogVisibilityChanged
        dialog.setOnDismissListener {
            observer?.invoke(dialog, false)
            if (detachListener != null) owner?.removeOnAttachStateChangeListener(detachListener)
            onDismiss()
        }
        try {
            dialog.show()
        } catch (failure: Throwable) {
            if (detachListener != null) owner?.removeOnAttachStateChangeListener(detachListener)
            throw failure
        }
        observer?.invoke(dialog, true)
        return dialog
    }

    /** Destructive confirmation (Cancel / [action]); [onConfirm] runs only on the positive button. */
    fun confirm(
        context: Context,
        title: String,
        message: String,
        action: String,
        owner: View? = null,
        isCurrent: () -> Boolean = { true },
        onConfirm: () -> Unit
    ) {
        val confirmedAction = RomBoundAction(
            isStillCurrent = { owner?.isAttachedToWindow != false && isCurrent() },
            onStale = {
                if (owner?.isAttachedToWindow == true) {
                    android.widget.Toast.makeText(context, "The game or screen changed; review and try again.", android.widget.Toast.LENGTH_SHORT).show()
                }
            },
            action = onConfirm
        )
        val dialog = showDialog(
            android.app.AlertDialog.Builder(context)
                .setTitle(title)
                .setMessage(message)
                .setNegativeButton("Cancel") { _, _ -> confirmedAction.cancel() }
                .setOnCancelListener { confirmedAction.cancel() }
                .setPositiveButton(action) { _, _ -> confirmedAction.confirm() },
            owner = owner,
            onDismiss = confirmedAction::cancel
        )
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(DualDexTheme.Color.danger)
    }

    fun primaryButton(context: Context, text: CharSequence, onClick: (() -> Unit)? = null): TextView =
        button(context, text, DualDexButtonStyle.PRIMARY, onClick)

    fun secondaryButton(context: Context, text: CharSequence, onClick: (() -> Unit)? = null): TextView =
        button(context, text, DualDexButtonStyle.SECONDARY, onClick)

    fun ghostControl(context: Context, text: CharSequence, onClick: (() -> Unit)? = null): TextView =
        button(context, text, DualDexButtonStyle.GHOST, onClick)

    fun destructiveButton(context: Context, text: CharSequence, onClick: (() -> Unit)? = null): TextView =
        button(context, text, DualDexButtonStyle.DESTRUCTIVE, onClick)

    fun smallButton(
        context: Context,
        text: CharSequence,
        style: DualDexButtonStyle = DualDexButtonStyle.SECONDARY,
        onClick: (() -> Unit)? = null
    ): TextView = TextView(context).apply {
        this.text = text
        gravity = Gravity.CENTER
        minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
        minWidth = context.dp(DualDexTheme.Spacing.touchTarget)
        setPadding(context.dp(DualDexTheme.Spacing.compact), 0, context.dp(DualDexTheme.Spacing.compact), 0)
        textSize = DualDexTheme.Type.compact
        typeface = Typeface.DEFAULT_BOLD
        val foreground = when (style) {
            DualDexButtonStyle.PRIMARY -> DualDexTheme.Color.onAccent
            DualDexButtonStyle.DESTRUCTIVE -> DualDexTheme.Color.onDanger
            DualDexButtonStyle.SECONDARY, DualDexButtonStyle.GHOST -> DualDexTheme.Color.textPrimary
        }
        setTextColor(ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(DualDexTheme.Color.textDisabled, foreground)
        ))
        background = controlBackground(context, style, selected = false)
        isFocusable = true
        isFocusableInTouchMode = false
        isClickable = onClick != null
        onClick?.let { setOnClickListener { it() } }
    }

    fun styledInput(context: Context, hint: CharSequence): EditText = EditText(context).apply {
        this.hint = hint
        minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
        textSize = DualDexTheme.Type.body
        setTextColor(DualDexTheme.Color.textPrimary)
        setHintTextColor(DualDexTheme.Color.textSecondary)
        setPadding(
            context.dp(DualDexTheme.Spacing.standard),
            0,
            context.dp(DualDexTheme.Spacing.standard),
            0
        )
        background = controlBackground(context, DualDexButtonStyle.SECONDARY, selected = false)
    }

    fun screenTitle(context: Context, text: CharSequence): TextView = TextView(context).apply {
        this.text = text
        setTextColor(DualDexTheme.Color.textPrimary)
        textSize = DualDexTheme.Type.screenTitle
        typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        isAccessibilityHeading = true
    }

    fun sectionTitle(context: Context, text: CharSequence): TextView = TextView(context).apply {
        this.text = text
        setTextColor(DualDexTheme.Color.textPrimary)
        textSize = DualDexTheme.Type.sectionTitle
        typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        isAccessibilityHeading = true
    }

    fun divider(context: Context): View = View(context).apply {
        setBackgroundColor(DualDexTheme.Color.border)
    }

    fun emptyState(context: Context, title: CharSequence, detail: CharSequence): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(
            context.dp(DualDexTheme.Spacing.section),
            context.dp(DualDexTheme.Spacing.major),
            context.dp(DualDexTheme.Spacing.section),
            context.dp(DualDexTheme.Spacing.major)
        )
        addView(TextView(context).apply {
            text = title
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.body
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        })
        addView(TextView(context).apply {
            text = detail
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.meta
            gravity = Gravity.CENTER
            setPadding(0, context.dp(DualDexTheme.Spacing.compact), 0, 0)
        })
    }

    fun typeBadge(context: Context, type: PokemonType, textSizeSp: Float = DualDexTheme.Type.compact): TextView = TextView(context).apply {
        text = type.displayName
        setTextColor(DualDexTheme.Color.textPrimary)
        textSize = textSizeSp
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(
            context.dp(DualDexTheme.Spacing.compact),
            context.dp(DualDexTheme.Spacing.tight),
            context.dp(DualDexTheme.Spacing.compact),
            context.dp(DualDexTheme.Spacing.tight)
        )
        background = roundedDrawable(context, type.colorHex.toInt(), DualDexTheme.Radius.pill)
    }

    fun menuRow(
        context: Context,
        title: CharSequence,
        subtitle: CharSequence,
        onClick: (() -> Unit)?
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
        setPadding(
            context.dp(DualDexTheme.Spacing.standard),
            context.dp(DualDexTheme.Spacing.compact),
            context.dp(DualDexTheme.Spacing.compact),
            context.dp(DualDexTheme.Spacing.compact)
        )
        background = controlBackground(context, DualDexButtonStyle.GHOST, selected = false)
        isFocusable = true
        isFocusableInTouchMode = false
        isClickable = onClick != null
        contentDescription = "$title, $subtitle"
        onClick?.let { setOnClickListener { it() } }

        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = title
                setTextColor(DualDexTheme.Color.textPrimary)
                textSize = DualDexTheme.Type.body
                typeface = Typeface.DEFAULT_BOLD
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            })
            addView(TextView(context).apply {
                text = subtitle
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            })
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(TextView(context).apply {
            text = "›"
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.chevron
            gravity = Gravity.CENTER
            contentDescription = null
        }, LinearLayout.LayoutParams(context.dp(DualDexTheme.Spacing.major), LinearLayout.LayoutParams.MATCH_PARENT))
    }

    fun navigationItem(
        context: Context,
        @DrawableRes iconRes: Int,
        label: String,
        microLabel: String? = null,
        onClick: () -> Unit
    ): DualDexNavigationItem = DualDexNavigationItem(context, iconRes, label, microLabel, onClick)

    fun segmentedControl(
        context: Context,
        items: List<String>,
        initialIndex: Int = 0,
        onItemSelected: (Int) -> Unit
    ): DualDexSegmentedControl = DualDexSegmentedControl(context, items, initialIndex, onItemSelected)

    fun createHpBar(context: Context): ProgressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 1000
        progressDrawable = hpProgressDrawable(context, DualDexTheme.Color.success)
        tag = DualDexTheme.Color.success
    }

    fun updateHpBar(bar: ProgressBar, current: Int, maximum: Int) {
        val ratio = if (maximum > 0) current.toFloat() / maximum else 0f
        val color = hpColor(current, maximum)
        bar.progress = (ratio.coerceIn(0f, 1f) * 1000).toInt()
        if (bar.tag != color) {
            bar.progressTintList = ColorStateList.valueOf(color)
            bar.tag = color
        }
        val description = AccessibilityHelpers.hpDescription(current, maximum)
        if (bar.contentDescription != description) bar.contentDescription = description
    }

    fun hpColor(current: Int, maximum: Int): Int {
        val ratio = if (maximum > 0) current.toFloat() / maximum else 0f
        return when {
            ratio > 0.5f -> DualDexTheme.Color.success
            ratio > 0.2f -> DualDexTheme.Color.warning
            else -> DualDexTheme.Color.danger
        }
    }

    private fun hpProgressDrawable(context: Context, color: Int): LayerDrawable {
        val track = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = context.dp(DualDexTheme.Radius.pill).toFloat()
            setColor(DualDexTheme.Color.surfaceDisabled)
        }
        val fill = ClipDrawable(GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = context.dp(DualDexTheme.Radius.pill).toFloat()
            setColor(color)
        }, Gravity.START, ClipDrawable.HORIZONTAL)
        return LayerDrawable(arrayOf(track, fill)).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
        }
    }

    private fun button(
        context: Context,
        text: CharSequence,
        style: DualDexButtonStyle,
        onClick: (() -> Unit)?
    ): TextView = TextView(context).apply {
        this.text = text
        gravity = Gravity.CENTER
        minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
        minWidth = context.dp(DualDexTheme.Spacing.touchTarget)
        setPadding(context.dp(DualDexTheme.Spacing.standard), 0, context.dp(DualDexTheme.Spacing.standard), 0)
        textSize = DualDexTheme.Type.meta
        typeface = Typeface.DEFAULT_BOLD
        val foreground = when (style) {
            DualDexButtonStyle.PRIMARY -> DualDexTheme.Color.onAccent
            DualDexButtonStyle.DESTRUCTIVE -> DualDexTheme.Color.onDanger
            DualDexButtonStyle.SECONDARY, DualDexButtonStyle.GHOST -> DualDexTheme.Color.textPrimary
        }
        setTextColor(ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(DualDexTheme.Color.textDisabled, foreground)
        ))
        background = controlBackground(context, style, selected = false)
        isFocusable = true
        isFocusableInTouchMode = false
        isClickable = onClick != null
        onClick?.let { setOnClickListener { it() } }
    }

    internal fun controlBackground(
        context: Context,
        style: DualDexButtonStyle,
        selected: Boolean
    ): StateListDrawable {
        val colors = when (style) {
            DualDexButtonStyle.PRIMARY -> ControlStateColors(
                DualDexTheme.Color.accent, DualDexTheme.Color.accentPressed, DualDexTheme.Color.accent,
                DualDexTheme.Color.accentFocused, DualDexTheme.Color.surfaceDisabled, DualDexTheme.Color.accent
            )
            DualDexButtonStyle.SECONDARY -> ControlStateColors(
                DualDexTheme.Color.elevatedSurface, DualDexTheme.Color.surfacePressed, DualDexTheme.Color.surfaceSelected,
                DualDexTheme.Color.surfaceFocused, DualDexTheme.Color.surfaceDisabled, DualDexTheme.Color.border
            )
            DualDexButtonStyle.GHOST -> ControlStateColors(
                DualDexTheme.Color.transparent, DualDexTheme.Color.surfacePressed, DualDexTheme.Color.surfaceSelected,
                DualDexTheme.Color.surfaceFocused, DualDexTheme.Color.transparent, DualDexTheme.Color.transparent
            )
            DualDexButtonStyle.DESTRUCTIVE -> ControlStateColors(
                DualDexTheme.Color.danger, DualDexTheme.Color.dangerPressed, DualDexTheme.Color.danger,
                DualDexTheme.Color.dangerFocused, DualDexTheme.Color.surfaceDisabled, DualDexTheme.Color.danger
            )
        }
        return StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), roundedDrawable(context, colors.disabled, DualDexTheme.Radius.control, DualDexTheme.Color.border))
            addState(intArrayOf(android.R.attr.state_pressed), roundedDrawable(context, colors.pressed, DualDexTheme.Radius.control, colors.stroke))
            addState(intArrayOf(android.R.attr.state_focused), focusedDrawable(context, colors.focused))
            addState(intArrayOf(android.R.attr.state_selected), roundedDrawable(context, colors.selected, DualDexTheme.Radius.control, DualDexTheme.Color.accent, DualDexTheme.Control.defaultStroke))
            addState(intArrayOf(), roundedDrawable(context, if (selected) colors.selected else colors.normal, DualDexTheme.Radius.control, colors.stroke))
        }
    }

    /**
     * Controller focus: a bright ring with a dark inner line. The line keeps the ring visible on
     * fills of similar brightness (accent and danger buttons, coloured type chips).
     */
    private fun focusedDrawable(context: Context, fill: Int): Drawable {
        val radius = DualDexTheme.Radius.control
        val ring = context.dp(DualDexTheme.Control.focusRing)
        val line = ring + context.dp(DualDexTheme.Control.defaultStroke).coerceAtLeast(1)
        return LayerDrawable(arrayOf(
            roundedDrawable(context, DualDexTheme.Color.focusRing, radius),
            roundedDrawable(context, DualDexTheme.Color.background, radius),
            roundedDrawable(context, fill, radius)
        )).apply {
            setLayerInset(1, ring, ring, ring, ring)
            setLayerInset(2, line, line, line, line)
        }
    }

    /** The same focus ring as an overlay, for controls that keep their own background. */
    fun applyFocusRing(view: View) {
        val context = view.context
        val radius = DualDexTheme.Radius.control
        val ring = context.dp(DualDexTheme.Control.focusRing)
        view.foreground = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), LayerDrawable(arrayOf(
                roundedDrawable(context, DualDexTheme.Color.transparent, radius, DualDexTheme.Color.focusRing, DualDexTheme.Control.focusRing),
                roundedDrawable(context, DualDexTheme.Color.transparent, radius, DualDexTheme.Color.background)
            )).apply { setLayerInset(1, ring, ring, ring, ring) })
        }
    }

    internal fun roundedDrawable(
        context: Context,
        color: Int,
        radiusDp: Int,
        strokeColor: Int = DualDexTheme.Color.transparent,
        strokeDp: Int = DualDexTheme.Control.defaultStroke
    ) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = context.dp(radiusDp).toFloat()
        if (strokeColor != DualDexTheme.Color.transparent) {
            setStroke(context.dp(strokeDp), strokeColor)
        }
    }

    /** Integer GBA pixel step aligned to screen density (`>= 1`). */
    fun pixelSize(context: Context, baseDp: Int = 24): Int =
        PixelChromeMath.gbaPixelSize(baseDp, context.resources.displayMetrics.density).coerceAtLeast(2)

    /** Procedural multi-layered GBA staircase frame background. */
    fun pixelFrameBackground(
        context: Context,
        fillColor: Int = DualDexTheme.Color.surface,
        outerBorderColor: Int = DualDexTheme.Pixel.borderOuter,
        innerBorderColor: Int = DualDexTheme.Pixel.borderInner,
        highlightColor: Int = DualDexTheme.Pixel.bevelHighlight,
        shadowColor: Int = DualDexTheme.Pixel.bevelShadow,
        borderPixels: Int = 1,
        cornerSteps: IntArray = DualDexTheme.Pixel.cornerSteps,
        pixelSize: Int = pixelSize(context),
        topBandColor: Int? = null,
        splitRowPixels: Int? = null
    ): Drawable = PixelFrameDrawable(
        spec = PixelFrameSpec(
            layers = listOf(
                PixelFrameLayer(outerBorderColor, borderPixels),
                PixelFrameLayer(innerBorderColor, borderPixels)
            ),
            fillColor = fillColor,
            topBandColor = topBandColor,
            splitRowPixels = splitRowPixels,
            highlightColor = highlightColor,
            shadowColor = shadowColor,
            cornerSteps = cornerSteps
        ),
        pixelSize = pixelSize
    )

    /** Clean-room GBA pixel-framed card container. */
    fun pixelCard(
        context: Context,
        elevated: Boolean = false,
        accentHeader: Boolean = false
    ): LinearLayout {
        val fill = if (elevated) DualDexTheme.Color.elevatedSurface else DualDexTheme.Color.surface
        val pSize = pixelSize(context)
        val innerBorder = if (accentHeader) DualDexTheme.Color.accent else DualDexTheme.Pixel.borderInner
        val topBand = if (accentHeader) DualDexTheme.Color.surfaceSelected else null
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = pixelFrameBackground(
                context = context,
                fillColor = fill,
                innerBorderColor = innerBorder,
                pixelSize = pSize,
                topBandColor = topBand,
                splitRowPixels = if (accentHeader) 10 else null
            )
            val pad = context.dp(DualDexTheme.Spacing.standard)
            setPadding(pad, pad, pad, pad)
        }
    }

    /** Crisp 1-pixel offset drop-shadow for headings/labels on pixel panels. */
    fun applyPixelTextShadow(
        view: TextView,
        shadowColor: Int = DualDexTheme.Pixel.textShadow,
        offsetPx: Float = 1f
    ) {
        view.setShadowLayer(0.01f, offsetPx, offsetPx, shadowColor)
    }

    /** Device-styled text view with crisp 1-pixel drop shadow. */
    fun pixelText(
        context: Context,
        text: CharSequence,
        textSizeSp: Float = DualDexTheme.Type.body,
        color: Int = DualDexTheme.Color.textPrimary,
        shadowColor: Int = DualDexTheme.Pixel.textShadow,
        bold: Boolean = true
    ): TextView = TextView(context).apply {
        this.text = text
        setTextColor(color)
        textSize = textSizeSp
        typeface = if (bold) DualDexTheme.Type.device else Typeface.DEFAULT
        includeFontPadding = false
        applyPixelTextShadow(this, shadowColor, pixelSize(context, 16).toFloat().coerceAtLeast(1f))
    }

    /** Clean-room GBA pixel status badge (`PSN`, `PAR`, `SLP`, `FRZ`, `BRN`, `FNT`, etc.). */
    fun pixelStatusPill(context: Context, label: String): TextView {
        val style = PixelStatusPalette.forLabel(label)
        val pSize = pixelSize(context, 16)
        return TextView(context).apply {
            text = style.code
            setTextColor(style.textColor)
            textSize = DualDexTheme.Type.micro
            typeface = DualDexTheme.Type.device
            gravity = Gravity.CENTER
            includeFontPadding = false
            isSingleLine = true
            contentDescription = AccessibilityHelpers.statusDescription(label)
            background = PixelStatusPillDrawable(style, pSize)
            setPadding(
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(2),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(2)
            )
        }
    }

    /** Updates a [pixelStatusPill] in-place without allocating new views or drawables. */
    fun bindPixelStatusPill(pill: TextView, label: String) {
        val style = PixelStatusPalette.forLabel(label)
        if (pill.text != style.code) pill.text = style.code
        pill.setTextColor(style.textColor)
        pill.contentDescription = AccessibilityHelpers.statusDescription(label)
        (pill.background as? PixelStatusPillDrawable)?.setStatusStyle(style)
    }

    /** Procedural GBA pixel section banner with drop-shadow title and bevel divider rule. */
    fun pixelSectionBanner(
        context: Context,
        title: CharSequence,
        accentColor: Int = DualDexTheme.Color.accent
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val pip = View(context).apply {
            val pSize = pixelSize(context)
            background = PixelFrameDrawable(
                PixelFrameSpec(
                    layers = listOf(PixelFrameLayer(DualDexTheme.Pixel.borderOuter, 1)),
                    fillColor = accentColor,
                    cornerSteps = IntArray(0)
                ),
                pixelSize = pSize
            )
        }
        val p = pixelSize(context)
        row.addView(pip, LinearLayout.LayoutParams(p * 3, p * 4).apply {
            marginEnd = context.dp(DualDexTheme.Spacing.compact)
        })
        row.addView(
            pixelText(
                context = context,
                text = title,
                textSizeSp = DualDexTheme.Type.meta,
                color = accentColor
            ).apply { isAccessibilityHeading = true },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(
            pixelDivider(context),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, p * 2).apply {
                topMargin = context.dp(DualDexTheme.Spacing.tight)
            }
        )
    }

    /**
     * Re-scrolls the focused field into view whenever [container] shrinks, e.g. when the API 30+
     * IME insets resize the window after focus was already granted.
     */
    fun keepFocusedFieldVisibleOnShrink(container: View) {
        container.addOnLayoutChangeListener { view, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top >= oldBottom - oldTop) return@addOnLayoutChangeListener
            val focused = view.findFocus() as? EditText ?: return@addOnLayoutChangeListener
            focused.post {
                focused.requestRectangleOnScreen(android.graphics.Rect(0, 0, focused.width, focused.height), false)
            }
        }
    }

    /** Single-choice companion picker bound to the host display and view lifetime. */
    internal fun <T> showChoicePicker(
        owner: View,
        title: String,
        choices: List<T>,
        current: T,
        label: (T) -> String,
        onSelected: (T) -> Unit
    ) {
        showDialog(
            android.app.AlertDialog.Builder(owner.context)
                .setTitle(title)
                .setSingleChoiceItems(choices.map(label).toTypedArray(), choices.indexOf(current)) { dialog, index ->
                    dialog.dismiss()
                    onSelected(choices[index])
                }
                .setNegativeButton("Cancel", null),
            owner = owner
        )
    }

    /** Two-row stepped GBA bevel divider. */
    fun pixelDivider(context: Context): View = View(context).apply {
        background = PixelBevelDividerDrawable(pixelSize = pixelSize(context, 16))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Procedural GBA pixel HP bar view with `"HP"` tag and Gen 3 color bands. */
    fun pixelHpBar(context: Context, showLabel: Boolean = true): PixelHpBarView =
        PixelHpBarView(context, pixelSize = pixelSize(context, 24), showLabel = showLabel)
}

class DualDexNavigationItem(
    context: Context,
    @DrawableRes iconRes: Int,
    label: String,
    microLabel: String? = null,
    onClick: () -> Unit
) : LinearLayout(context) {
    private val icon = ImageView(context)
    private val labelView = TextView(context)
    private val microLabelView: TextView? = microLabel
        ?.takeIf { DualDexTheme.isNavigator }
        ?.let { DualDexComponents.microLabel(context, it).apply { gravity = Gravity.CENTER } }
    private var selectedStyle = false

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
        setPadding(context.dp(DualDexTheme.Spacing.tight), context.dp(DualDexTheme.Spacing.tight), context.dp(DualDexTheme.Spacing.tight), context.dp(DualDexTheme.Spacing.tight))
        isFocusable = true
        isFocusableInTouchMode = false
        isClickable = true
        contentDescription = label
        setOnClickListener { onClick() }

        microLabelView?.let {
            addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(2)
            })
        }
        icon.setImageResource(iconRes)
        addView(icon, LayoutParams(context.dp(DualDexTheme.Control.navigationIcon), context.dp(DualDexTheme.Control.navigationIcon)))
        labelView.apply {
            text = label
            textSize = DualDexTheme.Type.compact
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setPadding(0, context.dp(DualDexTheme.Spacing.tight / 2), 0, 0)
        }
        addView(labelView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        setSelectedState(false)
    }

    fun setSelectedState(selected: Boolean) {
        selectedStyle = selected
        isSelected = selected
        background = DualDexComponents.controlBackground(context, DualDexButtonStyle.GHOST, selected)
        applyContentColor()
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        applyContentColor()
    }

    private fun applyContentColor() {
        val color = when {
            !isEnabled -> DualDexTheme.Color.textDisabled
            selectedStyle -> DualDexTheme.Color.accent
            else -> DualDexTheme.Color.textSecondary
        }
        icon.setColorFilter(color, PorterDuff.Mode.SRC_IN)
        labelView.setTextColor(color)
        microLabelView?.setTextColor(color)
    }
}

/**
 * Segments per row so each is at least [minWidth] wide in [available] px: all [count] on one row
 * where they fit, otherwise the fewest rows with the segments spread evenly over them.
 */
internal fun segmentColumns(available: Int, count: Int, minWidth: Int): Int {
    if (count <= 1 || available >= count * minWidth) return count
    val perRow = (available / minWidth.coerceAtLeast(1)).coerceAtLeast(1)
    val rows = (count + perRow - 1) / perRow
    return (count + rows - 1) / rows
}

/** Equal-width segments on one row, wrapping onto more rows before any gets narrower than 48 dp. */
class DualDexSegmentedControl(
    context: Context,
    items: List<String>,
    initialIndex: Int = 0,
    private val onItemSelected: (Int) -> Unit
) : LinearLayout(context) {
    private val itemViews = ArrayList<TextView>()
    private var selectedIndex = initialIndex

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = DualDexComponents.roundedDrawable(
            context,
            DualDexTheme.Color.surface,
            DualDexTheme.Radius.control,
            DualDexTheme.Color.border
        )
        setPadding(context.dp(2), context.dp(2), context.dp(2), context.dp(2))

        items.forEachIndexed { index, title ->
            val tv = TextView(context).apply {
                text = title
                textSize = DualDexTheme.Type.compact
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
                setPadding(context.dp(DualDexTheme.Spacing.compact), 0, context.dp(DualDexTheme.Spacing.compact), 0)
                isFocusable = true
                isFocusableInTouchMode = false
                isClickable = true
                setOnClickListener {
                    setSelectedIndex(index)
                    onItemSelected(index)
                }
            }
            itemViews += tv
            addView(tv, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        applySelectionStyles()
    }

    fun setSelectedIndex(index: Int) {
        if (index in itemViews.indices && index != selectedIndex) {
            selectedIndex = index
            applySelectionStyles()
        }
    }

    fun getSelectedIndex(): Int = selectedIndex

    /** The segments take the clicks, so disabling the control must disable them too. */
    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        itemViews.forEach { it.isEnabled = enabled }
    }

    private fun columnsFor(width: Int) = segmentColumns(
        width - paddingLeft - paddingRight, itemViews.size, context.dp(DualDexTheme.Spacing.touchTarget)
    )

    // The weighted LinearLayout still handles the ordinary single row.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val columns = columnsFor(width)
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED || columns >= itemViews.size) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        var height = paddingTop + paddingBottom
        for (row in itemViews.chunked(columns)) {
            val cell = MeasureSpec.makeMeasureSpec((width - paddingLeft - paddingRight) / row.size, MeasureSpec.EXACTLY)
            row.forEach { it.measure(cell, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)) }
            val rowHeight = row.maxOf { it.measuredHeight }
            row.forEach { it.measure(cell, MeasureSpec.makeMeasureSpec(rowHeight, MeasureSpec.EXACTLY)) }
            height += rowHeight
        }
        setMeasuredDimension(width, resolveSize(height, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val columns = columnsFor(r - l)
        if (columns >= itemViews.size) {
            super.onLayout(changed, l, t, r, b)
            return
        }
        var y = paddingTop
        for (row in itemViews.chunked(columns)) {
            row.forEachIndexed { i, item ->
                val x = paddingLeft + i * item.measuredWidth
                item.layout(x, y, x + item.measuredWidth, y + item.measuredHeight)
            }
            y += row.first().measuredHeight
        }
    }

    private fun applySelectionStyles() {
        itemViews.forEachIndexed { index, tv ->
            val isSelected = index == selectedIndex
            tv.isSelected = isSelected
            tv.setTextColor(if (isSelected) DualDexTheme.Color.textPrimary else DualDexTheme.Color.textSecondary)
            tv.background = if (isSelected) {
                DualDexComponents.controlBackground(context, DualDexButtonStyle.SECONDARY, selected = true)
            } else {
                DualDexComponents.controlBackground(context, DualDexButtonStyle.GHOST, selected = false)
            }
        }
    }
}

/**
 * Segmented LCD-style meter (#133). Any non-zero value lights at least one segment, so a sliver
 * of HP never reads as empty. Pair it with a text value: the meter is never the only signal.
 */
class SegmentedMeterView(context: Context, private val segments: Int = 24) : View(context) {
    private val paint = android.graphics.Paint()
    private var fraction = 0f
    private var fillColor = DualDexTheme.Color.success

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setValue(current: Int, maximum: Int, color: Int) {
        val next = if (maximum > 0) (current.toFloat() / maximum).coerceIn(0f, 1f) else 0f
        if (next == fraction && color == fillColor) return
        fraction = next
        fillColor = color
        invalidate()
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        val gap = context.dp(2).toFloat().coerceAtLeast(1f)
        val segW = (width - gap * (segments - 1)) / segments
        if (segW <= 0f) return
        val lit = if (fraction > 0f) kotlin.math.ceil(fraction * segments).toInt().coerceAtLeast(1) else 0
        for (i in 0 until segments) {
            paint.color = if (i < lit) fillColor else DualDexTheme.Color.surfaceDisabled
            val x = i * (segW + gap)
            canvas.drawRect(x, 0f, x + segW, height.toFloat(), paint)
        }
    }
}
