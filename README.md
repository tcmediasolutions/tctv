# tcTV

tcTV is my build of [OwnTV](https://github.com/ahXN00/OwnTV), the open source IPTV player for Android TV by Ashiq Hasan. OwnTV is licensed under the GNU General Public License v3.0, so tcTV is too, and this repo is the full source for the tcTV beta. All the credit for the player itself goes to OwnTV. The original README is in [README-OwnTV.md](README-OwnTV.md).

tcTV doesn't come with any channels, playlists or guides and never will. You bring your own M3U, Xtream or Stalker source.

## What's different from OwnTV

Most of what I added is about sports and about working with [tcLauncher](https://tclauncher.app), the Android TV home screen I make.

You can follow teams by league, search for any team, and pick per team whether you want the score on the home screen, goal alerts, both or neither. Those teams feed the scores row on tcLauncher's home screen, and clicking a game there opens it in tcTV and plays the best channel for it. tcLauncher can also show your recent and favourite channels, a mini guide and a Continue row, and search your channels. All of that goes through a content provider that only tcLauncher can read.

The guide got now/next, progress bars, LIVE tags and category colours, and it keeps itself filled in the background so it's ready when you open it. There's a Movies & Shows screen that hands titles off to NuvioTV, an optional Home Assistant "now playing" webhook (off unless you set one), adb sync to copy one TV's setup to another, and a few speed fixes for low-end boxes. The rest is branding: the tcTV name, logo and colours.

The changes to OwnTV's shared core are in [`patches/`](patches), applied to the core commit in `patches/core-base-commit.txt`.

## Building

See [tools/SOURCE-README.md](tools/SOURCE-README.md). In short: check out [OwnTV_Core](https://github.com/ahXN00/OwnTV_Core) at the commit in `patches/core-base-commit.txt`, apply the patches and `tools/brand-sweep.sh`, then:

    ./gradlew :app:assembleStandardRelease -Ptctv.beta=true -Powntv.corePath=../OwnTV_Core

Without signing settings you get an unsigned APK.

## License

GPL-3.0, same as OwnTV. See [LICENSE](LICENSE). Questions: support@tcmediasolutions.com
