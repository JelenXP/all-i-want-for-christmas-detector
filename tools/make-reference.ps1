# Vytvoří otisk skladby (reference.bin) a šablonu úvodních zvonků (intro.bin) ze souboru s nahrávkou.
# Použití:  .\tools\make-reference.ps1 "C:\Hudba\All I Want for Christmas Is You.mp3"
# WAV funguje přímo, ostatní formáty (MP3, M4A, FLAC…) se převedou přes ffmpeg.
# Otisk obsahuje jen čísla (hashe a časy), ne zvuk.
param([Parameter(Mandatory = $true)][string]$Song)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$song = (Resolve-Path -LiteralPath $Song).Path

# 1) převod na WAV 16 kHz mono
if ([IO.Path]::GetExtension($song) -ieq '.wav') {
    $wav = $song
} else {
    $ffmpeg = (Get-Command ffmpeg -ErrorAction SilentlyContinue).Source
    if (-not $ffmpeg) {
        # ffmpeg přibalený v Python balíčku imageio-ffmpeg (pip install imageio-ffmpeg)
        try { $ffmpeg = & python -c "import imageio_ffmpeg; print(imageio_ffmpeg.get_ffmpeg_exe())" 2>$null } catch { }
    }
    if (-not $ffmpeg) {
        throw "Chybí ffmpeg. Nainstaluj ho (winget install Gyan.FFmpeg) nebo převeď skladbu do WAV."
    }
    $wav = Join-Path $env:TEMP 'songdetector-reference.wav'
    & $ffmpeg -y -loglevel error -i $song -ac 1 -ar 16000 -sample_fmt s16 $wav
    if ($LASTEXITCODE -ne 0) { throw "ffmpeg selhal" }
}

# Gradle potřebuje JDK (s javac), ne jen JRE; jinak použít JDK z Android Studia
if (-not $env:JAVA_HOME -or -not (Test-Path (Join-Path $env:JAVA_HOME 'bin\javac.exe'))) {
    $jbr = 'C:\Program Files\Android\Android Studio\jbr'
    if (Test-Path $jbr) { $env:JAVA_HOME = $jbr }
}

# 2) Gradle testy neumí běžet v cestě s diakritikou → sestavit v kopii s ASCII cestou
$work = $root
if ($root -match '[^\x00-\x7F]') {
    $work = Join-Path $env:TEMP 'songdetector-build'
    Write-Host "Cesta obsahuje diakritiku, otisk vytvářím v kopii: $work"
    robocopy $root $work /MIR /XD build .gradle .idea /NFL /NDL /NJH /NJS /NP | Out-Null
    if ($LASTEXITCODE -ge 8) { throw "Kopírování projektu selhalo" }
}

Push-Location $work
$ErrorActionPreference = 'Continue' # Gradle píše průběh na stderr; to není chyba
try {
    & .\gradlew.bat ":app:testDebugUnitTest" --tests "*MakeReference*" "-PrefInput=$wav" --console=plain
    if ($LASTEXITCODE -ne 0) { throw "Vytvoření otisku selhalo" }
} finally {
    Pop-Location
}

$assets = 'app\src\main\assets'
if ($work -ne $root) {
    foreach ($f in 'reference.bin', 'intro.bin', 'chroma.bin') {
        Copy-Item (Join-Path $work "$assets\$f") (Join-Path $root "$assets\$f") -Force
    }
}
Write-Host "Hotovo: $assets\reference.bin, intro.bin a chroma.bin. Teď sestav aplikaci: .\gradlew.bat assembleDebug"
