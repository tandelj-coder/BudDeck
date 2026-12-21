#!/bin/zsh
# For developers: builds BudDeck and installs it in Applications. Everyone else can use the download.
set -e
cd "${0:A:h}"
if ! xcode-select -p >/dev/null 2>&1; then
  echo "Apple's command line tools are missing. Run: xcode-select --install"
  exit 1
fi
zsh package.sh
DEST=/Applications
[[ -w $DEST ]] || DEST="$HOME/Applications"
mkdir -p "$DEST"
pkill -x BudDeck || true
rm -rf "$HOME/Applications/BudDeck.app" "$DEST/BudDeck.app"
cp -R dist/BudDeck.app "$DEST/"
sleep 1
open "$DEST/BudDeck.app"
echo "Done. BudDeck is installed in $DEST."
