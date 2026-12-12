# tcTV source code

tcTV is TC Media Solutions' build of OwnTV (https://github.com/ahXN00/OwnTV), licensed under the GNU General
Public License v3.0. This archive is the complete source for the tcTV build it came with.

- `tctv/` — the app (our fork of OwnTV), including `patches/` and `tools/brand-sweep.sh`.
- `OwnTV_Core/` — OwnTV's shared core (https://github.com/ahXN00/OwnTV_Core) at the commit in
  `tctv/patches/core-base-commit.txt`, before our patches.
- `VERSION` — the app commit and core commit this archive was made from.

## Building

1. JDK 25 and the Android SDK.
2. Apply our changes to the core:

       cd OwnTV_Core
       for p in ../tctv/patches/*.patch; do git apply "$p"; done   # or: patch -p1 < "$p"
       sh ../tctv/tools/brand-sweep.sh .

3. Build the app against it:

       cd ../tctv
       ./gradlew :app:assembleStandardRelease -Ptctv.beta=true -Powntv.corePath=../OwnTV_Core

   Without signing settings (`KEYSTORE_FILE`, `KEY_ALIAS`, `KEYSTORE_PASSWORD`, `KEY_PASSWORD`) Gradle builds an
   unsigned APK. `VERSION_CODE` / `VERSION_NAME` set the version.

Prebuilt native libraries (libmpv, FFmpeg) come from the dependencies named in the Gradle files; their own
sources are published by those projects.

Questions: support@tcmediasolutions.com
