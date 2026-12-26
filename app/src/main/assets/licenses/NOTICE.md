# Notices

Flock You (Android)
Copyright (C) 2026 MaxwellDPS and contributors

This program is free software: you can redistribute it and/or modify it under the terms of
the GNU General Public License as published by the Free Software Foundation, either version 3
of the License, or (at your option) any later version.

This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See
the GNU General Public License in [LICENSE](LICENSE) for more details.

This covers everything in this repository: the Android app (`app/`), the Flipper Zero
application (`flipper_app/`), the ESP32 sniffer firmware (`esp32_sniffer/`), scripts and
documentation, except where a file says otherwise.

Versions of this repository published before this notice was added were offered under the MIT
License, as the README then stated. That grant stands for those versions.

## Upstream project

This app is based on [colonelpanichacks/flock-you](https://github.com/colonelpanichacks/flock-you),
which is distributed under the MIT License. Its notice is reproduced here as that license
requires:

```
MIT License

Copyright (c) 2026 colonelpanichacks

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## Third-party libraries

The app links libraries under their own licenses, among them: AndroidX, Jetpack Compose,
Hilt, Room, OkHttp, Okio, Gson, Guava, kotlinx.coroutines, osmdroid, MediaPipe and LiteRT
(Apache License 2.0); SQLCipher for
Android (BSD-style license); usb-serial-for-android (MIT License). The Apache License 2.0 is
compatible with version 3 of the GNU General Public License, not with version 2.

Gemini Nano support uses Google's ML Kit GenAI / AICore client libraries, which are
distributed under Google's own terms and are not free software. The app also links the Google
Play services location client library (`play-services-location`), which is likewise
distributed under Google's terms. Anyone redistributing a build should check those terms.
`-POEM_FEATURE_AI_ENABLED=false` switches the AI feature off in the OEM flavor only; the
libraries stay declared as dependencies of every flavor in `app/build.gradle.kts`.

## Native libraries for the aircraft receiver

The aircraft receiver's USB driver links two C libraries, built from source pinned in this
repository (`app/src/main/cpp/third_party/`, with versions, upstream addresses, tarball
SHA-256 sums and the exact files taken in its `README.md`) into
`libflockyou_rtlsdr.so`. No prebuilt binary is used, and no file of either library is
modified.

- **librtlsdr** 2.0.3 (Osmocom rtl-sdr, https://gitea.osmocom.org/sdr/rtl-sdr). Copyright (C)
  2012-2014 Steve Markgraf, Dimitri Stolnikov, Hoernchen, Kyle Keen, and the other copyright
  holders named in its source files (among them Hans-Frieder Vogt and Mauro Carvalho
  Chehab). Licensed under the GNU General Public
  License version 2 or (at your option) any later version; the full text is in
  [`app/src/main/assets/licenses/librtlsdr-COPYING.txt`](app/src/main/assets/licenses/librtlsdr-COPYING.txt).
- **libusb** 1.0.29 (https://libusb.info). Copyright (C) 2001 Johannes Erdfelt, 2007-2009
  Daniel Drake, 2010-2012 Peter Stuge, 2008-2016 Nathan Hjelm, 2009-2013 Pete Batard,
  2009-2013 Ludovic Rousseau, 2010-2012 Michael Plante, 2011-2013 Hans de Goede, 2012-2013
  Martin Pieuchot, 2012-2013 Toby Gray, 2013-2018 Chris Dickens and the other authors listed
  in its `AUTHORS` file. Licensed under the GNU Lesser General Public License version 2.1 or
  (at your option) any later version; the full text is in
  [`app/src/main/assets/licenses/libusb-COPYING.txt`](app/src/main/assets/licenses/libusb-COPYING.txt).
  libusb is linked statically; its complete source, and that of the rest of the app, is in
  this repository, so the library can be changed and the app rebuilt with the changed
  version.

Both licences allow combining these libraries with a program under version 3 of the GNU
General Public License, which then covers the combined work. An OEM build made with
`-POEM_FEATURE_ADSB_ENABLED=false` does not contain the library.

## Bundled fonts

The app's interface uses IBM Plex Sans and IBM Plex Mono, which ship inside the APK. The app
never downloads fonts.

Copyright (c) 2017 IBM Corp. with Reserved Font Name "Plex". Licensed under the SIL Open Font
License, Version 1.1. The full licence text is in
[`app/src/main/assets/licenses/IBM-Plex-OFL.txt`](app/src/main/assets/licenses/IBM-Plex-OFL.txt)
and is shown in the app under Settings > About > Open source licenses; the source releases are
listed in `app/src/main/assets/licenses/IBM-Plex-NOTICE.txt`.

Font files, in `app/src/main/res/font/`:

- `ibm_plex_mono_bold.ttf`
- `ibm_plex_mono_medium.ttf`
- `ibm_plex_mono_regular.ttf`
- `ibm_plex_mono_semibold.ttf`
- `ibm_plex_sans_bold.ttf`
- `ibm_plex_sans_medium.ttf`
- `ibm_plex_sans_regular.ttf`
- `ibm_plex_sans_semibold.ttf`

The SIL Open Font License permits bundling the fonts with any software, including a program
distributed under the GNU General Public License version 3 or later. The fonts are not
relicensed: they remain under the Open Font License, and the GPL covers the rest of the app.

## IP country database (not included)

The Tor connection test can show the country of the exit address. It reads that from a
database file the user imports; the app does not download or contain one. The file the feature
is written for is IPinfo Lite (https://ipinfo.io/lite), which IPinfo publishes under the
Creative Commons Attribution-ShareAlike 4.0 International license and which requires
attribution to IPinfo. The app shows "IP address data powered by IPinfo" next to the import
control when a database is installed. Anyone who distributes a build with such a file inside
takes on those terms.

## Detection identifiers from other projects

Some Bluetooth and Wi-Fi identifiers (company IDs, service UUIDs, address blocks, serial prefixes,
network names) were taken as facts from the projects below. No source code was copied; the KDoc
of each rule names its source.

- **All Cameras Are Beacons** (soyboitech), Copyright 2026 soyboi, Apache License 2.0: Axon and
  Utility identifiers, capture results for Motorola and Meta devices.
- **OVERWATCH** (https://github.com/KaraZajac/OVERWATCH), Copyright (c) 2026, Kara Zajac,
  BSD 3-Clause License: police equipment makers, drone serial prefixes, Flipper Zero services,
  default addresses of fake-network tools.
- **bruce-flock-detector**, Copyright (c) 2026 koua29, MIT License, and **RFSentinel** (CIS-C0),
  GNU General Public License version 3: setup network names of spy cameras.

## Firmware built from this repository

For the ESP32 boards the repository contains *sources* only (`esp32_sniffer/`,
`flipper_app/esp32_firmware/`), written for this project. Release APKs built by CI also contain
firmware binaries built from `esp32_sniffer/` at the commit being released
(`assets/esp_firmware/`, `scripts/build-esp-firmware-bundle.sh`), which the app can write to a
board. No binary of `flipper_app/esp32_firmware/` is shipped.

The Flipper Zero application is handled the same way. No built package is tracked in the
repository, but release APKs built by CI contain one, `assets/flipper/flock_bridge.fap`, which
the app can save to a file to copy to the Flipper: the release workflows build it with `ufbt` from `flipper_app/flock_bridge/` at
the commit being released (Gradle task `bundleFlipperFap`) and fail if the APK does not
contain that build. Only release variants run that task, and it is skipped when `ufbt` is not
installed or `SKIP_FLIPPER_BUILD=true`: debug APKs built by CI and any APK built from a fresh
checkout without `ufbt` contain no Flipper application. The task writes the package to
`app/src/main/assets/flipper/` (ignored by git), so a later local build of any variant in that
checkout packages the copy left there. The two ESP32 sketches are packaged next to it as source
(`assets/flipper/esp32/*.ino`).

A binary built from `esp32_sniffer/` links ESP-IDF and NimBLE (Apache License 2.0) and
Espressif's WiFi, Bluetooth and 802.15.4 radio libraries, which are distributed in binary form
under Espressif's terms and are not free software. The build tool fetches them; they are not
part of this repository. Whether such a binary may be distributed under the GNU General Public
License has not been settled for this project: check before attaching firmware binaries to a
release or passing them on.

## Aircraft lists

- `app/src/main/assets/le_aircraft.csv` is derived from the FAA Releasable Aircraft Database
  (https://registry.faa.gov/database/ReleasableAircraft.zip), a work of the US government in
  the public domain.
- `app/src/main/assets/faa_airframes.bin` is derived from the same FAA Releasable Aircraft
  Database (public domain); `scripts/faa_airframes.py` shows how it was made and describes
  its format.
- `app/src/main/assets/le_aircraft_community.csv` is a database derived from
  **plane-alert-db** (https://github.com/sdr-enthusiasts/plane-alert-db), Copyright (C)
  2022-2024 SDR-Enthusiasts, Ramon F. Kolb (kx1t) and contributors, made available under the
  Open Database License 1.0 (https://opendatacommons.org/licenses/odbl/1-0/), with the rights
  in its individual contents under the Database Contents License 1.0
  (https://opendatacommons.org/licenses/dbcl/1-0/). The derived file is offered under the
  same Open Database License; it is in this repository as plain text, and
  `scripts/le_aircraft_community.py` shows how it was made from the original.
