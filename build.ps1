# Builds the player APK(s) without Gradle (SDK build-tools + JDK only). Run it between build.lock create / delete.
#   .\build.ps1                    -Variant all (default): one universal APK, TV + phone  -> build\fire-free-player.apk
#   .\build.ps1 -Variant tv        TV only (LEANBACK launcher, leanback required, no Android Auto)  -> build\fire-free-player-tv.apk
#   .\build.ps1 -Variant phone     phone only (LAUNCHER entry, no leanback)                         -> build\fire-free-player-phone.apk
#   .\build.ps1 -Variant release   builds tv, phone and all in a row (self-tests run once), leaves all three APKs in build\
# Same package, same key (player.keystore) and same versionCode in every variant: switching variant or updating keeps the settings.
# Variant.NAME ("tv" | "phone" | "all", generated) picks the GitHub release asset of the in-app update (UpdateLogic.assetName).
# Release assets to upload, with SHA256SUMS listing all three file names: fire-free-player-tv.apk, fire-free-player-phone.apk, fire-free-player.apk.
param([ValidateSet('all', 'tv', 'phone', 'release')][string]$Variant = 'all')
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$sdk = "$env:LOCALAPPDATA\Android\Sdk"
# newest by version number, not by text ("android-9" must not beat "android-34"; "android-37.0" counts as 37.0)
$bt  = (Get-ChildItem "$sdk\build-tools" -Directory | Where-Object { $_.Name -match '^\d+(\.\d+)*$' } |
    Sort-Object { [version]($_.Name + $(if ($_.Name -notmatch '\.') { '.0' })) } | Select-Object -Last 1).FullName
$jar = (Get-ChildItem "$sdk\platforms" -Directory | Where-Object { $_.Name -match '^android-\d+(\.\d+)?$' -and (Test-Path "$($_.FullName)\android.jar") } |
    Sort-Object { [version](($_.Name -replace '^android-', '') + $(if ($_.Name -notmatch '\.') { '.0' })) } | Select-Object -Last 1).FullName + "\android.jar"

