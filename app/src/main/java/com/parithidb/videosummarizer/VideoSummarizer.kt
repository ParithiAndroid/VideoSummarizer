@file:JvmName("VideoSummarizer")

package com.parithidb.videosummarizer

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.media.*
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.FloatBuffer

object VideoSummarizer {

    private var ortSession: OrtSession? = null
    private var ortEnv: OrtEnvironment? = null

    @JvmStatic
    fun initFromJava(
        context: Context,
        modelAssetPath: String,
        progressListener: ((Int) -> Unit)? = null
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            init(context, modelAssetPath, progressListener ?: {})
        }
    }

    suspend fun init(context: Context, modelAssetPath: String, listener: (Int) -> Unit) =
        withContext(Dispatchers.IO) {
            // Copy model from assets to internal storage
            val modelFile = File(context.filesDir, "whisper_model.onnx")
            if (!modelFile.exists()) {
                context.assets.open(modelAssetPath).use { input ->
                    FileOutputStream(modelFile).use { output ->
                        input.copyTo(output)
                    }
                }
                listener(100)
            }

            // Initialize ONNX Runtime
            ortEnv = OrtEnvironment.getEnvironment()
            ortSession = ortEnv!!.createSession(modelFile.absolutePath, OrtSession.SessionOptions())
        }

    @RequiresApi(Build.VERSION_CODES.N)
    @JvmStatic
    fun transcribeVideoFromJava(
        context: Context,
        videoUri: Uri,
        callback: java.util.function.Function<String?, Void>
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val transcript = transcribeVideo(context, videoUri)
                withContext(Dispatchers.Main) {
                    callback.apply(transcript)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    callback.apply(null)
                }
            }
        }
    }

    suspend fun transcribeVideo(context: Context, videoUri: Uri): String =
        withContext(Dispatchers.IO) {
            // Extract audio to WAV
            val audioFile = File(context.cacheDir, "temp_audio.wav")
            extractAudio(context, videoUri, audioFile)

            // Run ONNX Whisper
            return@withContext runWhisper(audioFile)
        }

    // -----------------------------
    // Audio Extraction (existing code)
    // -----------------------------
    private fun extractAudio(context: Context, videoUri: Uri, outputFile: File) {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, videoUri, null)

        val audioTrackIndex = (0 until extractor.trackCount)
            .firstOrNull { i ->
                extractor.getTrackFormat(i)
                    .getString(MediaFormat.KEY_MIME)
                    ?.startsWith("audio/") == true
            } ?: throw IllegalArgumentException("No audio track found")

        val format = extractor.getTrackFormat(audioTrackIndex)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        extractor.selectTrack(audioTrackIndex)

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val outputStream = FileOutputStream(outputFile)
        writeWavHeader(outputStream, 1, 16000)

        val bufferInfo = MediaCodec.BufferInfo()
        var sawInputEOS = false
        var sawOutputEOS = false

        while (!sawOutputEOS) {
            if (!sawInputEOS) {
                val inputBufferIndex = codec.dequeueInputBuffer(10000)
                if (inputBufferIndex >= 0) {
                    val inputBuffer = codec.getInputBuffer(inputBufferIndex)!!
                    val sampleSize = extractor.readSampleData(inputBuffer, 0)

                    if (sampleSize < 0) {
                        codec.queueInputBuffer(
                            inputBufferIndex,
                            0,
                            0,
                            0,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM
                        )
                        sawInputEOS = true
                    } else {
                        codec.queueInputBuffer(
                            inputBufferIndex,
                            0,
                            sampleSize,
                            extractor.sampleTime,
                            0
                        )
                        extractor.advance()
                    }
                }
            }

            val outputBufferIndex = codec.dequeueOutputBuffer(bufferInfo, 10000)
            if (outputBufferIndex >= 0) {
                val outputBuffer = codec.getOutputBuffer(outputBufferIndex)!!
                val chunk = ByteArray(bufferInfo.size)
                outputBuffer.get(chunk)
                outputBuffer.clear()
                val pcm16 = convertTo16Bit(chunk)
                outputStream.write(pcm16)

                codec.releaseOutputBuffer(outputBufferIndex, false)

                if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    sawOutputEOS = true
                }
            }
        }

        codec.stop()
        codec.release()
        extractor.release()
        outputStream.close()
    }

    private fun writeWavHeader(out: FileOutputStream, channels: Int, sampleRate: Int) {
        val header = ByteArray(44)
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        header[16] = 16
        header[20] = 1
        header[22] = channels.toByte()
        header[24] = (sampleRate and 0xff).toByte()
        header[25] = ((sampleRate shr 8) and 0xff).toByte()
        header[26] = ((sampleRate shr 16) and 0xff).toByte()
        header[27] = ((sampleRate shr 24) and 0xff).toByte()
        val byteRate = sampleRate * channels * 2
        header[28] = (byteRate and 0xff).toByte()
        header[29] = ((byteRate shr 8) and 0xff).toByte()
        header[30] = ((byteRate shr 16) and 0xff).toByte()
        header[31] = ((byteRate shr 24) and 0xff).toByte()
        val blockAlign = (channels * 2).toShort()
        header[32] = (blockAlign.toInt() and 0xff).toByte()
        header[33] = ((blockAlign.toInt() shr 8) and 0xff).toByte()
        header[34] = 16
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        out.write(header)
    }

    private fun convertTo16Bit(byteArray: ByteArray): ByteArray = byteArray

    // -----------------------------
    // Whisper ONNX Inference
    // -----------------------------
    private fun runWhisper(audioFile: File): String {
        val session =
            ortSession ?: throw IllegalStateException("ONNX Whisper model not initialized")

        // 1. Load audio as FloatArray (normalized -1.0 to 1.0)
        val audioData = wavToFloatArray(audioFile)

        // 2. Prepare ONNX input
        val shape = longArrayOf(1, audioData.size.toLong())
        val buffer = FloatBuffer.wrap(audioData)
        val inputTensor = OnnxTensor.createTensor(ortEnv, buffer, shape)

        // 3. Run model
        val results = session.run(mapOf("input_audio" to inputTensor))
        val output = results[0].value as Array<FloatArray> // shape depends on the model

        // 4. Convert logits to text (simplified, real Whisper decoding is more complex)
        val transcript = simpleArgMaxDecode(output)

        return transcript
    }

    private fun wavToFloatArray(file: File): FloatArray {
        val bytes = file.readBytes()
        val audio = FloatArray((bytes.size - 44) / 2) // skip WAV header, 16-bit PCM
        var idx = 0
        for (i in 44 until bytes.size step 2) {
            val sample = (bytes[i].toInt() or (bytes[i + 1].toInt() shl 8)).toShort()
            audio[idx++] = sample / 32768.0f
        }
        return audio
    }

    private fun simpleArgMaxDecode(logits: Array<FloatArray>): String {
        // Very simple decoding: pick max at each timestep → map to char
        // For production, use a proper Whisper tokenizer
        val sb = StringBuilder()
        for (frame in logits) {
            val maxIdx = frame.indices.maxByOrNull { frame[it] } ?: 0
            sb.append((maxIdx + 97).toChar()) // crude mapping: 0 -> 'a', 1 -> 'b'
        }
        return sb.toString()
    }
}
