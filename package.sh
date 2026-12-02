#!/bin/bash
set -euo pipefail

PROJECT="$(cd "$(dirname "$0")" && pwd)"
NAME="Hegemony"
OUT="$PROJECT/release"
BLEND="$PROJECT/hegemony.blend"
LIB="$PROJECT/native/libhegemony.dylib"
# the UPBGE tree the upbge task builds (jolt upbge)
BIN="${UPBGE_JOLT_UPBGE:-$PROJECT/native/upbge}/build_darwin/bin"
PLAYER="$BIN/Blenderplayer.app/Contents/MacOS/Blenderplayer"
RES="$BIN/Blender.app/Contents/Resources"

[ "$(uname -s)" = Darwin ] || { echo "Hegemony packaging currently supports macOS only" >&2; exit 1; }
for f in "$BLEND" "$PLAYER" "$LIB" "$RES/lib"; do
  [ -e "$f" ] || { echo "missing: $f" >&2; exit 1; }
done

APP="$OUT/$NAME.app"
[ ! -d "$APP" ] || chmod -R u+w "$APP"
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"

cp "$PLAYER" "$APP/Contents/MacOS/Blenderplayer"
cp -R "$RES/lib" "$APP/Contents/Resources/lib"
VERSION_DIR="$(cd "$RES" && ls -d [0-9]*.[0-9]* | head -1)"
cp -R "$RES/$VERSION_DIR" "$APP/Contents/Resources/$VERSION_DIR"
cp "$LIB" "$APP/Contents/Resources/libjolt_upbge.dylib"
cp "$BLEND" "$APP/Contents/Resources/game.blend"
[ -f "$RES/upbge_icon.icns" ] && cp "$RES/upbge_icon.icns" "$APP/Contents/Resources/game.icns"

cat > "$APP/Contents/MacOS/game" <<'EOF'
#!/bin/bash
DIR="$(cd "$(dirname "$0")" && pwd)"
export PYTHONDONTWRITEBYTECODE=1
export PYTHONNOUSERSITE=1
exec "$DIR/Blenderplayer" -w 1280 720 80 60 --python-use-system-env "$@" "$DIR/../Resources/game.blend"
EOF
chmod +x "$APP/Contents/MacOS/game"

cat > "$APP/Contents/Info.plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleName</key><string>$NAME</string>
  <key>CFBundleDisplayName</key><string>$NAME</string>
  <key>CFBundleIdentifier</key><string>org.upbge-jolt.hegemony</string>
  <key>CFBundleExecutable</key><string>game</string>
  <key>CFBundleIconFile</key><string>game.icns</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>1.0</string>
  <key>NSHighResolutionCapable</key><true/>
  <key>LSMinimumSystemVersion</key><string>11.0</string>
</dict>
</plist>
EOF

codesign --force --deep --sign - "$APP" >/dev/null 2>&1 || echo "warning: codesign failed" >&2
chmod -R a-w "$APP/Contents/Resources/5.4"
(cd "$OUT" && rm -f "$NAME.zip" && ditto -c -k --keepParent "$NAME.app" "$NAME.zip")
echo "app: $APP"
echo "zip: $OUT/$NAME.zip ($(du -sh "$OUT/$NAME.zip" | cut -f1))"
