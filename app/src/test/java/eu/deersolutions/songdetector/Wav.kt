package eu.deersolutions.songdetector

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

object Wav {
    /** Minimální čtečka WAV: PCM 16/24/32 bit nebo float 32 bit, libovolný počet kanálů → mono. */
    fun read(f: File): Pair<FloatArray, Int> {
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        require(b.getInt(0) == 0x46464952 && b.getInt(8) == 0x45564157) { "Soubor není WAV" }
        var pos = 12
        var fmt = 0; var ch = 0; var sr = 0; var bits = 0
        while (pos + 8 <= b.limit()) {
            val id = b.getInt(pos); val size = b.getInt(pos + 4); val body = pos + 8
            when (id) {
                0x20746d66 -> { // "fmt "
                    fmt = b.getShort(body).toInt() and 0xffff
                    ch = b.getShort(body + 2).toInt()
                    sr = b.getInt(body + 4)
                    bits = b.getShort(body + 14).toInt()
                    if (fmt == 0xFFFE) fmt = b.getShort(body + 24).toInt() and 0xffff // WAVE_FORMAT_EXTENSIBLE
                }
                0x61746164 -> { // "data"
                    val bytesPer = bits / 8
                    val len = minOf(size, b.limit() - body)
                    val frames = len / (bytesPer * ch)
                    val out = FloatArray(frames)
                    var p = body
                    for (i in 0 until frames) {
                        var s = 0f
                        repeat(ch) {
                            s += when {
                                fmt == 3 && bits == 32 -> b.getFloat(p)
                                bits == 16 -> b.getShort(p) / 32768f
                                bits == 24 -> ((b.get(p).toInt() and 0xff) or
                                    ((b.get(p + 1).toInt() and 0xff) shl 8) or
                                    (b.get(p + 2).toInt() shl 16)) / 8388608f
                                bits == 32 -> b.getInt(p) / 2147483648f
                                else -> error("Nepodporovaný WAV: $bits bit")
                            }
                            p += bytesPer
                        }
                        out[i] = s / ch
                    }
                    return out to sr
                }
            }
            pos = body + size + (size and 1)
        }
        error("WAV neobsahuje data")
    }
}
