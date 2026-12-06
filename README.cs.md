# Song Detector

[English](README.md) | Česky

Android aplikace pro prosincovou hru: hlídá mikrofonem jednu skladbu,
*All I Want for Christmas Is You*, a jakmile ji zachytí, zavibruje a pošle notifikaci.
Cílem je chytit už úvodní zvonky, ještě než začne zpěv.

Rozhraní je anglicky a česky; na Androidu 13+ jde jazyk aplikace vybrat v nastavení systému.

Rozpoznávání běží lokálně. V APK jsou jen otisky skladby
(`app/src/main/assets/*.bin`, čísla), ne samotná nahrávka. Internet aplikace používá jen při otevření:
zeptá se veřejného API GitHubu na nejnovější vydání, a když je novější, nabídne stažení APK.
Instalaci potvrzuje uživatel sám. Kontrolu jde v aplikaci vypnout přepínačem **Kontrolovat aktualizace**;
pak se aplikace nikam nepřipojuje. Veškerá síťová komunikace je v `Updater.kt`.

## Stažení

Hotové APK je v [Releases](https://github.com/JelenXP/all-i-want-for-christmas-detector/releases). Při instalaci mimo obchod
Android i antivir (např. AVG) varují; aplikace potřebuje mikrofon a běží na pozadí.

## Sestavení a instalace

```powershell
.\gradlew.bat assembleDebug
```

APK: `app\build\outputs\apk\debug\app-debug.apk`. Nainstaluj ho přes `adb install` nebo zkopíruj do telefonu.
Gradle potřebuje JDK, třeba to z Android Studia (`C:\Program Files\Android\Android Studio\jbr`).

V telefonu: otevřít aplikaci, **Začít hlídat**, povolit mikrofon a notifikace a klepnout na
**Povolit běh na pozadí**. Na Xiaomi, Samsungu a Huaweii je navíc potřeba ručně povolit autostart
(viz dontkillmyapp.com). Po restartu telefonu je nutné hlídání znovu spustit z aplikace.

## Jak to rozpoznává

1. Mikrofon 16 kHz, zdroj `UNPROCESSED` nebo `VOICE_RECOGNITION`, tedy bez potlačení šumu, které by hudbu ořezalo.
2. Každých 0,256 s se z posledních 2 s spočítá spektrogram. Od každého pásma se odečte jeho průměr,
   čímž se potlačí zabarvení mikrofonu a stálý hluk. Pak se najdou špičky a z jejich dvojic se udělají hashe.
3. Nové hashe hlasují pro časový posun vůči nahrávce. Hlasy se sčítají za poslední ~3 s,
   takže když skladba hraje, důkaz se hromadí na jednom posunu, zatímco náhodné shody z hluku se rozprostřou.
4. Poplach nastane při skóre ≥ 10 kdekoli ve skladbě, nebo ≥ 8, když shoda míří do prvních 20 s.
   Do úvodu padne jen malý zlomek náhodných shod, proto pro něj stačí nižší práh.
5. Úvodní zvonky hlídá zvláštní detektor (`Bells.kt`, šablona `intro.bin`). Sleduje 24 tónů zvonků z úvodu
   a porovnává, kdy který z nich zní, s nahrávkou. Dozvuk tón rozmaže, ale neposune, takže zvonky pozná
   i v ozvěně už po ~1 s. Poplach nastane při korelaci ≥ 0,6.
6. Harmonický detektor (`Chroma.kt`, `chroma.bin`): energie ve 36 výškách tónu v oktávě po 128 ms.
   Posledních ~5 s porovnává s celou nahrávkou pro rychlosti 0,8×–1,35× (výšky se posunou, čas natáhne),
   takže pozná i zrychlené a zpomalené verze. Přepočítává se jednou za sekundu. Poplach při korelaci ≥ 0,66;
   jeho práh se uživatelským prahem nesnižuje, protože rezerva nad jinou hudbou je malá (max 0,58).
7. Když skladbu hraje sám telefon (přepínač „Ztlumit telefon…“):
   - `MediaWatcher` (přístup k notifikacím) sleduje, co hrají přehrávače (Spotify, YouTube…),
     a skladbu podle názvu pozastaví dřív, než začne hrát.
   - `ScreenWatcher` (služba přístupnosti) čte viditelný text na Instagramu, TikToku, Facebooku a YouTube.
     U reelsů je dole název hudby. Když ho najde, ztlumí média a po odscrollování zvuk vrátí.
   - Mikrofon: když skladbu chytí a telefon zrovna něco přehrává, ztlumí média.
   - Volitelně záznam obrazovky (`AudioPlaybackCapture`, jen zvuk): pozná skladbu i bez názvu, zhruba do 1 s.
     Během záznamu ale Android skrývá notifikace, proto je ve výchozím stavu vypnutý.

## Naměřeno na simulovaném špatném mikrofonu

Test `Evaluate` pouští skladbu přes telefonní pásmo 300–3400 Hz, dozvuk místnosti (RT60 0,5 s),
nízkou hlasitost a růžový šum. Prahy jsou nastavené 3 body nad nejvyšší skóre, které daly negativní vzorky:
šum, skladba pozpátku, jiné zvonky a 10 minut jiné hudby.

Doba od začátku skladby do poplachu, podle odstupu hudby od šumu (SNR):

| Kde skladba začne | SNR +30 dB | +15 dB | +5 dB | 0 dB |
|---|---|---|---|---|
| úvod (0–3 s), medián | 1,1 s | 1,1 s | 1,4 s | 7,3 s |
| uprostřed (30–200 s), medián | 0,9 s | 1,4 s | 1,9 s | 2,4 s |

Zvuk přímo z telefonu (bez mikrofonu, před skladbou jiná hudba): úvod medián 0,9 s, uprostřed 0,6 s
(varianta `bell+clean`).

Při šumu hlasitějším než hudba (−5 dB) se skladba zachytí jen výjimečně.

Zrychlené a zpomalené verze: otisk snese jen ~1 % změny rychlosti (1,01× ještě projde pomalu, 1,02× už ne).
Pokrýt 0,8–1,35× by chtělo desítky variant; zkouška s 11 variantami zvedla náhodné shody (práh 10 → 12)
a zpomalila běžnou detekci uprostřed skladby při +5 dB z 1,9 na 3,2 s, přitom chytala jen přesné rychlosti.
Proto se nepoužívá (varianta `bell+spd`, `-PevalSpeeds`, `-PevalTestSpeeds`). Zrychlené verze na Instagramu
a TikToku pokrývá hlídání názvu na obrazovce.

Harmonický detektor, test s 10 min jiné hudby (`-PevalNeg`) a variantou `bell+chroma`:
zrychlené a zpomalené verze 0,85×, 0,9×, 1,12×, 1,2×, 1,27× zachyceny všechny (45/45), medián 5,2 s;
originál se tím nezpomalil a navíc se chytil i jediný dřív nezachycený případ (72/72).
Sčítání důkazů všech detektorů (součet úrovní místo maxima) bylo zkoušeno a nic nezrychlilo.

Práh podle okolí: aplikace si při hlídání ukládá nejvyšší úroveň shody, když skladba nehrála
(započítá se až po minutě bez nálezu), a po 2 h hlídání doporučí práh = nejvyšší náhodná shoda + 3.

Úvod je nejtěžší, protože zvonky jsou asi 4× tišší než zbytek skladby a dozvuk je rozmazává otisk.
Detektor zvonků to z velké části řeší. Pokus doplnit otisk o varianty s dozvukem (`aug`) přidal náhodné shody
a zpomalil zbytek skladby, proto se nepoužívá.

Simulace není skutečná místnost. Práh je potřeba ověřit na telefonu: `adb logcat -s SongDetector`
vypisuje skóre a graf v aplikaci ukazuje shodu v procentech prahu.

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "*Evaluate*" -PevalSong=skladba16k.wav -PevalVariants=bell,bell+clean
```

Kvůli chybě Gradle testy nejdou spustit v cestě s diakritikou. Pro ruční běh zkopíruj projekt jinam,
skript níže to dělá sám.

## Vydání nové verze

1. Zvyš `versionCode` a `versionName` v `app/build.gradle.kts`, commitni a pushni.
2. `.\tools\release.ps1 "co je nového"`: sestaví podepsané APK a vytvoří GitHub Release `v<verze>`.

Podpisový klíč a hesla jsou v `keystore.properties` (není v gitu). Bez stejného klíče nejde aplikaci
aktualizovat, jen odinstalovat a nainstalovat znovu, proto si klíč zálohuj.

## Licence

GPL-3.0, viz [LICENSE](LICENSE).

## Nový otisk (po změně parametrů v `Config.kt`)

```powershell
.\tools\make-reference.ps1 "C:\cesta\All I Want For Christmas Is You.mp3"
```

MP3 a další formáty se převedou přes ffmpeg: buď z PATH, nebo z Python balíčku `imageio-ffmpeg`.

## Omezení

- Otisk a zvonky poznají jen tuhle studiovou nahrávku. Harmonický detektor může chytit i cover nebo remix, živé provedení spíš ne.
- Když mikrofon používá hovor nebo jiná aplikace, hlídání stojí.
- Zelená tečka mikrofonu a trvalá notifikace jsou povinné a nejdou skrýt.
- Zachytávání zvuku telefonu potřebuje souhlas se záznamem obrazovky při každém spuštění hlídání.
  Aplikace, které zachytávání zakazují, v něm chybí; ty pozná jen mikrofon, když hrají z reproduktoru.
  Se sluchátky a bez záznamu obrazovky se ztlumení nespustí.
