# NU300 AirPlay 2 receiver

AirPlay 2 (multi-room) and classic AirPlay for the NU300 (Android 7.0, API 24, armeabi-v7a).
[Shairport Sync](https://github.com/mikebrady/shairport-sync) 5.6.3 runs inside the app
`net.root2.airplay` as a JNI library; [NQPTP](https://github.com/mikebrady/nqptp) 1.2.9, the PTP clock
AirPlay 2 needs, runs as a root service in the firmware because it binds UDP 319 and 320.

Engine build, patches 0001–0010 and the NQPTP patches come from
[hkfuertes/shairport-android](https://github.com/hkfuertes/shairport-android) 0.3.1 (`ff809e2`, reference copy in
`shairport-android`). Replaces the pure-Java AirPlay 1 receiver in `../nu300-airplay`
(same package name, versionCode 1).

## What differs from shairport-android
- API 24 instead of 25+, armeabi-v7a only (`native/build-deps.sh`, `native/build-engine.sh`).
- Patch `0011`: output backend `audiotrack`. Android 7 has no AAudio, so the frames go through JNI to
  `android.media.AudioTrack`; the output delay comes from `AudioTrack.getTimestamp()`. The JNI class is
  `net.root2.airplay.Engine`.
- FFmpeg also builds the `pcm_s16be` decoder: senders that announce L16 (pyatv, Home Assistant) need it.
- The app is plain Java built with javac/d8/aapt2 (`app/build.sh`), platform-signed, no Gradle or Kotlin.
- No `su`: the app never starts NQPTP. It reads `/dev/shm/nqptp`, which the firmware service creates.
  `service_type = "auto"`: AirPlay 2 when that file exists at start, classic AirPlay otherwise.

## Layout
- `Dockerfile`, `native/`: the engine (`libshairport_sync.so`) and NQPTP (`libnqptp.so`, an executable).
- `app/`: `AirplayService` (starts the engine in the app process), `Engine` (JNI: mDNS through `NsdManager`,
  now playing, AudioTrack), `NowPlaying` + `NowPlayingActivity` (the screen), `BootReceiver`.
- Firmware side: `nu300-firmware/working/airplay2/` (`sysroot/etc/init/nqptp.rc`,
  `sysroot/bin/nqptp`).

## Build
```sh
# engine, on the NAS docker daemon (about 6 min the first time)
unset HTTPS_PROXY HTTP_PROXY https_proxy http_proxy ALL_PROXY all_proxy NODE_USE_ENV_PROXY
docker buildx build --platform linux/amd64 --target jnilibs --output type=local,dest=build/jniLibs .
# app
./app/build.sh <versionCode> <versionName>     # -> app/out/nu300-airplay-v<vc>-platform.apk
```

## Ports
| port | protocol | who | needs |
|---|---|---|---|
| 5000 | TCP | app, classic AirPlay (RTSP) | nothing |
| 7000 | TCP | app, AirPlay 2 (RTSP) | nothing |
| 319, 320 | UDP | NQPTP (PTP event/general) | root: firmware service `nqptp` |
| 9000 | UDP, localhost | NQPTP control, from the app | nothing |
| 5353 | UDP | Android's mdnsd (`_raop._tcp`, `_airplay._tcp`) | nothing |

The device has no packet filter in the way (classic AirPlay on 5000 is reachable from the LAN). "Opening the
ports" means running NQPTP with the right to bind 319/320.

## Device identity
Name `NUGU <last 6 hex digits of the Wi-Fi MAC>`; AirPlay device ID = the Wi-Fi MAC (`wlan0`), falling back to
`ANDROID_ID`. Unit `NU300_123456` advertises `NUGU 123456`.
