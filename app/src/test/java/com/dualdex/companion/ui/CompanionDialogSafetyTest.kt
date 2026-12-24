package com.dualdex.companion.ui

import com.dualdex.emulator.InputOwnershipRouter
import com.dualdex.emulator.InputOwnershipState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * #178 structural guard. Companion views can live in the Display 1 `CompanionPresentation`, where a
 * raw `Dialog.show()` throws "Window type mismatch" and kills the shared emulator process, and where
 * a dialog that bypasses [DualDexComponents.showDialog] never enters the DIALOG input-ownership
 * state. Every companion dialog must therefore route through the shared helpers.
 */
class CompanionDialogSafetyTest {

    // ---- Real source tree ------------------------------------------------------------------

    @Test
    fun companionSourcesRouteEveryDialogThroughSharedHelpers() {
        val files = scannedFiles()
        val violations = files.flatMap { file ->
            DialogSafetyScanner.scan(file.name, file.readText()).map { "${file.path}:$it" }
        }
        if (violations.isNotEmpty()) {
            fail("Unsafe companion dialog/popup usage (#178); use DualDexComponents.showDialog/confirm/" +
                "showChoicePicker:\n" + violations.joinToString("\n"))
        }
    }

    @Test
    fun scanCoversTheCompanionTreeAndKnownDialogCallers() {
        val names = scannedFiles().map { it.name }.toSet()
        for (required in listOf(
            "DualDexComponents.kt", "CompanionPresentation.kt", "CalcTabScreenView.kt", "CheatsScreenView.kt",
            "SettingsScreenView.kt", "PartyScreenView.kt", "DocsScreenView.kt", "MapScreenView.kt",
            "AppUpdater.kt", "HnsCoverageFactory.kt", "ChampionsCompanionScreenView.kt"
        )) {
            assertTrue("scan must include $required", required in names)
        }
    }

    @Test
    fun sharedHelpersExistWithExactlyOneRawShow() {
        val source = companionRoot().resolve("ui/DualDexComponents.kt").readText()
        val code = DialogSafetyScanner.stripCommentsAndStrings(source)
        for (signature in listOf("fun showDialog(", "fun confirm(", "fun <T> showChoicePicker(")) {
            assertTrue("missing helper $signature", code.contains(signature))
        }
        val body = DialogSafetyScanner.functionBody(code, "fun showDialog(")
            ?: throw AssertionError("showDialog body not found")
        assertEquals("showDialog must own the single raw dialog.show()", 1,
            Regex("""\bdialog\.show\s*\(\s*\)""").findAll(body).count())
    }

    /** Pins the show/dismiss/cancel/exception symmetry that keeps the DIALOG state from leaking. */
    @Test
    fun showDialogKeepsVisibilityCallbacksSymmetric() {
        val code = DialogSafetyScanner.stripCommentsAndStrings(
            companionRoot().resolve("ui/DualDexComponents.kt").readText()
        )
        val body = DialogSafetyScanner.functionBody(code, "fun showDialog(")
            ?: throw AssertionError("showDialog body not found")
        fun at(token: String): Int = body.indexOf(token).also { assertTrue("showDialog lost `$token`", it >= 0) }

        // A detached owner is refused before any window work or visibility callback.
        val guard = at("mayShowForOwner(owner?.isAttachedToWindow)")
        val setType = at("setType(")
        val dismissListener = at("dialog.setOnDismissListener")
        val show = at("dialog.show()")
        val shownCallback = at("observer?.invoke(dialog, true)")
        assertTrue(guard < setType && setType < show)
        // Cancel, Back, button taps, and owner detach all end in dismiss; its listener is installed
        // before show() and is the only place the false callback is reported.
        assertTrue(dismissListener < show)
        val hiddenCallback = at("observer?.invoke(dialog, false)")
        assertTrue(dismissListener < hiddenCallback && hiddenCallback < show)
        // The true callback only follows a successful show(); a throwing show() reports neither.
        assertTrue(show < shownCallback)
        val catchBlock = body.substring(at("catch ("), shownCallback)
        assertTrue(catchBlock.contains("removeOnAttachStateChangeListener") && catchBlock.contains("throw"))
        // Owner detach dismisses the dialog.
        val detach = body.substring(at("onViewDetachedFromWindow"), dismissListener)
        assertTrue(detach.contains("dialog.dismiss()"))
    }

