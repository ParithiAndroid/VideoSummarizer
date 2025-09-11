package com.parithidb.videosummarizer

import android.content.Context
import android.media.*
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

object VideoSummarizer {

    private var voskModel: Model? = null

    /**
     * Initialize Vosk model. If not copied to internal storage yet, copy from assets/raw.
     *
     * @param context application context
     * @param assetModelName name of the model folder inside assets (e.g. "model-small-en-us-0.15")
     * @param listener callback for download/extraction progress
     */

    fun initFromJava(context: Context, modelPath: String, progressListener: ((Int) -> Unit)?) {
        CoroutineScope(Dispatchers.IO).launch {
            init(context, modelPath, progressListener ?: {})
        }
    }

    suspend fun init(
        context: Context,
        assetModelName: String,
        listener: (progress: Int) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        val modelDir = File(context.filesDir, assetModelName)
        if (!modelDir.exists()) {
            copyAssetsToInternalStorage(context, assetModelName, modelDir, listener)
        }
        voskModel = Model(modelDir.absolutePath)
    }

    /**
     * Transcribe a video to text using Vosk (offline).
     */

    fun transcribeVideoFromJava(
        context: Context,
        uri: Uri,
        callback: (String?) -> Unit
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val result = transcribeVideo(context, uri)
                withContext(Dispatchers.Main) {
                    callback(result)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    callback(null)
                }
            }
        }
    }


    suspend fun transcribeVideo(
        context: Context,
        videoUri: Uri
    ): String = withContext(Dispatchers.IO) {
        val audioFile = File(context.cacheDir, "temp_audio.wav")

        // Step 1: Extract Audio using MediaExtractor/MediaCodec
        extractAudio(context, videoUri, audioFile)

        // Step 2: Run Vosk STT
        runSTT(audioFile)
    }

    // -----------------------------
    // Internals
    // -----------------------------

    private fun copyAssetsToInternalStorage(
        context: Context,
        assetFolder: String,
        outDir: File,
        listener: (progress: Int) -> Unit
    ) {
        outDir.mkdirs()
        val assetManager = context.assets
        val files = assetManager.list(assetFolder) ?: return

        val totalFiles = files.size
        var copiedFiles = 0

        for (fileName in files) {
            val outFile = File(outDir, fileName)
            if (outFile.exists()) continue

            assetManager.open("$assetFolder/$fileName").use { inputStream ->
                FileOutputStream(outFile).use { outputStream ->
                    inputStream.copyTo(outputStream)
                }
            }

            copiedFiles++
            val progress = (copiedFiles * 100) / totalFiles
            listener(progress)
        }
    }

    private fun extractAudio(context: Context, videoUri: Uri, outputFile: File) {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, videoUri, null)

        // Find the first audio track
        val audioTrackIndex = (0 until extractor.trackCount)
            .firstOrNull { i ->
                extractor.getTrackFormat(i)
                    .getString(MediaFormat.KEY_MIME)
                    ?.startsWith("audio/") == true
            } ?: throw IllegalArgumentException("No audio track found in video")

        val format = extractor.getTrackFormat(audioTrackIndex)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        extractor.selectTrack(audioTrackIndex)

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val outputStream = FileOutputStream(outputFile)
        writeWavHeader(outputStream, 1, 16000) // mono, 16kHz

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
                            inputBufferIndex, 0, 0, 0,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM
                        )
                        sawInputEOS = true
                    } else {
                        codec.queueInputBuffer(
                            inputBufferIndex, 0, sampleSize,
                            extractor.sampleTime, 0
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
        header[0] = 'R'.code.toByte()
        header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte()
        header[3] = 'F'.code.toByte()
        header[8] = 'W'.code.toByte()
        header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte()
        header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte()
        header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte()
        header[15] = ' '.code.toByte()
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
        header[36] = 'd'.code.toByte()
        header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte()
        header[39] = 'a'.code.toByte()
        out.write(header)
    }

    private fun convertTo16Bit(byteArray: ByteArray): ByteArray {
        // For now just return raw PCM (assuming already PCM16)
        return byteArray
    }

    private fun runSTT(audioFile: File): String {
        val model = voskModel ?: throw IllegalStateException("Vosk model not initialized")
        val recognizer = Recognizer(model, 16000.0f)
        val bytes = audioFile.readBytes()

        recognizer.acceptWaveForm(bytes, bytes.size)
        val result = recognizer.finalResult

        Log.d("VideoSummarizer", result)
        return result
    }
}
