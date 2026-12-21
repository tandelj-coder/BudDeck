#!/bin/zsh
# Builds BudDeck.app into mac/dist. With "dmg" it also makes the download, for Intel and Apple chips.
set -e
cd "${0:A:h}"
FLAGS=(-c release)
[[ "$1" == dmg ]] && FLAGS+=(--arch arm64 --arch x86_64)
swift build $FLAGS
APP=dist/BudDeck.app
rm -rf dist
mkdir -p $APP/Contents/MacOS $APP/Contents/Resources
cp "$(swift build $FLAGS --show-bin-path)/BudDeck" $APP/Contents/MacOS/BudDeck
cp Info.plist $APP/Contents/Info.plist
cp AppIcon.icns $APP/Contents/Resources/AppIcon.icns
codesign --force --sign - $APP
codesign --verify --strict $APP
[[ "$1" == dmg ]] || exit 0
mkdir dist/dmg
cp -R $APP dist/dmg/
ln -s /Applications dist/dmg/Applications
for try in 1 2 3; do
  hdiutil create -volname BudDeck -srcfolder dist/dmg -ov -format UDZO dist/BudDeck-Mac.dmg && break
  [[ $try == 3 ]] && exit 1
  sleep 5
done
