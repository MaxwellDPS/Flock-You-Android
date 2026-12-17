# Vendored native sources (aircraft receiver USB driver)

Sources of the two libraries behind the RTL-SDR driver of the aircraft receiver
(`docs/ADSB_RECEIVER.md`, phase 2), copied unchanged from the upstream releases below and
built by `../CMakeLists.txt`. No prebuilt binaries are used. Only the files needed for the
Android build are kept, with the upstream licence and author files.

**No file here has been modified.** The Android-specific parts live outside this folder:
`../rtlsdr_fd_open.c` compiles `rtl-sdr/src/librtlsdr.c` inside its own translation unit so
the stick can be opened from the file descriptor Android hands out, and `../rtlsdr_jni.c` is
the JNI bridge. To update, replace the files below from a new release, update this file and
`NOTICE.md`, and run `RtlSdrDeviceFilterTest` (it checks `res/xml/adsb_device_filter.xml`
against the known-device table in `librtlsdr.c`).

## libusb 1.0.29 (`libusb/`)

- Licence: GNU Lesser General Public License 2.1 or later (`libusb/COPYING`)
- Upstream: https://github.com/libusb/libusb, release v1.0.29
- Tarball: https://github.com/libusb/libusb/releases/download/v1.0.29/libusb-1.0.29.tar.bz2
- Tarball SHA-256: `5977fc950f8d1395ccea9bd48c06b3f808fd3c2c961b44b0c2e6e29fc3a70a85`
- Signature: `libusb-1.0.29.tar.bz2.asc` from the same release verified good with
  key C681 8737 9B23 DE9E FC46 651E 2C80 FF56 C683 0A0E (Tormod Volden, libusb release
  manager; key from `KEYS` in the libusb repository at tag v1.0.29)
- Version needed: 1.0.27 or later, for `libusb_init_context` with
  `LIBUSB_OPTION_NO_DEVICE_DISCOVERY` and `libusb_wrap_sys_device`

Files taken (paths as in the tarball, under `libusb-1.0.29/`):

- `COPYING`, `AUTHORS`
- `android/config.h` (upstream's build configuration for Android)
- `libusb/core.c`, `libusb/descriptor.c`, `libusb/hotplug.c`, `libusb/io.c`,
  `libusb/strerror.c`, `libusb/sync.c`, `libusb/libusb.h`, `libusb/libusbi.h`,
  `libusb/version.h`, `libusb/version_nano.h`
- `libusb/os/linux_usbfs.c`, `libusb/os/linux_usbfs.h`, `libusb/os/linux_netlink.c`,
  `libusb/os/events_posix.c`, `libusb/os/events_posix.h`, `libusb/os/threads_posix.c`,
  `libusb/os/threads_posix.h`

The source list is that of upstream's `android/jni/libusb.mk`.

## librtlsdr 2.0.3 (`rtl-sdr/`)

- Licence: GNU General Public License 2 or later (`rtl-sdr/COPYING`). Files with a licence
  header say "either version 2 of the License, or (at your option) any later version";
  `tuner_fc2580.c`, `tuner_fc2580.h`, `reg_field.h` and `rtlsdr_i2c.h` carry no header and are
  distributed with the project under its `COPYING`.
- Upstream: https://gitea.osmocom.org/sdr/rtl-sdr (Osmocom), tag v2.0.3, commit
  797f8143266d983c56d8f35d2d442527529dd8a5 (tag object 84dbe7e49025c0f1cb50893c2548116d642bf705,
  the same on gitea.osmocom.org and on the GitHub mirror)
- Tarball: https://github.com/osmocom/rtl-sdr/archive/refs/tags/v2.0.3.tar.gz (GitHub mirror of
  the Osmocom repository; Osmocom publishes no signed release tarball)
- Tarball SHA-256: `23dec530f40456a8396e7c897f313859877e18b4c6432c6d323645871e351f6f`

Files taken (paths as in the tarball, under `rtl-sdr-2.0.3/`):

- `COPYING`, `AUTHORS`
- `src/librtlsdr.c`, `src/tuner_e4k.c`, `src/tuner_fc0012.c`, `src/tuner_fc0013.c`,
  `src/tuner_fc2580.c`, `src/tuner_r82xx.c`
- `include/reg_field.h`, `include/rtl-sdr.h`, `include/rtl-sdr_export.h`,
  `include/rtlsdr_i2c.h`, `include/tuner_e4k.h`, `include/tuner_fc0012.h`,
  `include/tuner_fc0013.h`, `include/tuner_fc2580.h`, `include/tuner_r82xx.h`

The command-line tools (`rtl_sdr`, `rtl_adsb`, `rtl_tcp`, ...) are not taken.

## SHA-256 of every vendored file

