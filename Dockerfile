# syntax=docker/dockerfile:1
# NU300 AirPlay 2 engine: Shairport Sync (JNI library) + NQPTP for armeabi-v7a, Android 7.0 (API 24).
# Based on hkfuertes/shairport-android 0.3.1 (ff809e2); same pinned sources and patches, plus
# native/patches/shairport-sync/0011 (AudioTrack output: API 24 has no AAudio).
#
#   docker build --target jnilibs --output build/jniLibs .
#   docker build --target src     --output build/src .

ARG DEBIAN=debian:bookworm@sha256:f37a335e82bca302e955fa39f9dfe28f1be618f016f8a2b56318e5a5111afc26

FROM ${DEBIAN} AS ndk
RUN apt-get update && apt-get install -y --no-install-recommends \
      autoconf automake autopoint bison bzip2 ca-certificates curl flex gettext libplist-utils \
      libtool make patch perl pkg-config python3 texinfo unzip xxd xz-utils \
    && rm -rf /var/lib/apt/lists/*
RUN curl -fsSL https://dl.google.com/android/repository/android-ndk-r27c-linux.zip -o /tmp/ndk.zip \
    && echo "090e8083a715fdb1a3e402d0763c388abb03fb4e  /tmp/ndk.zip" | sha1sum -c - \
    && unzip -q /tmp/ndk.zip -d /opt && rm /tmp/ndk.zip
ENV ANDROID_NDK_ROOT=/opt/android-ndk-r27c \
    PATH=/opt/android-ndk-r27c/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH

FROM ndk AS deps
RUN <<'EOS'
set -eu
mkdir /dl
get() { curl -fsSL "$2" -o "/dl/$1" && echo "$3  /dl/$1" | sha256sum -c -; }
get popt.tar.gz https://github.com/rpm-software-management/popt/archive/refs/tags/popt-1.19-release.tar.gz 6eb40d650526cb9fe63eb4415bcecdf9cf306f7556e77eff689abc5a44670060
get libconfig.tar.gz https://github.com/hyperrealm/libconfig/archive/refs/tags/v1.8.1.tar.gz e95798d2992a66ecd547ce3651d7e10642ff2211427c43a7238186ff4c372627
get libsodium.tar.gz https://download.libsodium.org/libsodium/releases/libsodium-1.0.20.tar.gz ebb65ef6ca439333c2bb41a0c1990587288da07f6c7fd07cb3a18cc18d30ce19
get libgpg-error.tar.bz2 https://gnupg.org/ftp/gcrypt/libgpg-error/libgpg-error-1.51.tar.bz2 be0f1b2db6b93eed55369cdf79f19f72750c8c7c39fc20b577e724545427e6b2
get libgcrypt.tar.bz2 https://gnupg.org/ftp/gcrypt/libgcrypt/libgcrypt-1.10.3.tar.bz2 8b0870897ac5ac67ded568dcfadf45969cfa8a6beb0fd60af2a9eadc2a3272aa
get libplist.tar.bz2 https://github.com/libimobiledevice/libplist/releases/download/2.7.0/libplist-2.7.0.tar.bz2 7ac42301e896b1ebe3c654634780c82baa7cb70df8554e683ff89f7c2643eb8b
get openssl.tar.gz https://www.openssl.org/source/openssl-3.0.15.tar.gz 23c666d0edf20f14249b3d8f0368acaee9ab585b09e1de82107c66e1f3ec9533
get ffmpeg.tar.gz https://github.com/FFmpeg/FFmpeg/archive/refs/tags/n8.1.2.tar.gz 9fd092511605bbebafe095ea6d38d9e40f34d12f7386e1258372df8be0576eb7
get util-linux.tar.xz https://www.kernel.org/pub/linux/utils/util-linux/v2.40/util-linux-2.40.4.tar.xz 5c1daf733b04e9859afdc3bd87cc481180ee0f88b5c0946b16fdec931975fb79
EOS
COPY native/build-deps.sh /usr/local/bin/
RUN build-deps.sh armeabi-v7a

FROM ndk AS engine-src
RUN <<'EOS'
set -eu
get() {
  curl -fsSL "https://github.com/mikebrady/$1/archive/$2.tar.gz" -o /tmp/src.tar.gz
  echo "$3  /tmp/src.tar.gz" | sha256sum -c -
  mkdir -p "/src/$1" && tar -xzf /tmp/src.tar.gz -C "/src/$1" --strip-components=1 && rm /tmp/src.tar.gz
}
get shairport-sync 7ce90d89529dd760488f20592a7cbff626672f6c f5b3b66f57197f11526de2e3c1c22e24ed6552e247242bf0ec89e5d3d7410dd5
get nqptp ab8fb67483411640fd7f1e193889482f2421c37c 3e90e2ea1f52f5c1559a5a46b2cdadb46ac6532a08a34f8cd7e77aa39f6a90c7
EOS
COPY native/patches /patches
RUN for d in shairport-sync nqptp; do \
      for p in /patches/$d/*.patch; do patch -d /src/$d -p1 < "$p" || exit 1; done; \
      (cd /src/$d && autoreconf -fi) || exit 1; \
    done

FROM scratch AS src
COPY --from=engine-src /src /

FROM deps AS engine
COPY --from=engine-src /src /src
COPY native/build-engine.sh /usr/local/bin/
RUN build-engine.sh armeabi-v7a

FROM scratch AS jnilibs
COPY --from=engine /out /