    @Test
    fun detachedOwnersAreNeverShownButUnboundAndAttachedOnesAre() {
        assertTrue(DualDexComponents.mayShowForOwner(null))
        assertTrue(DualDexComponents.mayShowForOwner(true))
        assertFalse(DualDexComponents.mayShowForOwner(false))
    }

    @Test
    fun openDialogOutranksEveryOtherInputOwner() {
        assertEquals(InputOwnershipState.DIALOG, InputOwnershipRouter.stateFor(null, dialog = true, modal = true))
        assertEquals(InputOwnershipState.DIALOG, InputOwnershipRouter.stateFor(null, dialog = true, modal = false))
        assertEquals(InputOwnershipState.MODAL_OVERLAY, InputOwnershipRouter.stateFor(null, dialog = false, modal = true))
        assertEquals(InputOwnershipState.GAME, InputOwnershipRouter.stateFor(null, dialog = false, modal = false))
    }

    // ---- Scanner self-tests ----------------------------------------------------------------

    @Test
    fun scannerRejectsRawDialogsAndPopups() {
        val unsafe = mapOf(
            "raw builder show" to "fun a() { AlertDialog.Builder(ctx).show() }",
            "multi-line builder show" to "fun a() {\n AlertDialog.Builder(ctx)\n  .setTitle(\"x\")\n  .show()\n}",
            "create then show" to "fun a() { AlertDialog.Builder(ctx).create().show() }",
            "qualified builder show" to "fun a() { android.app.AlertDialog.Builder(ctx).setMessage(\"m\").show() }",
            "raw Dialog" to "fun a() { Dialog(ctx).show() }",
            "raw AlertDialog subclass" to "class X : AlertDialog(ctx)",
            "popup window" to "fun a() { PopupWindow(view, 1, 1).showAsDropDown(anchor) }",
            "popup at location" to "fun a() { popup.showAtLocation(root, 0, 0, 0) }",
            "popup menu" to "fun a() { PopupMenu(ctx, anchor).show() }",
            "list popup" to "val p = ListPopupWindow(ctx)",
            "spinner" to "val s = Spinner(ctx)",
            "spinner import" to "import android.widget.Spinner",
            "bottom sheet" to "val d = BottomSheetDialog(ctx)",
            "dialog fragment" to "class F : DialogFragment()",
            "appcompat dialog" to "val b = androidx.appcompat.app.AlertDialog.Builder(ctx)",
            "window manager" to "val wm = ctx.getSystemService(Context.WINDOW_SERVICE)",
            "edit text error popup" to "fun a() { field.error = msg }",
            "builder never routed" to "fun a() { val b = AlertDialog.Builder(ctx); b.create() }",
            "show on helper result" to "fun a() { DualDexComponents.showDialog(AlertDialog.Builder(ctx)).show() }",
            "unqualified local showDialog" to "fun a() { showDialog(AlertDialog.Builder(ctx)) }",
            "code inside string template" to "val s = \"\${AlertDialog.Builder(ctx).show()}\"",
        )
        for ((label, source) in unsafe) {
            assertTrue("scanner must reject $label", DialogSafetyScanner.scan("Sample.kt", source).isNotEmpty())
        }
        assertTrue(DialogSafetyScanner.scan("Other.kt", "val a = AutoCompleteTextView(ctx)").isNotEmpty())
    }

