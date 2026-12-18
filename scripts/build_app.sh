#!/bin/zsh
# 编译并打包 IELTS Studio.app，安装到 ~/Applications。
# 用法：scripts/build_app.sh [--open]
set -euo pipefail

ROOT="${0:A:h:h}"
APP_NAME="IELTS Studio"
BUNDLE_ID="local.ieltsstudio.app"
BUILD="$ROOT/build"
APP="$BUILD/$APP_NAME.app"
DEST="$HOME/Applications/$APP_NAME.app"
VERSION="1.0.$(date +%Y%m%d%H%M)"

cd "$ROOT/app"
swift build -c release 2>&1 | grep -E "error|warning: |Compiling|Build complete" | grep -v "^$" | tail -20
BIN="$(swift build -c release --show-bin-path)/IELTSStudio"

rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp "$BIN" "$APP/Contents/MacOS/IELTSStudio"

# 图标（只在不存在时生成）
ICNS="$BUILD/AppIcon.icns"
if [[ ! -f "$ICNS" ]]; then
  TMP="$BUILD/icon.iconset"
  rm -rf "$TMP" && mkdir -p "$TMP"
  swift "$ROOT/scripts/make_icon.swift" "$BUILD/icon_1024.png" >/dev/null
  for s in 16 32 128 256 512; do
    sips -z $s $s "$BUILD/icon_1024.png" --out "$TMP/icon_${s}x${s}.png" >/dev/null
    sips -z $((s*2)) $((s*2)) "$BUILD/icon_1024.png" --out "$TMP/icon_${s}x${s}@2x.png" >/dev/null
  done
  iconutil -c icns "$TMP" -o "$ICNS"
fi
cp "$ICNS" "$APP/Contents/Resources/AppIcon.icns"
# 同步引擎随 App 打包，App 启动时装到数据文件夹
cp "$ROOT/sync/ieltsync.py" "$APP/Contents/Resources/ieltsync.py"
cp -R "$ROOT/app/Sources/IELTSStudio/WordBank" "$APP/Contents/Resources/"

cat > "$APP/Contents/Info.plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleName</key><string>$APP_NAME</string>
  <key>CFBundleDisplayName</key><string>$APP_NAME</string>
  <key>CFBundleIdentifier</key><string>$BUNDLE_ID</string>
  <key>CFBundleExecutable</key><string>IELTSStudio</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>1.0</string>
  <key>CFBundleVersion</key><string>$VERSION</string>
  <key>CFBundleIconFile</key><string>AppIcon</string>
  <key>LSMinimumSystemVersion</key><string>26.0</string>
  <key>LSApplicationCategoryType</key><string>public.app-category.education</string>
  <key>NSHighResolutionCapable</key><true/>
  <key>NSPrincipalClass</key><string>NSApplication</string>
  <key>CFBundleDevelopmentRegion</key><string>zh_CN</string>
  <key>NSLocalNetworkUsageDescription</key><string>和安卓版同步学习记录时，在局域网里等手机连接。</string>
  <key>NSMicrophoneUsageDescription</key><string>口语练习时收录你的回答，实时发给 AI 考官对话，并在本机保存录音用于回放和批改。</string>
</dict>
</plist>
EOF

codesign --force --sign - --timestamp=none "$APP" >/dev/null 2>&1
mkdir -p "$HOME/Applications"
rm -rf "$DEST"
cp -R "$APP" "$DEST"
echo "已安装：$DEST（版本 $VERSION）"

if [[ "${1:-}" == "--open" ]]; then
  pkill -x IELTSStudio 2>/dev/null || true
  sleep 0.5
  open "$DEST"
fi
