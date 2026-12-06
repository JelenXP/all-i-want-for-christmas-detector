# Vydá novou verzi na GitHub Releases: sestaví podepsané APK a nahraje ho.
# Nejdřív zvyš versionCode a versionName v app/build.gradle.kts a změny commitni a pushni.
# Použití:  .\tools\release.ps1 "Co je nového (krátce)"
param([string]$Notes = "")

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

if (-not (Test-Path 'keystore.properties')) { throw "Chybí keystore.properties s podpisovým klíčem." }
if (-not $env:JAVA_HOME -or -not (Test-Path (Join-Path $env:JAVA_HOME 'bin\javac.exe'))) {
    $jbr = 'C:\Program Files\Android\Android Studio\jbr'
    if (Test-Path $jbr) { $env:JAVA_HOME = $jbr }
}

$version = (Select-String -Path 'app\build.gradle.kts' -Pattern 'versionName = "([^"]+)"').Matches[0].Groups[1].Value
$tag = "v$version"

$ErrorActionPreference = 'Continue' # Gradle píše průběh na stderr
& .\gradlew.bat assembleRelease --console=plain
if ($LASTEXITCODE -ne 0) { throw "Sestavení selhalo" }
$ErrorActionPreference = 'Stop'

$apk = Join-Path $env:TEMP "song-detector-$version.apk"
Copy-Item 'app\build\outputs\apk\release\app-release.apk' $apk -Force
if (-not $Notes) { $Notes = "Song Detector $version" }
# poznámky přes soubor: PowerShell 5.1 jinak rozbije uvozovky a víc řádků v argumentu
$notesFile = Join-Path $env:TEMP "song-detector-notes.md"
[IO.File]::WriteAllText($notesFile, $Notes, (New-Object Text.UTF8Encoding $false))
gh release create $tag $apk --title "Song Detector $version" --notes-file $notesFile
if ($LASTEXITCODE -ne 0) { throw "Vytvoření vydání selhalo" }
Write-Host "Vydáno $tag. Aplikace ho nabídne při příštím otevření."