```
3ecaf0bf1970b4ff2e67e60cb604529666800785038f3630d102fff927d9ca46  libusb/android/config.h
ec6dafbbc2ac71432ef34be5c7ecc4283d86c22ef15f5887b47f1d3af66adad8  libusb/AUTHORS
5df07007198989c622f5d41de8d703e7bef3d0e79d62e24332ee739a452af62a  libusb/COPYING
13444cde91cc91b8719158fdd3a4354d9fd260a913a93ff8b9d77f9e28c5914b  libusb/libusb/core.c
95c59446330f10f706415f8b9214dab4c2fd4e2abd2956dc02305147ba24dfd2  libusb/libusb/descriptor.c
7cf1e723dbae5427dd93fe8419d8efa3f3502d6def30a763b8c210e9780529fb  libusb/libusb/hotplug.c
57847896c40e229506bf761bcc4ff85823cf70530d4d3506d500109d40e53a75  libusb/libusb/io.c
8c77e192d53960966c42d5f6ef204e3be88c9ff3ca431acdd5c6039689b3fe0b  libusb/libusb/libusb.h
9c05a6da4e651f64b33f7d6a8ff9fd74db394806c0243bd6012b8eae0200cbf9  libusb/libusb/libusbi.h
aabddcc6ca86faba726ca87862eef9fc5d3b3168faef99c5be22827ac5b66ec0  libusb/libusb/os/events_posix.c
f93e407eddc235375aace26fd17065e297cd963e60602002a6c100214a300b1b  libusb/libusb/os/events_posix.h
6ad9b928501ad36dd9fffdbe713a9cdd9d4533b8324190bd060001528d8374f0  libusb/libusb/os/linux_netlink.c
72bfe6d4d91e40d6942bd44a269efe29baf6fc4c3fbdcf04c09dcd04f3fc6b97  libusb/libusb/os/linux_usbfs.c
a5deb9f3d62c1ec8fdeb9fa95717cb9d0717fdf1758aa2dad629e82906a3738e  libusb/libusb/os/linux_usbfs.h
dbf5db97c31df04dcf1f4871c32e153ae4cf6b9ddccf46c55b451d33727d0c08  libusb/libusb/os/threads_posix.c
82729061c10b1a6ca678640ecea2ca0e8477f982c1b0d69b36d3660d884bc0cd  libusb/libusb/os/threads_posix.h
17ee9b6cf5b07b39adce9806339799a5085fde8c5f17ed86af324b856ca7d1ec  libusb/libusb/strerror.c
3bf6e788084956a3226933580f2cb2957c2de9e0a2ebeeec1a26e6c7529bfa68  libusb/libusb/sync.c
bde0541c96d7108aec5904dd27d2f5ba689cbec00102a00f4e89ff44bb466317  libusb/libusb/version_nano.h
a28bc1d08d84c4cf10cc10bc42b8b9085b3d7b8f0dfca44efa1930ce08522985  libusb/libusb/version.h
cbabb6f95d4c2fb9852295c698e123b27f13867fd4a93c6e4e69d0261fc99150  rtl-sdr/AUTHORS
ab15fd526bd8dd18a9e77ebc139656bf4d33e97fc7238cd11bf60e2b9b8666c6  rtl-sdr/COPYING
2fec66e8b4cd3d284f013184d504050faa785563563075e99e8330b70bda3718  rtl-sdr/include/reg_field.h
dad8d49c7b46ba05bb3b6bb2a5cec6022df98a53b9d69df139db055845bd1241  rtl-sdr/include/rtl-sdr_export.h
e97437079f7de47414b565b75ccf48a59f51e2d61709ee21980f93a35ea630c6  rtl-sdr/include/rtl-sdr.h
9471c092e280ccbfd40cc702995e96924ff654c600b3f366076f1412f295dc59  rtl-sdr/include/rtlsdr_i2c.h
ef6c31b8340344e7cfaad5fa7ee12b7269031424d5626b82bd27a134e60bfdb9  rtl-sdr/include/tuner_e4k.h
89ab90ac9c0b8b4b94bc3c72f809c2de1dd14673d97d47009c15a3c7508daa7d  rtl-sdr/include/tuner_fc0012.h
0791ef6036181b097999489924e310fefb3e10e04c9e50146b2afb3d162b7f1d  rtl-sdr/include/tuner_fc0013.h
b220e01fe566230e5b7223c52f9b631e1be43b053244ba46e64758ec7eb71bce  rtl-sdr/include/tuner_fc2580.h
f5b86dd01228141856545d2ebb9284ceaae1169d21a5f59279a140050c6cadf4  rtl-sdr/include/tuner_r82xx.h
8c872716cd6959b3cefb047c4808179b77bedb17dd9572ffc92445d3ded1275c  rtl-sdr/src/librtlsdr.c
0242517d58e2c6abc6355febfcb0549af10edebfe1f5720062522aaaadd8bc37  rtl-sdr/src/tuner_e4k.c
617f23821611b0071c5b5dfcc526cb000e49f218aa90a693a1a7d9e7921feddf  rtl-sdr/src/tuner_fc0012.c
75cb421993fc10c0ff2d4e389df46e6952add5cc5df063f56c60af08318b561f  rtl-sdr/src/tuner_fc0013.c
10c6be566bf902d59c45b10244a3b12ab5203348bddc050871128297813f3423  rtl-sdr/src/tuner_fc2580.c
4d890206ebdb4dff18bcf872a21f084200ba3190470965a864b661146ebbf6e3  rtl-sdr/src/tuner_r82xx.c
```
