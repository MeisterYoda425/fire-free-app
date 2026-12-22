# Builds dist\FireFree\FireFree.exe and dist\FireFree-Windows.zip. Needs the Visual Studio Build Tools (csc) and the NuGet package Microsoft.Web.WebView2.
$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot; $root = Split-Path $here; $out = Join-Path $root 'dist\FireFree'
$vs = & "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe" -latest -products * -property installationPath
$csc = Join-Path $vs 'MSBuild\Current\Bin\Roslyn\csc.exe'
$sdk = Get-ChildItem "$env:USERPROFILE\.nuget\packages\microsoft.web.webview2" -Directory -ErrorAction SilentlyContinue | Sort-Object { [version]($_.Name -replace '-.*') } | Select-Object -Last 1
if (-not (Test-Path $csc)) { throw 'csc.exe fehlt (Visual Studio Build Tools).' }
if (-not $sdk) { throw 'Das NuGet-Paket Microsoft.Web.WebView2 fehlt in ~\.nuget\packages.' }
node (Join-Path $root 'test.js'); if ($LASTEXITCODE) { throw 'Selbsttest fehlgeschlagen.' }
if (Test-Path $out) { Remove-Item $out -Recurse -Force }
New-Item -ItemType Directory -Force $out | Out-Null
$net = Get-ChildItem (Join-Path $sdk.FullName 'lib') -Directory | Where-Object Name -match '^net4' | Select-Object -First 1
$dll = 'Core', 'WinForms' | ForEach-Object { Join-Path $net.FullName "Microsoft.Web.WebView2.$_.dll" }
Copy-Item $dll $out
Copy-Item (Join-Path $sdk.FullName 'runtimes\win-x64\native\WebView2Loader.dll') $out
Copy-Item (Join-Path $root 'app') $out -Recurse
& $csc -nologo -target:winexe -platform:x64 -optimize+ -utf8output "-out:$out\FireFree.exe" "-win32icon:$here\icon.ico" "-win32manifest:$here\app.manifest" ($dll | ForEach-Object { "-r:$_" }) -r:System.Windows.Forms.dll -r:System.Drawing.dll "$here\FireFree.cs"
if ($LASTEXITCODE) { throw 'Kompilieren fehlgeschlagen.' }
Compress-Archive $out (Join-Path $root 'dist\FireFree-Windows.zip') -Force
"OK: $out\FireFree.exe"
