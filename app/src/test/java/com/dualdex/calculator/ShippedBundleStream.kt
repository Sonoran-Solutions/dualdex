package com.dualdex.calculator

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.util.regex.Pattern
import kotlin.concurrent.thread

/** Runs serialized production requests through the shipped H&S bundle in one Node process, in bounded memory. */
internal object ShippedBundleStream {
    /**
     * Sends [requests] one line at a time from a writer thread, which is also where the sequence is
     * evaluated, while the calling thread hands each answer to [onAnswer] with its request's index.
     * Neither side is ever collected. Returns the number of answers; the caller checks it.
     */
    fun run(root: File, requests: Sequence<String>, onAnswer: (Int, JSONObject) -> Unit): Int {
        val process = ProcessBuilder("node", File(root, "tools/calc-bundler/run_production_request.js").path,
            File(root, "app/src/main/assets/calc_bundle.js").path, "--ndjson").redirectErrorStream(true).start()
        var writeFailure: Throwable? = null
        val writer = thread(name = "bundle-requests") {
            try {
                process.outputStream.bufferedWriter().use { out ->
                    for (request in requests) {
                        require('\n' !in request) { "a request must be one line" }
                        out.write(request)
                        out.write("\n")
                    }
                }
            } catch (e: Throwable) {
                writeFailure = e
            }
        }
        try {
            var answers = 0
            process.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    // stderr is merged in, so a crashed engine reports itself here.
                    val answer = checkNotNull(parseAnswer(line)) { "engine output after $answers answers: ${line.take(500)}" }
                    onAnswer(answers++, answer)
                }
            }
            val exit = process.waitFor()
            writer.join()
            writeFailure?.let { throw IllegalStateException("sending requests failed after $answers answers", it) }
            check(exit == 0) { "engine exited with $exit after $answers answers" }
            return answers
        } finally {
            process.destroy()
            writer.join()
        }
    }

    /**
     * [line] as an answer, or null unless it is exactly one JSON object with a Boolean `success`.
     * org.json also reads unquoted text, `TRUE`, trailing commas and trailing garbage, so [StrictJson] goes first.
     */
    fun parseAnswer(line: String): JSONObject? = try {
        if (StrictJson(line).isObject()) JSONObject(line).takeIf { it.opt("success") is Boolean } else null
    } catch (e: JSONException) {
        null
    }
}

/** Accepts exactly the RFC 8259 grammar. Every function consumes what it accepts and returns false otherwise. */
private class StrictJson(private val text: String) {
    private var at = 0

    /** True when [text] is one object, with nothing but JSON whitespace around it. */
    fun isObject(): Boolean {
        space()
        if (text.getOrNull(at) != '{' || !value()) return false
        space()
        return at == text.length
    }

    private fun value(): Boolean = when (text.getOrNull(at)) {
        '{' -> list('}') { string() && separator(':') && value() }
        '[' -> list(']') { value() }
        '"' -> string()
        't' -> word("true")
        'f' -> word("false")
        'n' -> word("null")
        else -> number()
    }

    /** Comma-separated [item]s from the opening bracket at [at] through [close]. */
    private fun list(close: Char, item: () -> Boolean): Boolean {
        at++
        space()
        if (take(close)) return true
        do {
            if (!item()) return false
        } while (separator(','))
        return take(close)
    }

    private fun string(): Boolean {
        if (!take('"')) return false
        while (at < text.length) {
            val c = text[at++]
            when {
                c == '"' -> return true
                c < ' ' -> return false
                c == '\\' -> {
                    val escape = text.getOrNull(at++) ?: return false
                    if (escape == 'u') {
                        repeat(4) { if (text.getOrNull(at++) !in HEX) return false }
                    } else if (escape !in "\"\\/bfnrt") return false
                }
            }
        }
        return false
    }

    private fun number(): Boolean {
        val match = NUMBER.matcher(text).region(at, text.length)
        return match.lookingAt().also { if (it) at = match.end() }
    }

    private fun word(word: String): Boolean = text.startsWith(word, at).also { if (it) at += word.length }
    private fun take(c: Char): Boolean = (text.getOrNull(at) == c).also { if (it) at++ }
    private fun separator(c: Char): Boolean {
        space()
        return take(c).also { space() }
    }
    private fun space() {
        while (text.getOrNull(at) in SPACE) at++
    }

    private companion object {
        val SPACE = setOf<Char?>(' ', '\t', '\n', '\r')
        val HEX = (('0'..'9') + ('a'..'f') + ('A'..'F')).toSet<Char?>()
        val NUMBER: Pattern = Pattern.compile("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")
    }
}
