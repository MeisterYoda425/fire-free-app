# Builds player\app\build\fire-free-player.apk without Gradle (SDK build-tools + JDK only).
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$sdk = "$env:LOCALAPPDATA\Android\Sdk"
# newest by version number, not by text ("android-9" must not beat "android-34"; "android-37.0" counts as 37.0)
$bt  = (Get-ChildItem "$sdk\build-tools" -Directory | Where-Object { $_.Name -match '^\d+(\.\d+)*$' } |
    Sort-Object { [version]($_.Name + $(if ($_.Name -notmatch '\.') { '.0' })) } | Select-Object -Last 1).FullName
$jar = (Get-ChildItem "$sdk\platforms" -Directory | Where-Object { $_.Name -match '^android-\d+(\.\d+)?$' -and (Test-Path "$($_.FullName)\android.jar") } |
    Sort-Object { [version](($_.Name -replace '^android-', '') + $(if ($_.Name -notmatch '\.') { '.0' })) } | Select-Object -Last 1).FullName + "\android.jar"

Remove-Item build -Recurse -Force -ErrorAction SilentlyContinue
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

& "$bt\aapt2.exe" compile --dir res -o build\res.zip
if ($LASTEXITCODE) { throw "aapt2 compile failed (see the resource error above)" }
& "$bt\aapt2.exe" link -o build\base.apk -I $jar --manifest AndroidManifest.xml --java build\gen build\res.zip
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
foreach ($t in 'AudioLogic', 'Badges', 'DataCache', 'DeviceProfile', 'DownloadLogic', 'Geom', 'Lyrics', 'LyricsAnim', 'PhoneNextUp', 'PhoneQueueOps', 'PlayerLogic', 'ProgressQueue', 'RatingFilter', 'RemoteWs', 'RelayLogic','RowPrefs', 'ServerProbe', 'ThemeLogic', 'Top10', 'TrailerLogic', 'Trim', 'MusicVideoMatch', 'BookLogic', 'BookPlayerLogic', 'ImgLogic', 'MusicVideoLogic', 'SearchIndex', 'RadioLogic', 'AlarmLogic', 'PodcastLogic', 'ExtLogic', 'AutoIds', 'AutoCompat', 'AutoLogic', 'RemoteLogic', 'AdminLogic', 'YearLogic', 'JourneyLogic') {
    & java -ea "-Dfile.encoding=UTF-8" -cp build\classes "de.firefree.player.$t"
    if ($LASTEXITCODE) { throw "self-test $t failed (see above)" }
}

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
if (-not (Test-Path player.keystore)) {
    keytool -genkeypair -keystore player.keystore -alias firefreeplayer -keyalg RSA -keysize 2048 -validity 10000 `
        -storepass android -keypass android -dname "CN=Fire Free Player" | Out-Null
}
& "$bt\apksigner.bat" sign --ks player.keystore --ks-pass pass:android --out build\fire-free-player.apk build\aligned.apk
if ($LASTEXITCODE) { throw "apksigner failed" }
Write-Host "OK: $PSScriptRoot\build\fire-free-player.apk"
