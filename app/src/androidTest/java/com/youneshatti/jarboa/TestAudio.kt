package com.youneshatti.jarboa

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Valid mono PCM for emulator tests. It does not depend on a host microphone. */
internal fun File.writeTestAudio() {
    val sampleRate = 8_000
    val dataSize = sampleRate * 2 * 8
    val wav = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray()).putInt(36 + dataSize)
        .put("WAVEfmt ".toByteArray()).putInt(16)
        .putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * 2)
        .putShort(2).putShort(16)
        .put("data".toByteArray()).putInt(dataSize)
    writeBytes(wav.array())
}
