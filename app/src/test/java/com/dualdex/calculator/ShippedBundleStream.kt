package com.dualdex.calculator

import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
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
     * `JSONObject(line)` ignores whatever follows the object, and its getters accept `"true"`.
     */
    fun parseAnswer(line: String): JSONObject? = try {
        val tokener = JSONTokener(line)
        (tokener.nextValue() as? JSONObject)
            // nextClean() reports the end as NUL, so a NUL in the line itself must not pass for it.
            ?.takeIf { tokener.nextClean() == '\u0000' && '\u0000' !in line && it.opt("success") is Boolean }
    } catch (e: JSONException) {
        null
    }
}
