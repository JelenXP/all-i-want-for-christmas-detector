package eu.deersolutions.songdetector

object Config {
    const val SONG_TITLE = "All I Want for Christmas Is You"
    const val REFERENCE_ASSET = "reference.bin"
    const val BELLS_ASSET = "intro.bin"
    const val CHROMA_ASSET = "chroma.bin"

    // --- signál (pevné, mění formát otisku) ---
    const val SR = 16_000              // vzorkovací frekvence
    const val FFT_SIZE = 1024          // 64 ms
    const val HOP = 256                // 16 ms
    const val WINDOW = 125 * HOP       // analyzované okno, 2 s
    const val STEP = 16 * HOP          // posun okna, 0,256 s; násobek HOP, aby snímky sedly na stejnou mřížku
    const val FRAME_S = HOP.toFloat() / SR

    // --- otisk (var jen kvůli ladění v testech; po změně je nutné znovu vytvořit reference.bin) ---
    var MIN_BIN = 19                   // ~300 Hz  (bin = 15,625 Hz), pod tím je u telefonu hlavně šum
    var MAX_BIN = 320                  // ~5 kHz
    var PEAK_T = 6                     // okolí lokálního maxima v čase (±96 ms); řidší špičky = méně náhodných shod
    var PEAK_F = 12                    // okolí lokálního maxima ve frekvenci (biny)
    var PEAK_ABOVE_MEAN = 1.5f         // o kolik (ln výkonu) nad průměrem snímku
    var MAX_PEAKS_PER_FRAME = 4
    var WHITEN = true                  // odečíst průměr každého pásma → potlačí zabarvení mikrofonu a stálý šum
    var WHITEN_RADIUS = 62             // ±1 s

    var FAN_OUT = 8                    // párů na kotvu; víc párů = víc šancí, že některý přežije šum a dozvuk
    var TARGET_DT_MIN = 1
    var TARGET_DT_MAX = 40             // ~0,64 s, musí být ≤ 63 (6 bitů)
    var TARGET_DF = 64

    // --- varianty rychlosti (zrychlené / zpomalené verze z Instagramu a TikToku) ---
    /** Varianta k má v otisku časy posunuté o k × VARIANT_FRAMES, takže se hlasy různých rychlostí nemíchají. */
    const val VARIANT_FRAMES = 1 shl 16
    /** Rychlosti, pro které MakeReference vytváří otisk; skutečně použité se ukládají do reference.bin. */
    var BUILD_SPEEDS = floatArrayOf(1f)

    // --- rozhodování ---
    var OFFSET_TOLERANCE = 1           // sčítat hlasy i sousedních offsetů (±16 ms)
    var EVIDENCE_STEPS = 12            // kolik posledních kroků (≈ 3 s) se sčítá do skóre
    var MIN_MATCHES = 10               // práh poplachu (shoda kdekoli ve skladbě); změřeno testem Evaluate
    var INTRO_FOCUS_S = 20             // úvod: sem padne jen malý zlomek náhodných shod…
    var MIN_MATCHES_INTRO = 8          // …proto pro něj stačí nižší práh

    // --- detektor úvodních zvonků ---
    var BELLS_ENABLED = true
    var BELL_THRESHOLD = 0.6f          // korelace průběhu zvonků s šablonou; nejvyšší negativum v testu Evaluate bylo 0,51
    var BELL_MIN_CELLS = 16            // nejkratší porovnávaný úsek (16 × 64 ms ≈ 1 s)
    const val BELL_BANDS = 24          // kolik tónů ze zvonků sledovat
    const val BELL_INTRO_S = 6.5f      // délka úvodu se samotnými zvonky v nahrávce

    // --- harmonický detektor (chroma), i pro zrychlené/zpomalené verze ---
    var CHROMA_ENABLED = true
    var CHROMA_THRESHOLD = 0.66f       // průměrná korelace buněk; jiná hudba v testu max 0,58, zrychlené verze 0,66–0,83
    var CHROMA_WINDOW = 40             // porovnávaný úsek v buňkách po 128 ms (≈ 5 s)
    var CHROMA_EVAL_CELLS = 8          // přepočet každých 8 buněk (≈ 1 s), šetří baterii
    /** Rychlosti 0,8×–1,35× po 2 %. */
    var CHROMA_SPEEDS = generateSequence(0.8f) { it * 1.02f }.takeWhile { it <= 1.36f }.toList().toFloatArray()

    const val SILENCE_RMS = 0.0002f    // ~ -74 dBFS; pod tím se nepočítá. Nízko, protože úvodní zvonky bývají v mikrofonu velmi tiché
    const val COOLDOWN_MS = 4 * 60_000L // délka skladby, ať neupozorňuje víckrát na jedno přehrání
    const val INTRO_END_S = 50         // do kolikáté sekundy nahrávky počítat nález jako „úvod“
}
