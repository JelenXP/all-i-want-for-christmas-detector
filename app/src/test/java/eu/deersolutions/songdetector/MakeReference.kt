package eu.deersolutions.songdetector

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream

/**
 * Vytvoří otisk skladby (reference.bin) a šablonu úvodních zvonků (intro.bin) z WAV souboru.
 * Spouští se přes tools/make-reference.ps1 (bez parametru refInput se přeskočí).
 * Používá stejný kód jako aplikace, takže hashe jsou konzistentní.
 */
class MakeReference {

    @Test
    fun build() {
        val input = System.getProperty("refInput")
        assumeTrue("refInput není zadán", !input.isNullOrBlank())
        val output = File(System.getProperty("refOutput")!!)

        val (pcm, sr) = Wav.read(File(input!!))
        val x = Resampler.resample(pcm, sr, Config.SR)
        // augment = false: doplnění o dozvuk zlepšilo jen úvod (ten teď pokrývají zvonky)
        // a přidalo náhodné shody, takže by musel jít nahoru práh pro zbytek skladby
        val lms = RefBuilder.landmarks(x, augment = false)
        check(lms.isNotEmpty()) { "Nahrávka neobsahuje žádné otisky" }

        output.parentFile.mkdirs()
        ReferenceStore.write(FileOutputStream(output), lms)
        println("Otisk: ${lms.size} hashů, ${x.size / Config.SR} s → $output")

        val bells = RefBuilder.bells(x)
        val bellsFile = File(output.parentFile, Config.BELLS_ASSET)
        bells.write(FileOutputStream(bellsFile))
        println("Zvonky: ${bells.bins.size} tónů (" +
            bells.bins.joinToString { "${(it * 15.625).toInt()}" } + " Hz), ${bells.cells.size} buněk → $bellsFile")

        val chroma = RefBuilder.chroma(x)
        chroma.write(FileOutputStream(File(output.parentFile, Config.CHROMA_ASSET)))
        println("Chroma: ${chroma.cells.size} buněk")

        // Kontrola: 2s úryvky přímo z nahrávky musí najít samy sebe na správném místě.
        val (ref, _) = ReferenceStore.read(output.inputStream())
        val matcher = Matcher(ref)
        println("Kontrola úryvků (začátek → skóre, nalezená pozice):")
        for (startS in listOf(0, 1, 2, 3, 5, 8, 12, 20, 30, 60, 120)) {
            val from = startS * Config.SR
            if (from + Config.WINDOW > x.size) break
            val m = matcher.match(Fingerprinter.landmarks(x.copyOfRange(from, from + Config.WINDOW)))
            println("  %3d s → %4d, %d s".format(startS, m.score, m.positionSeconds))
        }
    }
}
