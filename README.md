# Tidepool

An ad-free music player for Android that plays your own audio files. A small panel on your Windows PC sends songs to your phone over your home Wi-Fi. No account, and nothing leaves your home network unless you turn on Discord.

- Playlists, song covers and color themes, the same on the phone and the PC
- Sort by song name, artist, date added or random
- Can show the song you play on your PC on your Discord profile (off until you turn it on in Settings)
- Keeps playing with the screen off, with buttons on the lock screen and three home screen widgets
- Switches for glass, ripples and animations, for slower phones

## Set up

**On your PC** (Windows)

1. Install [Node.js](https://nodejs.org).
2. Click **Code > Download ZIP** at the top of this page and unpack it.
3. Put your songs in your Windows Music folder.
4. Open `pc/Start Tidepool.cmd`. If Windows asks, allow it on private networks. The panel opens. Click the two eyes at the bottom left to see the address and the code. Closing the panel stops Tidepool.

After the first start you can also right-click the Tidepool icon in the taskbar and pin it, and open it from there.

**On your phone** (Android 8 or newer)

1. Download `Tidepool.apk` from **Releases** and open it. Android warns about apps from outside the Play Store.
2. Tap the computer at the top and type the address and the code. The phone and the PC need the same Wi-Fi.
3. Tap **Get** next to the songs you want.

Keep your code to yourself. Anyone on your Wi-Fi who has it can download your songs and change your playlists. The connection is not encrypted, so use it only on a network you trust.

## Build it yourself

With JDK 17 and the Android SDK: `cd android`, then `./gradlew :app:assembleRelease`. The PC tests run with `npm test` in `pc`.
