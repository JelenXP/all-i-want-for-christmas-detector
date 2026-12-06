# Song Detector

English | [Česky](README.cs.md)

An Android app for a December game: it listens for one song, *All I Want for Christmas Is You*,
through the microphone and vibrates and sends a notification as soon as it hears it.
The goal is to catch the opening bells before the singing starts.

Recognition runs on the phone. The APK contains only fingerprints of the song
(`app/src/main/assets/*.bin`, numbers), not the recording itself. The app uses the internet only when opened:
it asks the public GitHub API for the latest release and, if it is newer, offers to download the APK.
The user confirms the installation. The check can be turned off with the **Check for updates** switch;
then the app does not connect anywhere. All network code is in `Updater.kt`.

The UI is in English and Czech. On Android 13+ the language can be picked per app in the system settings.

## Download

The ready APK is in [Releases](https://github.com/JelenXP/all-i-want-for-christmas-detector/releases).
Android and antivirus apps (e.g. AVG) warn when installing outside a store; the app needs the microphone
and runs in the background.

## Build and install

```powershell
.\gradlew.bat assembleDebug
```

APK: `app\build\outputs\apk\debug\app-debug.apk`. Install it with `adb install` or copy it to the phone.
Gradle needs a JDK, for example the one bundled with Android Studio (`C:\Program Files\Android\Android Studio\jbr`).

On the phone: open the app, tap **Start listening**, allow the microphone and notifications and tap
**Allow running in the background**. On Xiaomi, Samsung and Huawei you also need to allow autostart manually
(see dontkillmyapp.com). After a phone restart, start listening again from the app.

## How it recognizes the song

1. Microphone at 16 kHz, source `UNPROCESSED` or `VOICE_RECOGNITION`, so without noise suppression that would cut the music.
2. Every 0.256 s a spectrogram of the last 2 s is computed. Each band's mean is subtracted, which removes
   the microphone's coloring and steady noise. Then peaks are found and pairs of peaks become hashes.
3. New hashes vote for a time offset against the recording. Votes are summed over the last ~3 s,
   so while the song plays the evidence piles up on one offset, while random matches from noise spread out.
4. The alarm fires at score ≥ 10 anywhere in the song, or ≥ 8 when the match points into the first 20 s.
   Only a small fraction of random matches lands in the intro, so a lower threshold is enough there.
5. The opening bells have their own detector (`Bells.kt`, template `intro.bin`). It follows 24 bell tones from the intro
   and compares when each of them sounds against the recording. Reverb smears a tone but does not move it,
   so the bells are recognized even with echo after ~1 s. The alarm fires at correlation ≥ 0.6.
6. Harmonic detector (`Chroma.kt`, `chroma.bin`): energy in 36 pitches per octave every 128 ms.
   It compares the last ~5 s with the whole recording at speeds 0.8×–1.35× (pitches shifted, time stretched),
   so it also catches sped-up and slowed-down versions. It is recomputed once a second. Alarm at correlation ≥ 0.66;
   the user's threshold never lowers it, because the margin over other music is small (max 0.58).
7. When the phone itself plays the song (switch "Mute the phone…"):
   - `MediaWatcher` (notification access) watches what players play (Spotify, YouTube…)
     and pauses the song by its title before it starts.
   - `ScreenWatcher` (accessibility service) reads visible text on Instagram, TikTok, Facebook, YouTube and in browsers.
     Reels show the music title at the bottom. When found, it mutes media and restores the sound after you scroll away.
   - Microphone: when it catches the song while the phone is playing something, it mutes media.
   - Optional screen recording (`AudioPlaybackCapture`, audio only): recognizes the song even without a title, in about 1 s.
     While recording, Android hides notifications, so it is off by default.

## Measured on a simulated bad microphone

The `Evaluate` test plays the song through a 300–3400 Hz phone band, room reverb (RT60 0.5 s),
low volume and pink noise. Thresholds are set 3 points above the highest score of the negative samples:
noise, the song reversed, other bells and 10 minutes of other music.

Time from the start of the song to the alarm, by signal-to-noise ratio (SNR):

| Where the song starts | SNR +30 dB | +15 dB | +5 dB | 0 dB |
|---|---|---|---|---|
| intro (0–3 s), median | 1.1 s | 1.1 s | 1.4 s | 7.3 s |
| middle (30–200 s), median | 0.9 s | 1.4 s | 1.9 s | 2.4 s |

Audio taken directly from the phone (no microphone, other music before the song): intro median 0.9 s, middle 0.6 s
(variant `bell+clean`).

Sped-up and slowed-down versions 0.85×, 0.9×, 1.12×, 1.2×, 1.27×: all caught by the harmonic detector (45/45),
median 5.2 s (variant `bell+chroma`). The fingerprint alone tolerates only ~1 % speed change.
Summing the evidence of all detectors (instead of taking the maximum) was tried and did not speed anything up.

Threshold for your surroundings: while listening, the app records the highest match level while the song was not playing
(counted only after a minute without a hit) and after 2 h of listening suggests threshold = highest random match + 3.

The simulation is not a real room. Check the threshold on the phone: `adb logcat -s SongDetector`
prints the scores and the chart in the app shows the match as a percentage of the threshold.

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "*Evaluate*" -PevalSong=song16k.wav -PevalNeg=other-music.wav -PevalVariants=bell+chroma
```

Due to a Gradle bug, tests cannot run in a path with non-ASCII characters. Copy the project elsewhere for a manual run;
the script below does that by itself.

## Releasing a new version

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`, commit and push.
2. `.\tools\release.ps1 "what's new"`: builds a signed APK and creates the GitHub Release `v<version>`.

The signing key and passwords are in `keystore.properties` (not in git). Without the same key the app cannot be
updated, only uninstalled and installed again, so back the key up.

## New fingerprint (after changing parameters in `Config.kt`)

```powershell
.\tools\make-reference.ps1 "C:\path\All I Want For Christmas Is You.mp3"
```

MP3 and other formats are converted with ffmpeg, either from PATH or from the Python package `imageio-ffmpeg`.

## Limitations

- The fingerprint and the bells only recognize this studio recording. The harmonic detector may also catch a cover
  or remix, a live performance less likely.
- While a call or another app uses the microphone, listening pauses.
- The green microphone dot and the persistent notification are required and cannot be hidden.
- Capturing the phone's audio needs screen recording consent every time listening starts.
  Apps that forbid capture are missing from it; those are only caught by the microphone when they play through the speaker.
  With headphones and without screen recording, muting does not trigger.

## License

GPL-3.0, see [LICENSE](LICENSE).
