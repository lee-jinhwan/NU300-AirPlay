# NU300 AirPlay 2 수신기

NU300(Android 7.0, API 24, armeabi-v7a)을 AirPlay 2(멀티룸)와 클래식 AirPlay 스피커로 만든다.
[Shairport Sync](https://github.com/mikebrady/shairport-sync) 5.6.3이 앱 `net.root2.airplay` 안에서 JNI
라이브러리로 돌고, AirPlay 2에 필요한 PTP 시계 [NQPTP](https://github.com/mikebrady/nqptp) 1.2.9는 UDP 319/320을
열어야 하므로 펌웨어의 root 서비스로 돈다.

엔진 빌드, 패치 0001~0010, NQPTP 패치는
[hkfuertes/shairport-android](https://github.com/hkfuertes/shairport-android) 0.3.1(`ff809e2`)에서 가져왔다.
이전의 순수 Java AirPlay 1 수신기(같은 패키지 이름, versionCode 1)를 대체하며, 그 코드는 이 저장소에 없다.

## shairport-android와 다른 점
- API 25 이상 대신 API 24, armeabi-v7a 전용 (`native/build-deps.sh`, `native/build-engine.sh`).
- 패치 `0011`: 출력 백엔드 `audiotrack`. Android 7에는 AAudio가 없어서 프레임을 JNI로 `android.media.AudioTrack`에
  넘기고, 출력 지연은 `AudioTrack.getTimestamp()`로 구한다. JNI 클래스는 `net.root2.airplay.Engine`이다.
- 패치 `0012`: 첫 바이트가 RTSP가 아닌 연결에는 `400`을 보내고 닫는다. 원본은 연결을 열어 둔다. 선탑재 앱
  `com.skt.prod.together`가 localhost에서 3초마다 AirPlay 포트를 두드리고 닫지 않아, 한 번마다 스레드와 소켓이
  하나씩 쌓였다(13분 뒤 258개, 파일 한도 1024개).
- 패치 `0013`: 두 번째 송신 기기가 이어받을 때 수신기가 멈추지 않는다. `get_play_lock`은 `principal_conn_lock`을 쥔 채
  첫 연결의 스레드를 취소하고 끝나기를 기다린다. Bionic용 취소 심(0002)에서는 그 스레드의 `read()`가 `EINTR`만
  돌려주는데, 스레드는 이를 읽기 오류로 보고 루프를 나와 `release_play_lock()`을 불렀고, 이 함수는 자기를 기다리는
  쪽이 쥔 잠금을 기다렸다. 두 스레드가 `conns_lock`까지 잡은 채 멈춰서, 앱을 다시 시작할 때까지 이후의 모든 연결이
  응답을 받지 못했다. 이제 `read()`가 `EINTR`을 돌려주면 취소 여부를 확인하고, `release_play_lock()`도 기다리는 동안
  확인한다. 테스트: `tools/preempt_test.py <host> 7000 3` (클래식 송신 기기 두 대를 흉내 낸다. versionCode 12에서는
  실패, 13에서는 통과).
- FFmpeg에 `pcm_s16be` 디코더도 넣는다. L16을 알리는 송신 쪽(pyatv, Home Assistant)에 필요하다.
- 앱은 javac/d8/aapt2로 빌드하는 순수 Java이고(`app/build.sh`) 플랫폼 키로 서명한다. Gradle과 Kotlin은 쓰지 않는다.
- `su`를 쓰지 않는다. 앱은 NQPTP를 시작하지 않고, 펌웨어 서비스가 만든 `/dev/shm/nqptp`를 읽기만 한다.
  `service_type = "auto"`: 시작할 때 이 파일이 있으면 AirPlay 2, 없으면 클래식 AirPlay로 동작한다.

## 폴더 구성
- `Dockerfile`, `native/`: 엔진(`libshairport_sync.so`)과 NQPTP(`libnqptp.so`, 실제로는 실행 파일).
- `app/`: Android 앱.

  | 클래스 | 역할 |
  |---|---|
  | `AirplayService`, `BootReceiver` | 앱 프로세스에서 엔진 시작, 부팅 시 자동 시작 |
  | `Engine` | JNI: `NsdManager`를 통한 mDNS, 재생 정보, AudioTrack |
  | `NowPlaying`, `NowPlayingActivity` | 재생 상태와 재생 화면 |
  | `VolumeLink`, `Ducking` | 볼륨 연동, 음성비서 동작 중 음량 감소 |
  | `Lights` | LED 조명 |
  | `Lyrics`, `Lrc` | 가사 검색과 LRC 파싱 |

- `app/test/`, `app/test.sh`: 기기 없이 도는 테스트.
- `firmware/`: AirPlay 2를 위해 펌웨어에 넣는 것. `nqptp.rc`(init 서비스), `label-system-file.bin`(SELinux 라벨),
  NQPTP 실행 파일과 `nqptp.rc`를 system 이미지에 써넣는 `debugfs.cmd`(저장소 루트에서
  `debugfs -w -f firmware/debugfs.cmd system.img`로 실행). OTA 패키지 조립과 서명은 이 저장소에서 다루지 않는다.
- `tools/preempt_test.py`: 두 번째 송신 기기가 이어받는 상황을 실제 스피커에 시험한다.
- `build/`, `app/out/`: 빌드 산출물. git에 넣지 않는다.

## 빌드
필요한 것: Docker(엔진), OpenJDK 21과 Android SDK(build-tools 34.0.0, platform android-34), 플랫폼 서명 키.
`app/build.sh`는 Homebrew 설치 경로(`/opt/homebrew`)를 쓴다.

```sh
# 1. 엔진: docker로 빌드 -> build/jniLibs/armeabi-v7a/*.so
#    다른 컨텍스트를 쓰려면 DOCKER_CONTEXT_NAME=<이름>
./native/build.sh

# 2. 데스크톱 테스트
./app/test.sh

# 3. 앱: 서명 키는 $NU300_CERT_DIR에서 읽는다
#    (필요한 파일 platform.pk8, platform.x509.pem)
./app/build.sh <versionCode> <versionName>     # -> app/out/nu300-airplay-v<vc>-platform.apk
```

엔진을 고치지 않았다면 이미 있는 `build/jniLibs/`를 그대로 쓰고 2번부터 하면 된다.

## 볼륨 (versionCode 5 이상)
`VolumeLink`: 송신 기기의 볼륨 슬라이더와 스피커의 음악 볼륨(`STREAM_MUSIC`, 0~100)을 하나로 묶는다.
- Shairport는 최대 크기로 재생하고(`ignore_volume_control = "yes"`), 송신 쪽 볼륨을 `ssnc/pvol` 메타데이터로 루프백
  UDP에 보낸다. 앱은 이 값으로 음악 볼륨을 정한다(-30~0dB를 0~최대에 선형 대응, -144는 0).
- 스피커에서 바꾼 볼륨(음성, 터치)은 `Engine.remoteVolume`으로 송신 기기에 돌려보낸다. AirPlay 2에서만 된다.
- 버전 5는 양쪽의 모든 이벤트에 바로 반응해서 서로의 지난 값을 쫓아다녔다(슬라이더를 움직이는 동안 볼륨이 오르내림).
  버전 6부터는 스피커 볼륨이 0.4초 동안 그대로이고 송신 쪽이 1초 동안 조용해야 송신 기기에 알린다. 그 뒤 1.5초 동안은
  송신 쪽 보고를 붙잡아 두고 마지막 값만 적용한다(Shairport가 0.09 단위로 나눠 알리기 때문).
- 송신 기기에서 스피커로 가는 방향은 버전 5에서 동작을 확인했다(08:45). 버전 6은 실제 송신 기기로 아직 확인하지 않았다.

## 재생 화면 (versionCode 7)
`NowPlayingActivity`는 Apple의 재생 화면을 따랐다.
- 배경: 흐리게 만든 앨범아트(32x32로 줄여 박스 블러 3회 후 확대) 위에 어두운 막.
- 앨범아트: 둥근 모서리와 그림자. 일시정지하면 88%로 줄어든다.
- 글자: 제목(최대 두 줄), 아티스트, 앨범을 세 단계 밝기의 흰색으로 표시.
- 진행 표시: 얇고 둥근 선, 지난 시간과 남은 시간.

재생 중 화면은 기기에서 확인했고, 일시정지 상태와
앨범아트가 없는 곡은 확인하지 않았다.

## 조명 (versionCode 8)
`Lights`: AirPlay 재생 중 스피커의 RGB LED 7개가 앨범아트의 색과 소리의 크기를 따라 천천히 바뀐다.
- 하드웨어: i2c `3-003c`의 IS31FL3236. `/sys/bus/i2c/devices/3-003c/brset`에 값 21개(LED 1~7의 `r g b`, 0~255)를 한 번에
  쓰면 모두 바뀐다(누구나 쓸 수 있는 파일, 커널 드라이버는 `drivers/leds/leds-is31fl32xx.c`). 현재 값은
  `/sys/class/leds/{red,green,blue}0N/brightness`로 읽는다. 기기 모듈의 `mood_light` 명령은 정해진 색 이름과
  깜빡임만 알기 때문에 앱이 이 파일에 직접 쓴다.
- 색: 앨범아트에서 가장 강한 색상 3개(색상을 12구간으로 나눠 채도x명도로 가중, 채도는 최소 0.7). 색이 거의 없거나
  앨범아트가 없으면 따뜻한 흰색. 14초에 한 바퀴 돈다.
- 밝기: `Engine.audioWrite`가 모든 버퍼를 실제로 들릴 시각(AudioTrack의 지연)과 함께 `Lights.audio`에 넘기므로 빛이
  들리는 소리에 맞는다. 크기는 주로 160Hz 아래를 보고, 천천히 변하는 최댓값으로 정규화한다. 빠르게 밝아지고 천천히
  어두워지며, 감마 2, 최대 220/255. 소리가 없으면 35%, 일시정지면 20%.
- 시작할 때의 LED 값을 끝날 때 되돌린다(비정상 종료 뒤에는 `files/lights.restore`로 복구). LED 1번이나 4번의 값이 앱이
  쓴 값과 다르면 스피커가 LED를 쓰는 중(음성비서, 무드등)으로 보고, 2.4초 동안 변화가 없을 때까지 기다렸다가 서서히
  다시 켠다.
- 기기에서 확인(2026-11-22): LED 값이 음악을 따라 움직이고(3초 동안 빨강 48~132) 곡이 바뀌면 색도 바뀐다. 스피커 대신
  adb로 모두 0을 써서 양보 동작을 시험하니 0.4초 안에 알아채고 2.5초 동안 건드리지 않다가 다시 켰다.
- 확인하지 않은 것: 눈으로 본 느낌, 실제 음성비서나 무드등과의 양보, 재생이 끝날 때의 복구.

## 진행 표시 (versionCode 9)
송신 기기는 재생 위치를 가끔만 알린다(새 곡, 탐색, 일시정지). 그런데 Shairport의 메타데이터 허브는 볼륨, 앨범아트,
상태가 바뀔 때마다 이미 지난 그 보고를 다시 담아 `Engine.nowPlaying`을 부른다. 버전 8까지는 `NowPlaying.update`가 이를
매번 새 보고로 받아들여서, 볼륨이나 앨범아트가 바뀔 때마다 진행 표시가 뒤로 튀었다. 버전 9부터는 직전과 다른 보고만
받아들인다. 그 외에는 재생 중이면 위치가 계속 흐르고, 일시정지면 멈춰 있다.
- 테스트: `app/test.sh` (`app/test/NowPlayingTest.java`, 옛 코드에서는 실패하고 새 코드에서는 통과).
- 기기에서 162.6초 보고 후 80초 뒤 화면은 4:01이었다(예상 4:02). 송신 기기의 화면과는 비교하지 않았다.

## 음성비서 응답 중 음량 줄이기 (versionCode 10)
스피커의 음성비서("아리야")가 듣고 답하는 동안 AirPlay를 5%로 줄였다가 되돌린다.
- 받는 쪽, `Ducking`: 브로드캐스트 `net.root2.airplay.DUCK`(`on`, `level`, `hold_ms`)을 받아 이 앱의 AudioTrack 음량만
  서서히 바꾼다(줄일 때 250ms, 되돌릴 때 800ms). 보내는 쪽에는 `android.permission.DUMP`가 있어야 한다(system uid나
  adb shell). `STREAM_MUSIC`은 건드리지 않아서 답변은 평소 크기로 나오고 송신 기기의 슬라이더도 움직이지 않는다.
  `off`가 오지 않아도 `hold_ms`가 지나면 음악이 돌아온다.
- 보내는 쪽: 패치한 스피커 앱 `com.skt.aidev.nuguspk_300` 2130410의 `net.root2.nudiag.Duck` 클래스
  (`nu300-ota-build/spk-diag`).
  - 줄이는 신호: 웨이크워드(`Diag.onWake`), `ASR.Recognize`.
  - 이어지는 상태 신호: `ASR.NotifyResult`, `TTS.SpeechStarted`.
  - 푸는 조건: `TTS.SpeechFinished`/`SpeechStopped`의 0.8초 뒤, `ASR.ListenTimeout`, 또는 상태별 제한 시간.
  - 오프라인 검사 20개가 그 폴더의 `run-harness.sh`에 있다.
- adb 시험: `am broadcast -a net.root2.airplay.DUCK -p net.root2.airplay --ez on true --ef level 0.05 --el hold_ms 5000`
- 기기에서 확인(2026-11-22): adb 브로드캐스트로 곡이 0에서 -26dB(5%)로 내려갔다가 유지 시간 뒤 돌아왔다. 진단
  명령(`diag.sh tts`)으로 말하게 한 문장에서는 말하는 동안 줄었다가 `SpeechFinished` 0.8초 뒤 풀렸다.
- 확인하지 않은 것: 실제로 "아리야"라고 부른 경우(웨이크워드 경로는 오프라인 검사만 했다).

## 가사 (versionCode 11 이상)
가사를 찾으면 재생 화면에 "가사" 버튼이 나온다. 누르면 곡 정보 자리에 가사가 나오고 "가사 닫기"로 돌아간다. 선택은 곡이
바뀌어도 유지된다.
- **출처:** AirPlay는 가사를 보내지 않고(제목, 아티스트, 앨범, 길이, 앨범아트만 온다), Apple Music의 가사는 수신기에서 쓸
  수 없다. 그래서 `Lyrics`가 곡마다 한 번 무료 공개 데이터베이스 LRCLIB(`https://lrclib.net`, 키 없음)에 묻는다. 먼저
  제목, 아티스트, 앨범, 길이로 `/api/get`을, 다음에 `/api/search`를 부른다(제목에서 "(…)"와 " - …"를 뗀 것으로도 검색).
  결과는 최근 30곡까지 메모리에 둔다.
- **외부 전송: 재생한 곡마다 제목, 아티스트, 앨범, 길이가 LRCLIB로 전송된다.**
- 시간 정보가 있는 가사(`Lrc`, LRC 형식)는 길이가 곡과 3초 이내로 맞는 항목의 것만 쓴다. 부르는 줄은 흰색으로 화면
  가운데에 두고 0.3초 먼저 표시한다. 시간 정보가 없으면 손으로 넘기는 일반 텍스트로 보여준다. 시각은 오디오 시계가 아니라
  `NowPlaying`(송신 기기의 마지막 위치 보고를 이어 간 값)에서 가져온다.
- LRC 파서는 `app/test.sh`가 시험한다.
- 기기에서 확인(2026-11-22, 한국어 곡 하나): 시간 정보가 있는 62줄을 찾았고, 버튼이 나타나 누르니 가사가 열렸다. 1:02와
  1:16에 강조된 줄이 LRC 시각과 맞았다(1:00.51과 1:05.90, 다음은 1:16.99). LRCLIB에 없는 곡("HAPPY TOGETHER", 228초)에는
  버튼이 나오지 않는다.
- 확인하지 않은 것: 일반 텍스트 가사만 있는 곡, 탐색한 뒤의 시간 맞춤, 귀로 들은 타이밍(화면 캡처로 줄이 맞는지만 봤다).
- **현지화된 이름 (versionCode 12):** Apple Music이 한국어로 설정된 송신 기기는 현지화된 이름("최예나"의 "캐치 캐치")을
  보내는데, LRCLIB에는 대부분 원래 이름("YENA"의 "Catch Catch")으로 있다. 그래서 버전 11은 한국·일본 곡의 가사를 거의 찾지
  못했다. 받은 이름으로 시간 정보가 있는 가사를 찾지 못하면 `Lyrics.originalNames`가 Apple의 iTunes Search
  API(`itunes.apple.com/search`, US·JP 카탈로그, 키 없음)에 "제목 아티스트"를 묻고, 카탈로그마다 길이가 2초 이내로 맞는 첫
  결과의 이름으로 LRCLIB에 다시 묻는다.
  - **외부 전송: 이런 곡은 제목과 아티스트가 Apple에도 전송된다.**
  - 길이가 맞는 첫 결과만 쓴다. 길이가 같은 뒤쪽 결과는 대개 같은 아티스트의 다른 곡이다.
  - KR 카탈로그는 이 API에서 아무것도 돌려주지 않아서(2026-11-22 확인) US와 JP를 쓴다.
  - 기기에서 확인: "네모의 꿈"을 "IU"의 "Square's dream"으로 찾아 시간 정보가 있는 40줄을 얻었고, 첫 줄들이 그 곡의
    가사였다.
  - 여전히 안 되는 경우: LRCLIB에 어떤 이름으로도 없는 곡, 시간 정보가 없는 곡(최예나의 "사쿠란보" -> YENA의
    "Sakuranbo": 일반 텍스트만 있음).
- 검색은 곡이 바뀌고 0.6초 뒤에 시작하고, 그사이 곡이 다시 바뀌면 버린다(허브가 새 제목을 새 길이보다 조금 먼저 주기
  때문이다. 버전 11은 옛 길이로 한 번 검색을 보냈다).

### 빌드 주의
d8 8.2는 javac 21이 합성 메서드에 붙이는 `MethodParameters`에서 죽는다. private 중첩 클래스에는 명시적 생성자가 있어야
하고(없으면 `Outer$1`이 생긴다), `Comparator<T>`는 `Comparator<Object>`로 써야 한다(아니면 브리지 메서드가 생긴다). 첫 번째
경우는 `app/build.sh`가 미리 잡아낸다.

## 포트
| 포트 | 프로토콜 | 사용하는 쪽 | 필요한 것 |
|---|---|---|---|
| 5000 | TCP | 앱, 클래식 AirPlay (RTSP) | 없음 |
| 7000 | TCP | 앱, AirPlay 2 (RTSP) | 없음 |
| 319, 320 | UDP | NQPTP (PTP event/general) | root: 펌웨어 서비스 `nqptp` |
| 9000 | UDP, localhost | NQPTP 제어, 앱이 보냄 | 없음 |
| 5353 | UDP | Android의 mdnsd (`_raop._tcp`, `_airplay._tcp`) | 없음 |

기기에 포트를 막는 패킷 필터는 없다(클래식 AirPlay의 5000번은 LAN에서 접속된다). "포트를 연다"는 것은 319/320을 열 권한으로
NQPTP를 돌린다는 뜻이다.

## 기기 이름과 ID
이름은 `NUGU <Wi-Fi MAC의 마지막 16진수 6자리>`이고, AirPlay 기기 ID는 Wi-Fi MAC(`wlan0`)이다. MAC을 읽을 수 없으면
`ANDROID_ID`를 쓴다. `NU300_123456`는 `NUGU 123456`로 보인다.

## 확인 상태 (2026-11-22, `NU300_123456`)
기기에서 확인한 것:
- 펌웨어 28520705를 OTA로 설치했다. 기기가 28520705를 보고하고, 펌웨어를 다시 제공받지 않는다.
- `nqptp` 서비스가 root로 돌고(`u:r:nu300ctrl:s0`), UDP 319/320이 열려 있으며 `/dev/shm/nqptp`가 있다. Mac에서 UDP 319/320으로
  보내면 port-unreachable이 오지 않는다(321은 온다).
- 앱 versionCode 4: "Startup in AirPlay 2 mode" 로그, TCP 7000 대기, `_airplay._tcp`와 `_raop._tcp`가 `NUGU 123456`로 보인다.
  `GET /info`는 200과 기기 ID `02:00:00:12:34:56`를 돌려준다.
- 클래식 AirPlay(펌웨어 설치 전, 앱 v3): pyatv로 보낸 12초 음이 AudioTrack으로 재생됐다. 동기 오차 -0.01ms, 누락되거나 늦은
  패킷 없음.
- iPhone에서 AirPlay 2: 버퍼 재생(AAC 48kHz), 볼륨, 재생 화면, 조명.

확인하지 않은 것:
- HomePod 그룹과의 멀티룸 동기를 귀로 듣는 것. pyatv로는 시험할 수 없다. pyatv는 NTP 타이밍을 요구하는데 Shairport Sync는
  PTP만 지원해서 501로 답한다.
- 긴 재생, Wi-Fi 절전.
- 이 오디오 HAL의 `AudioTrack.getTimestamp()`가 정밀한 멀티룸 동기에 충분히 정확한지. HomePod보다 빠르거나 늦게 들리면
  `AirplayService.config()`에 `audio_backend_latency_offset_in_seconds`를 넣는다.

## 출처와 라이선스
- [hkfuertes/shairport-android](https://github.com/hkfuertes/shairport-android) 0.3.1(`ff809e2`), Miguel Fuertes:
  `native/patches/shairport-sync/0001`~`0010`, `native/patches/nqptp/`, `native/patches/README.md`를 가져왔고,
  `Dockerfile`, `native/build-deps.sh`, `native/build-engine.sh`는 가져와 고쳤다. 원본 저장소에는 라이선스 표시가
  없다(2026-12-25 확인). 이 부분의 권리는 원저작자에게 있으며, 이 저장소가 사용 허락을 대신 주지 않는다.
- [Shairport Sync](https://github.com/mikebrady/shairport-sync)(Mike Brady 외)와
  [NQPTP](https://github.com/mikebrady/nqptp)(GPL-2.0): 소스는 빌드할 때 내려받는다. 각자의 라이선스를 따른다.
- FFmpeg, OpenSSL 등 엔진에 들어가는 라이브러리도 각자의 라이선스를 따른다. 버전은 `Dockerfile`에 있다.
- 이 저장소 전체에 적용되는 라이선스는 정하지 않았다.

SK텔레콤, Apple과 관계없는 개인 프로젝트다.
