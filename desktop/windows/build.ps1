# Builds dist\FireFree-Windows.zip and the installer dist\FireFree-Setup.exe. Needs the Visual Studio Build Tools (csc) and the NuGet package Microsoft.Web.WebView2.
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
$v = [regex]::Match((Get-Content (Join-Path $root 'app\app.js') -Raw), "VERSION = '([\d.]+)'").Groups[1].Value
$ver = Join-Path $env:TEMP 'firefree-version.cs'
"[assembly: System.Reflection.AssemblyVersion(`"$v.0`")][assembly: System.Reflection.AssemblyTitle(`"Fire Free`")][assembly: System.Reflection.AssemblyProduct(`"Fire Free`")]" | Set-Content $ver -Encoding utf8
& $csc -nologo -target:winexe -platform:x64 -optimize+ -utf8output "-out:$out\FireFree.exe" "-win32icon:$here\icon.ico" "-win32manifest:$here\app.manifest" ($dll | ForEach-Object { "-r:$_" }) -r:System.Windows.Forms.dll -r:System.Drawing.dll ("PresentationFramework", "WindowsBase", "PresentationCore" | ForEach-Object { "-r:$env:windir\Microsoft.NET\Framework64\v4.0.30319\WPF\$_.dll" }) -r:System.Xaml.dll "$here\FireFree.cs" $ver
if ($LASTEXITCODE) { throw 'Kompilieren fehlgeschlagen.' }
Compress-Archive $out (Join-Path $root 'dist\FireFree-Windows.zip') -Force
$zip = Join-Path $root 'dist\FireFree-Windows.zip'
& $csc -nologo -target:winexe -platform:x64 -optimize+ -utf8output "-out:$root\dist\FireFree-Setup.exe" "-win32icon:$here\icon.ico" "-win32manifest:$here\app.manifest" "-resource:$zip,app.zip" -r:System.Windows.Forms.dll -r:System.Drawing.dll -r:System.IO.Compression.dll -r:System.IO.Compression.FileSystem.dll -r:Microsoft.CSharp.dll "$here\Setup.cs" $ver
if ($LASTEXITCODE) { throw 'Installer nicht kompiliert.' }
Remove-Item $out -Recurse -Force # only the packages stay, so nobody starts this copy by mistake
"OK: FireFree-Setup.exe, FireFree-Windows.zip $v"
