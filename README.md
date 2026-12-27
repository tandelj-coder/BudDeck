<p align="center"><img src="docs/icon.png" width="120" alt="BudDeck icon"></p>
<h1 align="center">BudDeck</h1>
<p align="center">One small app to control your headphones on Mac, Windows and Android.<br>No account, no ads, no tracking.</p>

<p align="center">
<a href="https://github.com/tandelj-coder/BudDeck/releases/latest/download/BudDeck-Mac.dmg"><b>Download for Mac</b></a> &nbsp;|&nbsp;
<a href="https://github.com/tandelj-coder/BudDeck/releases/latest/download/BudDeck-Windows.exe"><b>Download for Windows</b></a> &nbsp;|&nbsp;
<a href="https://github.com/tandelj-coder/BudDeck/releases/latest/download/BudDeck-Android.apk"><b>Download for Android</b></a>
</p>

<p align="center"><img src="docs/android.png" width="800" alt="BudDeck on Android: battery, custom EQ and JBL noise control"></p>

## What it does

| | Mac | Windows | Android |
| --- | --- | --- | --- |
| Battery and low latency | Yes | Yes | Yes |
| **Redmi Buds 6 Play:** built-in EQ, taps, one-bud mode, find my buds | Yes | Yes | Yes |
| **JBL Tune 770NC:** noise cancelling, Ambient, TalkThru and headphone settings | Yes | Yes | Yes |
| **Nothing and CMF** (22 models, incl. CMF Buds Neo): noise control and levels, buds EQ presets, bass enhancement, spatial audio, dual connection, gestures, find my buds | Yes | Yes | Yes |
| Low latency by itself in games | Yes | Yes | Yes |
| **Any Bluetooth headphones:** custom 10-band EQ, EQ per app | Yes | No | Yes |
| **Any Bluetooth headphones:** battery, when they report it to the phone | No | No | Yes |
| Answer calls by itself, say who is calling | No | No | Yes |

Only the two models above have headphone controls. BudDeck never sends commands to any other model.

## Install

BudDeck is free and is not signed with a paid Apple or Microsoft certificate, so each system shows a warning the first time.

**Mac** (macOS 14.4 or later)
1. Open `BudDeck-Mac.dmg` and drag BudDeck into Applications.
2. Open BudDeck. When macOS blocks it, click **Done**.
3. Go to **System Settings > Privacy & Security**, scroll down and click **Open Anyway**.
4. Allow Bluetooth. Custom EQ also asks for system audio recording, because that is how it changes the sound. Nothing is saved.

**Windows** (10 or 11)
1. Pair your headphones in Windows Bluetooth settings.
2. Open `BudDeck-Windows.exe`. If you see "Windows protected your PC", click **More info**, then **Run anyway**.
3. Closing the window keeps BudDeck next to the clock. Right-click it there for quick controls or to quit.

**Android** (9 or later)
1. Open `BudDeck-Android.apk` and allow your browser to install apps if asked.
2. If a switch in Settings is greyed out for BudDeck, open its App info, tap the three dots and choose **Allow restricted settings**.

**iPhone and iPad:** not available. The controls these headphones use run over a kind of Bluetooth connection that iOS does not open to apps like this one.

## If it does not connect

Only one app can control the headphones at a time. Force stop the Xiaomi Earbuds, JBL Headphones or Nothing X app, and quit BudDeck on your other devices.

## Mac shortcuts

Hold Control, Option and Command, then press **E** for the next EQ, **B** for EQ on or off, **L** for low latency, **N** for noise mode, or **U** to use the headphones on the Mac or release them.

## Privacy

BudDeck has no server and no analytics. Your settings and logs stay on your device. [Privacy Policy](https://www.termsfeed.com/live/03e26106-6bb7-49c7-8c26-c198f5d8fe9e)

## Build it yourself

| | Folder | How |
| --- | --- | --- |
| Mac | `mac` | `./build.sh` |
| Windows | `windows` | `dotnet run --project App` |
| Android | `android` | Open the folder in Android Studio |

Each app has tests that run against simulated headphones: `swift test`, `dotnet test Tests` and `./gradlew test`. GitHub builds all three downloads from this code when a version is tagged.

## Credits and licence

The headphone protocols were worked out by other people. See [THIRD_PARTY.md](THIRD_PARTY.md).

BudDeck is licensed under the [GNU AGPL 3.0](LICENSE). It is an independent project and is not connected to Xiaomi, JBL, Harman or Nothing.