    @Test
    fun scannerPermitsToastsCommentsStringsAndHelpers() {
        val safe = mapOf(
            "toast" to "fun a() { Toast.makeText(ctx, \"x\", Toast.LENGTH_SHORT).show() }",
            "multi-line qualified toast" to
                "fun a() {\n android.widget.Toast.makeText(\n  ctx,\n  if (x) \"a\" else \"b\",\n  Toast.LENGTH_LONG\n ).show()\n}",
            "line comment" to "// AlertDialog.Builder(ctx).show() and Spinner(ctx)\nval x = 1",
            "nested block comment" to "/* PopupWindow /* nested Spinner(ctx) */ Dialog(ctx).show() */ val x = 1",
            "kdoc" to "/** Never use a raw `Dialog(` or PopupWindow here. */ fun a() = Unit",
            "string" to "val s = \"Spinner(ctx).show() PopupWindow\"",
            "raw string" to "val s = \"\"\"AlertDialog.Builder(ctx).show()\"\"\"",
            "char literal quote" to "val q = '\"'; val s = \"ok\"",
            "helper call" to
                "fun a() { DualDexComponents.showDialog(\n AlertDialog.Builder(ctx)\n  .setTitle(\"x\"),\n owner = this\n) }",
            "local builder routed" to
                "fun a() {\n val builder = AlertDialog.Builder(context)\n builder.setTitle(\"x\")\n DualDexComponents.showDialog(builder, owner = this)\n}",
            "confirm" to "fun a() { DualDexComponents.confirm(ctx, \"t\", \"m\", \"Go\", owner = this) { } }",
            "picker" to "fun a() { DualDexComponents.showChoicePicker(this, \"t\", xs, x, { it }) { } }",
            "error comparison" to "val failed = res.error == ECHO_FAILURE",
            "identifier containing Spinner" to "val weatherSpinnerless = 1",
        )
        for ((label, source) in safe) {
            assertEquals("scanner must permit $label", emptyList<String>(), DialogSafetyScanner.scan("Sample.kt", source))
        }
        assertEquals(emptyList<String>(),
            DialogSafetyScanner.scan(AUTOCOMPLETE_ALLOWED_FILE, "val a = AutoCompleteTextView(ctx)"))
    }

    @Test
    fun strippingKeepsCodeAndLineNumbers() {
        val stripped = DialogSafetyScanner.stripCommentsAndStrings(
            "val a = \"x\${f(\")\")}y\" // c\n/* a\n b */ Dialog(ctx)"
        )
        assertTrue(stripped.contains("f("))
        assertFalse(stripped.contains("// c"))
        assertEquals(2, stripped.count { it == '\n' })
        assertEquals(listOf("3: raw dialog construction `Dialog(`"),
            DialogSafetyScanner.scan("Sample.kt", "val a = \"x\${f(\")\")}y\" // c\n/* a\n b */ Dialog(ctx)"))
    }

    // ---- Source resolution -------------------------------------------------------------------

    private fun moduleDir(): File {
        val candidates = listOf(File("."), File("app"))
        return candidates.firstOrNull { File(it, "src/main/java/com/dualdex/companion").isDirectory }
            ?: throw AssertionError("cannot locate app/src/main/java/com/dualdex/companion from ${File(".").absolutePath}")
    }

    private fun companionRoot(): File = File(moduleDir(), "src/main/java/com/dualdex/companion")

    private fun scannedFiles(): List<File> {
        val module = moduleDir()
        // The Champions companion is hosted by the same shell but lives in its own package.
        val tree = listOf(companionRoot(), File(module, "src/main/java/com/dualdex/champions"))
            .flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
        assertTrue("companion tree has no Kotlin sources; the scan would pass vacuously", tree.size >= 20)
        // Companion-reachable dialog callers outside the package: Library update prompt and the
        // debug-only H&S coverage confirmation rendered in Settings.
        val extra = listOf("src/main/java/com/dualdex/library/AppUpdater.kt",
            "src/debug/java/com/dualdex/coverage/HnsCoverageFactory.kt").map { File(module, it) }
        extra.forEach { assertTrue("missing companion-reachable source ${it.path}", it.isFile) }
        return (tree + extra).sortedBy { it.path }
    }

    companion object {
        /** Its suggestion dropdown is a sub-window of the hosting window, which window contexts accept. */
        const val AUTOCOMPLETE_ALLOWED_FILE = "CalcTabScreenView.kt"
        const val HELPER_FILE = "DualDexComponents.kt"
    }
}

/** Comment/string-aware scanner for raw dialog, popup, and spinner usage in companion Kotlin. */
internal object DialogSafetyScanner {
    private data class Rule(val pattern: Regex, val message: String)

