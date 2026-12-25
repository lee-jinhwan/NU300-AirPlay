# NU300 AirPlay 2 receiver

AirPlay 2 (multi-room) and classic AirPlay for the NU300 (Android 7.0, API 24, armeabi-v7a).
[Shairport Sync](https://github.com/mikebrady/shairport-sync) 5.6.3 runs inside the app
`net.root2.airplay` as a JNI library; [NQPTP](https://github.com/mikebrady/nqptp) 1.2.9, the PTP clock
AirPlay 2 needs, runs as a root service in the firmware because it binds UDP 319 and 320.

Engine build, patches 0001–0010 and the NQPTP patches come from
[hkfuertes/shairport-android](https://github.com/hkfuertes/shairport-android) 0.3.1 (`ff809e2`).
Replaces an earlier pure-Java AirPlay 1 receiver (same package name, versionCode 1), which is not in this repository.

## What differs from shairport-android
- API 24 instead of 25+, armeabi-v7a only (`native/build-deps.sh`, `native/build-engine.sh`).
- Patch `0011`: output backend `audiotrack`. Android 7 has no AAudio, so the frames go through JNI to
  `android.media.AudioTrack`; the output delay comes from `AudioTrack.getTimestamp()`. The JNI class is
  `net.root2.airplay.Engine`.
- Patch `0012`: a connection whose first bytes are not RTSP gets `400` and is closed. Upstream keeps it open; the
  preinstalled app `com.skt.prod.together` probes the AirPlay port from localhost every 3 seconds and never closes,
  which piled up one thread and one socket per probe (258 after 13 minutes, limit 1024 files).
- Patch `0013`: a second sender taking over no longer hangs the receiver. `get_play_lock` holds
  `principal_conn_lock` while it cancels and joins the first connection's thread; with the Bionic cancel shim (0002)
  that thread's `read()` only returns `EINTR`, it took that for a read error, left its loop and called
  `release_play_lock()`, which waits for the lock its joiner holds. Both threads hung with `conns_lock` taken, and
  every later connection got no answer until the app was restarted. `read()` returning `EINTR` now checks for the
  cancellation, and `release_play_lock()` does so while it waits. Test: `tools/preempt_test.py <host> 7000 3`
  (two imitated classic senders; fails on versionCode 12, passes on 13).
- FFmpeg also builds the `pcm_s16be` decoder: senders that announce L16 (pyatv, Home Assistant) need it.
- The app is plain Java built with javac/d8/aapt2 (`app/build.sh`), platform-signed, no Gradle or Kotlin.
- No `su`: the app never starts NQPTP. It reads `/dev/shm/nqptp`, which the firmware service creates.
  `service_type = "auto"`: AirPlay 2 when that file exists at start, classic AirPlay otherwise.

## Layout
- `Dockerfile`, `native/`: the engine (`libshairport_sync.so`) and NQPTP (`libnqptp.so`, an executable).
- `app/`: `AirplayService` (starts the engine in the app process), `Engine` (JNI: mDNS through `NsdManager`,
  now playing, AudioTrack), `NowPlaying` + `NowPlayingActivity` (the screen), `VolumeLink`, `Ducking`, `Lights`,
  `Lyrics` + `Lrc`, `BootReceiver`; `app/test/` and `app/test.sh`: tests that need no device.
- `firmware/`: what the firmware adds for AirPlay 2: `nqptp.rc` (the init service), `label-system-file.bin` (SELinux
  label) and `debugfs.cmd`, which writes both files into a system image (run from the repository root:
  `debugfs -w -f firmware/debugfs.cmd system.img`). Building and signing the OTA package is not part of this repository.
- `tools/preempt_test.py`: a second sender takes over, against a real speaker.
- `build/`, `app/out/`: build output, not in git.


## Build
```sh
# engine, on the NAS docker daemon (about 6 min the first time)
unset HTTPS_PROXY HTTP_PROXY https_proxy http_proxy ALL_PROXY all_proxy NODE_USE_ENV_PROXY
docker buildx build --platform linux/amd64 --target jnilibs --output type=local,dest=build/jniLibs .
# desktop tests
./app/test.sh
# app; signing keys from $NU300_CERT_DIR (platform.pk8, platform.x509.pem)
./app/build.sh <versionCode> <versionName>     # -> app/out/nu300-airplay-v<vc>-platform.apk
```

## Volume (versionCode 5+)
`VolumeLink`: the sender's volume slider and the speaker's music volume (`STREAM_MUSIC`, 0..100) are one volume.
Shairport plays at full scale (`ignore_volume_control = "yes"`) and reports the sender's volume as `ssnc/pvol`
metadata over loopback UDP; the app sets the music volume from it (-30..0 dB linear onto 0..max, -144 = 0).
A change made on the speaker (voice, touch) goes back to the sender through `Engine.remoteVolume`, AirPlay 2 only.
Version 5 reacted to every single event in both directions and the two sides chased each other's stale values
(the volume jumped up and down while the slider moved). Since version 6 (versionCode 6): the speaker's volume goes
to the sender only after it has been still for 0.4 s and the sender has been quiet for 1 s; for 1.5 s after that the
sender's reports are held and only the last one is applied (Shairport notifies the sender in 0.09 steps).
Sender to speaker was seen working on the device with version 5 (08:45). Version 6 is not confirmed with a sender yet.

## Now-playing screen (versionCode 7)
`NowPlayingActivity`, in the manner of Apple's: the artwork blurred as the background (32x32, three box-blur
passes, scaled up) under a dark scrim; the artwork with rounded corners and a shadow; title (up to two lines),
artist and album in white of three strengths; a thin rounded progress line with the elapsed and the remaining
time. Paused, the artwork shrinks to 88 %. Seen on the device while playing; the paused state and a track without artwork were not.

## Lights (versionCode 8)
`Lights`: while AirPlay plays, the speaker's seven RGB LEDs take their colours from the artwork and their
brightness from the sound, both changing slowly.
- Hardware: IS31FL3236 on i2c `3-003c`. One write of 21 values (`r g b` for LED 1..7, 0..255) to
  `/sys/bus/i2c/devices/3-003c/brset` sets them all (world-writable; the kernel driver is
  `drivers/leds/leds-is31fl32xx.c`); `/sys/class/leds/{red,green,blue}0N/brightness` read them back.
  The app writes that file itself: the device module's `mood_light` commands only know named colours and blinks.
- Colours: the artwork's three strongest hues (12 hue bins weighted by saturation x value, saturation at least 0.7),
  warm white for a cover with hardly any colour or none. They turn around the LEDs once in 14 s.
- Brightness: `Engine.audioWrite` hands every buffer to `Lights.audio` with the time it will be heard
  (AudioTrack's delay), so the light follows what is heard. Level = mostly below 160 Hz, normalised to a slow peak,
  quick up and slow down, gamma 2, at most 220 of 255. No sound: 35 %; paused: 20 %.
- The LEDs' values at the start are put back at the end (and after an unclean stop, from `files/lights.restore`).
  When LED 1 or 4 no longer holds what the app wrote, the speaker is using them (voice assistant, mood light):
  the app waits until they have been still for 2.4 s and fades in again from there.
- Checked on the device (2026-11-22): the LED values move with the music (48..132 on red within 3 s) and the
  palette changes with the track. Hand-back, with a write of all zeros from adb standing in for the speaker:
  noticed within 0.4 s, the LEDs left alone for 2.5 s, then faded in again. Not checked: how it looks, the
  hand-back with the real voice assistant or mood light, and the restore when playback ends.

## Progress (versionCode 9)
The sender reports the track position only now and then (a new track, a seek, a pause). Shairport's metadata hub
calls `Engine.nowPlaying` on every change (volume, artwork, state) and passes that same report each time, by then
out of date. Up to version 8 `NowPlaying.update` took every call as a fresh report, so each volume step or artwork
update threw the progress line back to the old position. Since version 9 only a report that differs from the
previous one is taken; otherwise the position runs on while playing and stands still while paused.
`app/test.sh` covers it (`app/test/NowPlayingTest.java`: fails on the old code, passes on the new).
On the device: 80 s after a report of 162.6 s the screen showed 4:01 (expected 4:02). Not compared with the
sender's own display.

## Ducking for the voice assistant (versionCode 10)
While the speaker's assistant listens and answers ("아리야"), AirPlay plays at 5 % and then returns.
- Receiver side, `Ducking`: the broadcast `net.root2.airplay.DUCK` (`on`, `level`, `hold_ms`; sender must hold
  `android.permission.DUMP`: system uid or adb shell) ramps this app's own AudioTrack gain (250 ms down, 800 ms up).
  `STREAM_MUSIC` is not touched, so the answer plays at the normal volume and the sender's slider does not move.
  Without an `off` the music returns after `hold_ms`.
- Sender side: the patched speaker app `com.skt.aidev.nuguspk_300` 2130410, class `net.root2.nudiag.Duck`
  (`nu300-ota-build/spk-diag`). Signals: wake word (`Diag.onWake`) / `ASR.Recognize`
  -> duck; `ASR.NotifyResult`; `TTS.SpeechStarted`; released 0.8 s after `TTS.SpeechFinished`/`SpeechStopped`,
  `ASR.ListenTimeout`, or a per-state deadline. 20 offline checks in its `run-harness.sh`.
- Test from adb: `am broadcast -a net.root2.airplay.DUCK -p net.root2.airplay --ez on true --ef level 0.05 --el hold_ms 5000`.
- Checked on the device (2026-11-22): the adb broadcast took the track from 0 to -26 dB (5 %) and back after the
  hold; a sentence spoken through the diag command (`diag.sh tts`) ducked for its length and released 0.8 s after
  `SpeechFinished`. Not checked: a spoken "아리야" (the wake-word path is covered by the offline checks only).

## Lyrics (versionCode 11+)
A "가사" button appears on the now-playing screen when lyrics were found for the track; it swaps the track's text
for the lyrics ("가사 닫기" goes back). The choice stays across tracks.
- Source: AirPlay carries no lyrics (the sender's now-playing info has title, artist, album, length, artwork only),
  and Apple Music's own are not available to a receiver. `Lyrics` asks LRCLIB (`https://lrclib.net`, a free public
  database, no key) once per track: `/api/get` with title, artist, album and length, then `/api/search` (also with
  the title stripped of "(…)" and " - …"). **The title, artist, album and length of each track played go to that
  service.** Results are kept in memory for the last 30 tracks.
- Timed lyrics (`Lrc`, the LRC format) are used only from an entry whose length is within 3 s of the track's; the
  line being sung is white and kept in the middle, 0.3 s early. Otherwise plain text, scrolled by hand.
  The time comes from `NowPlaying` (the sender's last position report carried on), not from the audio clock.
- `app/test.sh` covers the LRC parser.
- Checked on the device (2026-11-22, one Korean track): 62 timed lines found, the button appeared, a tap opened
  the lyrics, and the highlighted lines at 1:02 and 1:16 match the LRC times (1:00.51 and 1:05.90, next 1:16.99).
  A track that LRCLIB does not have ("HAPPY TOGETHER", 228 s) shows no button. Not checked: a track with plain
  lyrics only, how well the timing holds after a seek, the timing by ear (the screenshots only show the right line).
- **Localised names (versionCode 12).** A sender whose Apple Music is set to Korean gives localised names
  ("캐치 캐치" by "최예나"), while LRCLIB mostly has the original ones ("Catch Catch" by "YENA"), so version 11 found
  lyrics for few Korean and Japanese tracks. When the given names find no timed lyrics, `Lyrics.originalNames` asks
  Apple's iTunes Search API (`itunes.apple.com/search`, US and JP catalogues, no key) for "title artist" and takes,
  per catalogue, the first result whose length is within 2 s; LRCLIB is then asked again under those names.
  **So the title and artist of such tracks also go to Apple.** Only the first matching result is used: a later
  one of the same length is usually another song by the same artist. The KR catalogue returns nothing from this
  API (checked 2026-11-22), which is why US and JP are used.
  Seen on the device: "네모의 꿈" found as "Square's dream" by "IU", 40 timed lines, and the entry's first lines are
  that song's. Still without lyrics: tracks LRCLIB does not have under any name, or has without times
  ("사쿠란보" by 최예나 -> "Sakuranbo" by YENA: plain text only).
- A lookup starts 0.6 s after a track change and is dropped if the track changed again meanwhile (the hub gives the
  new title a moment before the new length; version 11 sent one lookup with the old length).
- Build note: d8 8.2 crashes on javac 21's `MethodParameters` for synthetic methods. A private nested class needs
  an explicit constructor (else `Outer$1`), and a `Comparator<T>` must be `Comparator<Object>` (else a bridge method).
  `app/build.sh` fails early on the first case.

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

## Status (2026-11-22, unit `NU300_123456`)
Checked on the device:
- Firmware 28520705 installed through OTA; the unit reports 28520705 and is not offered firmware again.
- `nqptp` service running as root (`u:r:nu300ctrl:s0`), UDP 319 and 320 bound, `/dev/shm/nqptp` present.
  From the Mac, UDP 319/320 give no port-unreachable (321 does).
- App versionCode 4: "Startup in AirPlay 2 mode", TCP 7000 listening, `_airplay._tcp` and `_raop._tcp` advertised as
  `NUGU 123456`, `GET /info` answers 200 with the device ID `02:00:00:12:34:56`.
- Classic AirPlay (before the firmware, app v3): a 12 s tone from pyatv played through AudioTrack,
  sync error -0.01 ms, no missing or late packets.
- AirPlay 2 from an iPhone: buffered playback (AAC 48 kHz), volume, now-playing screen and lights
  (recorded in `FIRMWARE-28520705-AIRPLAY2.md`, section 6).

Not checked:
- Multi-room sync by ear with a HomePod group.
  pyatv cannot test it: it asks for NTP timing, which Shairport Sync answers with 501 (it supports PTP only).
- Long sessions, Wi-Fi power save.
- Whether `AudioTrack.getTimestamp()` on this audio HAL is accurate enough for tight multi-room sync.
  If the speaker is audibly early or late against a HomePod, set `audio_backend_latency_offset_in_seconds`
  in `AirplayService.config()`.
