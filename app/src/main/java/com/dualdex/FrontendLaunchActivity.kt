package com.dualdex

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.dualdex.emulator.storage.UserFacingErrorMapper
import com.dualdex.library.FrontendLaunch
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileNotFoundException

/**
 * Launch target for frontends (ES-DE, Cocoon, iiSU, Daijisho). Exported with no intent filter so
 * DualDex never shows up twice in "Open with"; frontends address it by component name.
 *
 * A thin trampoline: it resolves (and if needed copies) the ROM, hands the readable path to the
 * single [MainActivity] instance, and finishes. MainActivity is the only core owner, so a frontend
 * launch can never run a second activity against the process-wide core and save manager. Back in
 * MainActivity after a frontend launch moves the task to the back, which returns to the frontend.
 * See docs/FRONTEND_LAUNCH.md.
 */
class FrontendLaunchActivity : AppCompatActivity() {

    private val copies by lazy { ViewModelProvider(this)[FrontendCopyViewModel::class.java] }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Decided before observing: the collector below may consume a cached result synchronously.
        val shouldLaunchFromIntent = FrontendLaunchPolicy.shouldResolveLaunchIntent(
            hasSavedState = savedInstanceState != null,
            stateBeforeObserving = copies.state.value
        )
        // A copy outlives the activity instance that started it, so every instance observes it.
        lifecycleScope.launch {
            copies.state.collect { state ->
                when (state) {
                    is CopyState.Ready -> {
                        copies.consume(state)
                        playRom(state.file, state.title)
                    }
                    is CopyState.Failed -> {
                        copies.consume(state)
                        reportCopyFailure(state.error)
                    }
                    CopyState.Idle, is CopyState.InProgress -> Unit
                }
            }
        }
        // Recreated mid-copy: the surviving copy delivers above. Recreated with nothing in flight
        // (the process died): resolve the intent again rather than strand a blank task.
        if (shouldLaunchFromIntent && !isFinishing) launchFrom(intent)
    }

    /** Forwards a readable ROM file to the owning activity (a path, not a file:// Uri, which StrictMode rejects). */
    private fun playRom(file: File, title: String) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(EXTRA_ROM_PATH, file.absolutePath)
                .putExtra(EXTRA_TITLE, title)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        finishAndRemoveTask()
    }

    private fun reportCopyFailure(error: Throwable) {
        Log.w("DualDex", "Frontend ROM copy failed: ${error.message}", error)
        val userMessage = UserFacingErrorMapper.fromThrowable(
            error,
            UserFacingErrorMapper.ErrorOperation.FRONTEND_LAUNCH,
            isLocalCachePath = error is FrontendLaunch.CacheWriteException
        )
        Toast.makeText(this, userMessage, Toast.LENGTH_LONG).show()
        finishAndRemoveTask()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        launchFrom(intent)
    }

    private fun launchFrom(intent: Intent) {
        @Suppress("DEPRECATION")
        val extras = intent.extras?.let { b -> b.keySet().associateWith { b.get(it) } }.orEmpty()
        val reference = FrontendLaunch.romReference(intent.dataString, extras)
        if (reference == null) {
            Toast.makeText(this, "No ROM was passed by the frontend", Toast.LENGTH_LONG).show()
            finishAndRemoveTask()
            return
        }
        val name = FrontendLaunch.displayName(reference)
        val title = name.substringBeforeLast('.')
        val realPath = FrontendLaunch.filesystemPath(reference)?.let(::File)?.takeIf { it.isFile && it.canRead() }
        if (realPath != null) {
            playRom(realPath, title)
            return
        }
        // Not a readable path (content:// or a path we lack permission for): copy once, then play.
        // The copy runs in the retained view model, so it captures only application-scoped objects.
        val source = FrontendLaunch.filesystemPath(reference)?.let { Uri.fromFile(File(it)) } ?: Uri.parse(reference)
        val resolver = applicationContext.contentResolver
        val target = File(File(applicationContext.filesDir, "frontend_roms"), name)
        copies.startCopy(reference, title) {
            val length = try {
                resolver.openAssetFileDescriptor(source, "r")?.use { it.length } ?: -1L
            } catch (e: SecurityException) {
                throw FrontendLaunch.SourceOpenException(e)
            } catch (e: FileNotFoundException) {
                throw FrontendLaunch.SourceOpenException(e)
            }
            FrontendLaunch.copyIfChanged(
                openSource = {
                    resolver.openInputStream(source)
                        ?: throw FileNotFoundException("Frontend ROM stream returned null")
                },
                sourceLength = length,
                target = target
            )
            target
        }
    }

    companion object {
        const val EXTRA_ROM_PATH = "com.dualdex.extra.FRONTEND_ROM_PATH"
        const val EXTRA_TITLE = "com.dualdex.extra.FRONTEND_TITLE"
    }
}
