#!/bin/sh
# On a Mac with Xcode: sh build.sh  ->  dist/FireFree-Mac.zip and dist/FireFree-iPhone.ipa (both unsigned, see README.md)
set -eu
cd "$(dirname "$0")"; OUT=../dist; ID=de.firefree.desktop; mkdir -p "$OUT"
node ../test.js
VER=$(sed -n "s/.*VERSION = '\([0-9.]*\)'.*/\1/p" ../app/app.js)

plist() { # target file, extra keys
  cat > "$1" <<P
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>CFBundleName</key><string>Fire Free</string><key>CFBundleDisplayName</key><string>Fire Free</string>
<key>CFBundleIdentifier</key><string>$ID</string><key>CFBundleExecutable</key><string>FireFree</string>
<key>CFBundlePackageType</key><string>APPL</string><key>CFBundleShortVersionString</key><string>$VER</string><key>CFBundleVersion</key><string>$VER</string>
<key>NSAppTransportSecurity</key><dict><key>NSAllowsArbitraryLoads</key><true/></dict>
<key>NSLocalNetworkUsageDescription</key><string>Fire Free verbindet sich mit deinem Jellyfin-Server im Heimnetz.</string>
$2
</dict></plist>
P
  plutil -lint "$1"
}

MAC="$OUT/Fire Free.app"; rm -rf "$MAC"; mkdir -p "$MAC/Contents/MacOS" "$MAC/Contents/Resources"
for arch in arm64 x86_64; do
  xcrun -sdk macosx swiftc -O -parse-as-library -target $arch-apple-macos13.0 FireFree.swift -o "$OUT/ff-$arch"
done
lipo -create "$OUT/ff-arm64" "$OUT/ff-x86_64" -output "$MAC/Contents/MacOS/FireFree"; rm "$OUT/ff-arm64" "$OUT/ff-x86_64"
cp -R ../app "$MAC/Contents/Resources/app"
SET="$(mktemp -d)/icon.iconset"; mkdir "$SET"
for s in 16 32 128 256 512; do sips -z $s $s ../../brand/player-logo-512.png --out "$SET/icon_${s}x$s.png" >/dev/null; done
iconutil -c icns "$SET" -o "$MAC/Contents/Resources/icon.icns"
plist "$MAC/Contents/Info.plist" '<key>LSMinimumSystemVersion</key><string>13.0</string><key>CFBundleIconFile</key><string>icon</string><key>NSHighResolutionCapable</key><true/>'
codesign --force --sign - "$MAC" # local signature: Apple silicon refuses to start programs without any
ditto -c -k --keepParent "$MAC" "$OUT/FireFree-Mac.zip"

TMP="$(mktemp -d)"; IOS="$TMP/Payload/FireFree.app"; mkdir -p "$IOS"
xcrun -sdk iphoneos swiftc -O -parse-as-library -target arm64-apple-ios17.1 FireFree.swift -o "$IOS/FireFree"
cp -R ../app "$IOS/app"
sips -z 120 120 ../../brand/player-logo-512.png --out "$IOS/icon@2x.png" >/dev/null
sips -z 180 180 ../../brand/player-logo-512.png --out "$IOS/icon@3x.png" >/dev/null
plist "$IOS/Info.plist" '<key>MinimumOSVersion</key><string>17.1</string><key>LSRequiresIPhoneOS</key><true/><key>UIDeviceFamily</key><array><integer>1</integer><integer>2</integer></array><key>CFBundleSupportedPlatforms</key><array><string>iPhoneOS</string></array><key>UILaunchScreen</key><dict/><key>UIBackgroundModes</key><array><string>audio</string></array><key>CFBundleIcons</key><dict><key>CFBundlePrimaryIcon</key><dict><key>CFBundleIconFiles</key><array><string>icon</string></array></dict></dict><key>UISupportedInterfaceOrientations</key><array><string>UIInterfaceOrientationPortrait</string><string>UIInterfaceOrientationLandscapeLeft</string><string>UIInterfaceOrientationLandscapeRight</string><string>UIInterfaceOrientationPortraitUpsideDown</string></array>'
rm -f "$OUT/FireFree-iPhone.ipa"; (cd "$TMP" && zip -qr app.ipa Payload); mv "$TMP/app.ipa" "$OUT/FireFree-iPhone.ipa"
echo "OK: $OUT"