$list = if ($Variant -eq 'release') { 'tv', 'phone', 'all' } else { , $Variant }
$first = $true
foreach ($v in $list) {
$apk = if ($v -eq 'all') { 'build\fire-free-player.apk' } else { "build\fire-free-player-$v.apk" }
Remove-Item $apk -ErrorAction SilentlyContinue
# keep the finished APKs of earlier variants of this call
# a scanner or the cloud sync may still hold the zip of the variant before: it has its own name per variant and may stay behind
Get-ChildItem build -Force -ErrorAction SilentlyContinue | Where-Object { $_.Name -notlike 'fire-free-player*.apk' } | ForEach-Object { if ($_.Name -like 'res*.zip') { Remove-Item $_.FullName -Force -ErrorAction SilentlyContinue } else { Remove-Item $_.FullName -Recurse -Force } }
New-Item -ItemType Directory -Force build\classes, build\dex, build\gen | Out-Null

# Optional build-time default Jellyfin address: player\app\jellyfin.local (one line, untracked). Absent = empty = the app asks.
$def = ''
if (Test-Path "$PSScriptRoot\jellyfin.local") {
    $line = Get-Content "$PSScriptRoot\jellyfin.local" | Where-Object { $_.Trim() -and -not $_.TrimStart().StartsWith('#') } | Select-Object -First 1
    if ($line) { $def = $line.Trim().TrimEnd('/') }
}
# Optional TMDB API key (v3) for the "Top 10" rows: player\app\tmdb.local (one line, untracked, never into the public repo). Absent = empty = no TMDB.
$tmdb = ''
if (Test-Path "$PSScriptRoot\tmdb.local") {
    $tl = Get-Content "$PSScriptRoot\tmdb.local" | Where-Object { $_.Trim() -and -not $_.TrimStart().StartsWith('#') } | Select-Object -First 1
    if ($tl) { $tmdb = $tl.Trim() -replace '[^A-Za-z0-9._-]', '' }
}
New-Item -ItemType Directory -Force "build\gen\de\firefree\player" | Out-Null
$esc = $def.Replace('\', '\\').Replace('"', '\"')
[IO.File]::WriteAllText("$PSScriptRoot\build\gen\de\firefree\player\Local.java",
    "package de.firefree.player;`nfinal class Local { static final String DEFAULT_SERVER = `"$esc`", TMDB_KEY = `"$tmdb`"; }`n",
    (New-Object System.Text.UTF8Encoding($false)))
[IO.File]::WriteAllText("$PSScriptRoot\build\gen\de\firefree\player\Variant.java",
    "package de.firefree.player;`nfinal class Variant { static final String NAME = `"$v`"; }`n",
    (New-Object System.Text.UTF8Encoding($false)))

# variant manifest: generated from AndroidManifest.xml (all = unchanged)
$mf = [IO.File]::ReadAllText("$PSScriptRoot\AndroidManifest.xml")
function Cut($text, $re) { $r = [regex]::Replace($text, $re, '', 'Singleline'); if ($r -eq $text) { throw "manifest: nothing matched $re" }; $r }
if ($v -eq 'tv') {
    $mf = Cut $mf '\s*<intent-filter>\s*<action android:name="android.intent.action.MAIN" />\s*<category android:name="android.intent.category.LAUNCHER" />\s*</intent-filter>'
    $mf = $mf.Replace('android.software.leanback" android:required="false"', 'android.software.leanback" android:required="true"')
    $mf = Cut $mf '\s*<service android:name="\.AutoService".*?</service>'
    $mf = Cut $mf '\s*<meta-data android:name="com.google.android.gms.car.application"[^>]*/>'
} elseif ($v -eq 'phone') {
    $mf = Cut $mf '\s*<intent-filter>\s*<action android:name="android.intent.action.MAIN" />\s*<category android:name="android.intent.category.LEANBACK_LAUNCHER" />\s*</intent-filter>'
    $mf = Cut $mf '\s*<activity android:name="\.SayActivity".*?</activity>'
    $mf = Cut $mf '\s*<activity android:name="\.LiveDoor".*?</activity>'
}
[IO.File]::WriteAllText("$PSScriptRoot\build\AndroidManifest.xml", $mf, (New-Object System.Text.UTF8Encoding($false)))

& "$bt\aapt2.exe" compile --dir res -o build\res-$v.zip
if ($LASTEXITCODE) { throw "aapt2 compile failed (see the resource error above)" }
& "$bt\aapt2.exe" link -o build\base.apk -I $jar --manifest build\AndroidManifest.xml --java build\gen build\res-$v.zip
if ($LASTEXITCODE) { throw "aapt2 failed" }

$src = Get-ChildItem src, build\gen -Recurse -Filter *.java | ForEach-Object FullName
# Media3 ExoPlayer and its runtime jars (libs\fetch.py); libs\compile = annotation jars for javac only, never dexed
$libs = @(Get-ChildItem libs -Filter *.jar | ForEach-Object FullName)
$clibs = @(Get-ChildItem libs\compile -Filter *.jar -ErrorAction SilentlyContinue | ForEach-Object FullName)
$cp = (@($jar) + $libs + $clibs) -join ';'
javac -source 11 -target 11 -Xlint:-options -encoding UTF-8 -classpath $cp -d build\classes $src
if ($LASTEXITCODE) { throw "javac failed" }

# Self-tests of the classes without Android dependencies (they run on the plain JVM); a failed assertion aborts the build.
# RemoteMsg is left out on purpose: it needs org.json, which only exists on the device.
if ($first) { foreach ($t in 'UpdateLogic', 'VoiceLogic', 'ShowLogic', 'HomeLogic', 'HomePlan', 'FitLogic', 'AudioLogic', 'Badges', 'DataCache', 'DeviceProfile', 'DownloadLogic', 'FreeLogic', 'Geom', 'Lyrics', 'LyricsAnim', 'PhoneNextUp', 'PhoneQueueOps', 'PlayerLogic', 'ProgressQueue', 'RatingFilter', 'RemoteWs', 'RelayLogic','RowPrefs', 'ServerProbe', 'ThemeLogic', 'Top10', 'TrailerLogic', 'Trim', 'MusicVideoMatch', 'BookLogic', 'BookPlayerLogic', 'ImgLogic', 'MusicVideoLogic', 'SearchIndex', 'RadioLogic', 'AlarmLogic', 'SyncLogic', 'PodcastLogic', 'ExtLogic', 'AutoIds', 'AutoCompat', 'AutoLogic', 'RemoteLogic', 'AdminLogic', 'YearLogic', 'JourneyLogic', 'StoryLogic', 'TasteLogic', 'AiLogic', 'LoopLogic') {
    & java -ea "-Dfile.encoding=UTF-8" -cp build\classes "de.firefree.player.$t"
    if ($LASTEXITCODE) { throw "self-test $t failed (see above)" }
} }

# one jar instead of a list of class paths: with a long project path the .bat command line grew past the Windows limit
Remove-Item build\classes.jar -ErrorAction SilentlyContinue
jar -c -0 -M -f build\classes.jar -C build\classes .
$cpArgs = @(); foreach ($c in $clibs) { $cpArgs += '--classpath'; $cpArgs += $c }
& "$bt\d8.bat" --release --min-api 25 --lib $jar @cpArgs --output build\dex build\classes.jar @libs
if ($LASTEXITCODE) { throw "d8 failed" }

# every classes*.dex: with Media3 + Guava d8 writes classes2.dex etc. (native multidex from API 21)
$dexes = Get-ChildItem build\dex -Filter 'classes*.dex' | ForEach-Object { '-C'; 'build\dex'; $_.Name }
jar -u -0 -M -f build\base.apk @dexes
& "$bt\zipalign.exe" -f 4 build\base.apk build\aligned.apk

# Own key (not the launcher's), created on first build; fixed so later builds install as updates.
# Its password is random and lies next to it in player.keystore.pass: never commit either file, keep a copy of both.
if (-not (Test-Path player.keystore)) {
    [IO.File]::WriteAllText("$PSScriptRoot\player.keystore.pass", [guid]::NewGuid().ToString("N") + [guid]::NewGuid().ToString("N"))
    keytool -genkeypair -keystore player.keystore -alias firefreeplayer -keyalg RSA -keysize 2048 -validity 10000 `
        -storepass:file player.keystore.pass -dname "CN=Fire Free Player" | Out-Null
}
$ksPass = if (Test-Path player.keystore.pass) { "file:player.keystore.pass" } else { "pass:android" } # a key made before 22.12.2026
& "$bt\apksigner.bat" sign --ks player.keystore --ks-pass $ksPass --out $apk build\aligned.apk
if ($LASTEXITCODE) { throw "apksigner failed" }
Write-Host "OK: $PSScriptRoot\$apk"
$first = $false
}
if ($list.Count -gt 1) { Get-ChildItem build\fire-free-player*.apk | ForEach-Object { Write-Host ("{0}  {1:N1} MB" -f $_.FullName, ($_.Length / 1MB)) } }