    private val bannedApis = listOf(
        Rule(Regex("""\b(PopupWindow|ListPopupWindow|PopupMenu|Spinner|AppCompatSpinner|BottomSheetDialog|BottomSheetDialogFragment|DialogFragment|MultiAutoCompleteTextView)\b"""),
            "banned popup/dialog API"),
        Rule(Regex("""\b(Dialog|AlertDialog|AppCompatDialog|ProgressDialog|DatePickerDialog|TimePickerDialog|CharacterPickerDialog)\s*\("""),
            "raw dialog construction"),
        Rule(Regex("""\.(showAsDropDown|showAtLocation)\s*\("""), "raw popup show"),
        Rule(Regex("""androidx\.appcompat\.app\.AlertDialog|MaterialAlertDialogBuilder"""), "AppCompat/Material dialog builder"),
        Rule(Regex("""\bWINDOW_SERVICE\b|\bWindowManager::class\b|\bwindowManager\s*\.\s*addView\b"""), "direct WindowManager window"),
        Rule(Regex("""\.error\s*=(?!=)|\.setError\s*\("""), "EditText error popup"),
    )
    private val autocomplete = Regex("""\bAutoCompleteTextView\b""")
    private val builder = Regex("""(?:android\.app\.)?\bAlertDialog\s*\.\s*Builder\s*\(""")
    private val show = Regex("""\??\.\s*show\s*\(\s*\)""")
    private val toastReceiver = Regex("""^(?:android\.widget\.)?Toast\s*\.\s*makeText\s*\(""")

    /** Returns `"<line>: <message>"` for every unsafe use in [source]. */
    fun scan(fileName: String, source: String): List<String> {
        val code = stripCommentsAndStrings(source)
        val helperFile = fileName == CompanionDialogSafetyTest.HELPER_FILE
        val out = mutableListOf<Pair<Int, String>>()
        fun report(index: Int, message: String) { out += index to message }

        for (rule in bannedApis) rule.pattern.findAll(code).forEach { report(it.range.first, "${rule.message} `${it.value.trim()}`") }
        if (fileName != CompanionDialogSafetyTest.AUTOCOMPLETE_ALLOWED_FILE) {
            autocomplete.findAll(code).forEach { report(it.range.first, "AutoCompleteTextView outside the audited Calc picker") }
        }

        // Approved routing: the argument list of DualDexComponents.showDialog (unqualified only
        // inside the helper file itself, where confirm/showChoicePicker delegate to it).
        val callPattern = if (helperFile) Regex("""(?<![\w.])(?:DualDexComponents\s*\.\s*)?showDialog\s*\(|\bDualDexComponents\s*\.\s*showDialog\s*\(""")
            else Regex("""\bDualDexComponents\s*\.\s*showDialog\s*\(""")
        val routed = callPattern.findAll(code).mapNotNull { m ->
            val open = m.range.last
            matching(code, open)?.let { open..it }
        }.toList()
        if (!helperFile) {
            Regex("""(?<![\w.])showDialog\s*\(""").findAll(code).forEach { report(it.range.first, "unqualified showDialog(") }
        }
        val declaration = if (helperFile) functionRange(code, "fun showDialog(") else null

        for (m in builder.findAll(code)) {
            val at = m.range.first
            if (routed.any { at in it }) continue
            val local = Regex("""\bval\s+(\w+)\s*=\s*$""").find(code.substring(0, at))?.groupValues?.get(1)
            val passed = local != null && routed.any { r ->
                Regex("""^\s*${Regex.escape(local)}\b""").containsMatchIn(code.substring(r.first + 1, r.last))
            }
            if (!passed) report(at, "AlertDialog.Builder not routed through DualDexComponents.showDialog")
        }

        for (m in show.findAll(code)) {
            val at = m.range.first
            if (declaration != null && at in declaration) continue
            val receiver = receiverBefore(code, at)
            if (toastReceiver.containsMatchIn(receiver)) continue
            report(at, "raw .show() on `${receiver.take(60)}`")
        }
        return out.sortedBy { it.first }.distinct().map { (index, message) -> "${lineOf(code, index)}: $message" }
    }

    /** Replaces comments and string/char literal text with spaces; template `${...}` code is kept. */
    fun stripCommentsAndStrings(source: String): String = Stripper(source).run()

    private class Stripper(private val s: String) {
        private val out = StringBuilder(s.length)
        private var i = 0

        fun run(): String {
            code(stopAtBrace = false)
            return out.toString()
        }

