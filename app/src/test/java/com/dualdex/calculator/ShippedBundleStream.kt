package com.dualdex.calculator

import java.io.File
import kotlin.concurrent.thread

/** Runs serialized production requests through the shipped H&S bundle in one Node process, in bounded memory. */
internal object ShippedBundleStream {
    /**
     * Sends [requests] one line at a time from a writer thread, which is also where the sequence is
     * evaluated, while the calling thread hands each answer to [onAnswer] with its request's index.
     * Neither side is ever collected. Returns the number of answers; the caller checks it.
     */
    fun run(root: File, requests: Sequence<String>, onAnswer: (Int, String) -> Unit): Int {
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
                    check(line.startsWith("{")) { "engine output after $answers answers: ${line.take(500)}" }
                    onAnswer(answers++, line)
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
}
