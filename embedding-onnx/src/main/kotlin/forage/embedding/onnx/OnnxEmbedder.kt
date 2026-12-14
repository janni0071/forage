package forage.embedding.onnx

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import forage.core.embedding.Embedder
import forage.core.embedding.Vectors
import java.nio.LongBuffer

/** Sentence embeddings with ONNX Runtime: tokenize, run the transformer, mean-pool, normalise. */
class OnnxEmbedder(private val spec: ModelSpec, files: ModelFiles.Local) : Embedder {
    override val modelId = spec.id
    override val dimensions = spec.dimensions

    private val env = quietEnvironment()
    private val session = env.createSession(files.model.toString(), OrtSession.SessionOptions())
    // Plain Kotlin, so the same tokenization runs on Android; tested token for token against the reference library.
    private val tokenizer = UnigramTokenizer.load(files.tokenizer.toFile())

    override fun embed(texts: List<String>): List<FloatArray> {
        if (texts.isEmpty()) return emptyList()
        val encodings = texts.map { tokenizer.encode(it, spec.maxTokens) }
        // Padded to the longest text in the batch, with the padding masked out.
        val length = encodings.maxOf { it.size }
        val shape = longArrayOf(texts.size.toLong(), length.toLong())
        val ids = LongArray(texts.size * length) { tokenizer.padId.toLong() }
        val mask = LongArray(texts.size * length)
        encodings.forEachIndexed { row, e ->
            for (t in e.indices) {
                ids[row * length + t] = e[t].toLong()
                mask[row * length + t] = 1
            }
        }

        val inputs = HashMap<String, OnnxTensor>()
        try {
            inputs["input_ids"] = OnnxTensor.createTensor(env, LongBuffer.wrap(ids), shape)
            inputs["attention_mask"] = OnnxTensor.createTensor(env, LongBuffer.wrap(mask), shape)
            // BERT-style exports also ask for segment ids, which are all zero for single texts.
            if ("token_type_ids" in session.inputNames) {
                inputs["token_type_ids"] = OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(ids.size)), shape)
            }
            session.run(inputs).use { output ->
                @Suppress("UNCHECKED_CAST")
                val hidden = output[0].value as Array<Array<FloatArray>>   // [batch][token][dimension]
                return hidden.mapIndexed { row, tokens -> meanPool(tokens, mask, row * length) }
            }
        } finally {
            inputs.values.forEach { it.close() }
        }
    }

    /** Average the token vectors, ignoring padding. */
    private fun meanPool(tokens: Array<FloatArray>, mask: LongArray, offset: Int): FloatArray {
        val sum = FloatArray(dimensions)
        var count = 0
        for (t in tokens.indices) {
            if (mask[offset + t] == 0L) continue
            count++
            val vector = tokens[t]
            for (d in 0 until dimensions) sum[d] += vector[d]
        }
        if (count > 0) for (d in 0 until dimensions) sum[d] /= count
        return Vectors.normalize(sum)
    }

    override fun close() {
        session.close()
    }
}

/**
 * ONNX Runtime with its telemetry off. Its official builds report to Microsoft (1DS,
 * mobile.events.data.microsoft.com, with a device ID it stores) on Linux and Android too, and
 * Forage sends nothing anywhere but to the sites it reads. Switched off as soon as the runtime is
 * there; [ORT_DISABLE_TELEMETRY], set before it loads where the platform allows that (Android),
 * keeps it from starting at all.
 */
fun quietEnvironment(): OrtEnvironment = OrtEnvironment.getEnvironment().also { env ->
    runCatching { env.setTelemetry(false) }
}

/** The environment variable ONNX Runtime reads to keep its telemetry off from the start. */
const val ORT_DISABLE_TELEMETRY = "ORT_DISABLE_TELEMETRY"