        /** Newlines survive so reported line numbers match the original source. */
        private fun blank() {
            out.append(if (s[i] == '\n') '\n' else ' ')
            i++
        }

        private fun keep(count: Int = 1) {
            out.append(s, i, i + count)
            i += count
        }

        private fun code(stopAtBrace: Boolean) {
            var depth = 0
            while (i < s.length) {
                val c = s[i]
                when {
                    s.startsWith("//", i) -> while (i < s.length && s[i] != '\n') blank()
                    s.startsWith("/*", i) -> blockComment()
                    s.startsWith("\"\"\"", i) -> { keep(3); string(raw = true) }
                    c == '"' -> { keep(); string(raw = false) }
                    c == '\'' -> charLiteral()
                    stopAtBrace && c == '{' -> { depth++; keep() }
                    stopAtBrace && c == '}' -> { if (depth == 0) return; depth--; keep() }
                    else -> keep()
                }
            }
        }

        /** Kotlin block comments nest. */
        private fun blockComment() {
            var nesting = 0
            do {
                when {
                    s.startsWith("/*", i) -> { nesting++; blank(); blank() }
                    s.startsWith("*/", i) -> { nesting--; blank(); blank() }
                    else -> blank()
                }
            } while (nesting > 0 && i < s.length)
        }

        private fun charLiteral() {
            keep()
            while (i < s.length && s[i] != '\'' && s[i] != '\n') {
                if (s[i] == '\\' && i + 1 < s.length) blank()
                blank()
            }
            if (i < s.length && s[i] == '\'') keep()
        }

        private fun string(raw: Boolean) {
            while (i < s.length) {
                when {
                    raw && s.startsWith("\"\"\"", i) -> {
                        while (i + 3 < s.length && s[i + 3] == '"') blank()
                        keep(3)
                        return
                    }
                    !raw && s[i] == '"' -> { keep(); return }
                    !raw && s[i] == '\\' && i + 1 < s.length -> { blank(); blank() }
                    s.startsWith("\${", i) -> {
                        keep(2)
                        code(stopAtBrace = true)
                        if (i < s.length) keep()
                    }
                    else -> blank()
                }
            }
        }
    }

    /** Text of the `{...}` body of the first function whose declaration starts with [signature]. */
    fun functionBody(code: String, signature: String): String? =
        functionRange(code, signature)?.let { code.substring(it.first, it.last + 1) }

    private fun functionRange(code: String, signature: String): IntRange? {
        val start = code.indexOf(signature).takeIf { it >= 0 } ?: return null
        val params = matching(code, start + signature.length - 1) ?: return null
        val open = code.indexOf('{', params).takeIf { it >= 0 } ?: return null
        val close = matching(code, open) ?: return null
        return open..close
    }

    /** Index of the bracket closing the `(` or `{` at [open], or null when unbalanced. */
    private fun matching(code: String, open: Int): Int? {
        val o = code[open]
        val c = if (o == '(') ')' else '}'
        var depth = 0
        for (k in open until code.length) {
            if (code[k] == o) depth++ else if (code[k] == c && --depth == 0) return k
        }
        return null
    }

    /** The dotted call chain ending just before [dot], e.g. `Toast.makeText(...)` for `.show()`. */
    private fun receiverBefore(code: String, dot: Int): String {
        var k = dot - 1
        while (true) {
            while (k >= 0 && code[k].isWhitespace()) k--
            if (k >= 0 && code[k] == '?') k--
            while (k >= 0 && code[k].isWhitespace()) k--
            while (k >= 0 && code[k] == ')') {
                var depth = 0
                while (k >= 0) {
                    if (code[k] == ')') depth++ else if (code[k] == '(' && --depth == 0) break
                    k--
                }
                k--
                while (k >= 0 && code[k].isWhitespace()) k--
            }
            while (k >= 0 && (code[k].isLetterOrDigit() || code[k] == '_')) k--
            var j = k
            while (j >= 0 && code[j].isWhitespace()) j--
            if (j >= 0 && code[j] == '.') { k = j - 1; continue }
            return code.substring(k + 1, dot).replace(Regex("""\s+"""), " ").trim()
        }
    }

    private fun lineOf(code: String, index: Int) = code.substring(0, index).count { it == '\n' } + 1
}
