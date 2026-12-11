#!/usr/bin/env bash
# Installs JDK 17 (Temurin) and Gradle 8.10.2 under $HOME, for the JVM modules
# (:core, :fake, :conformance). The Android module is built by the emulator
# pool's builder (`droid build`), or by a local SDK when ANDROID_HOME is set.
set -euo pipefail
T="${DECIQUEUE_TOOLCHAIN:-$HOME/.local/share/deciqueue-toolchain}"
mkdir -p "$T" && cd "$T"
if [ ! -x jdk/bin/java ]; then
  curl -fsSL -o jdk.tgz "https://api.adoptium.net/v3/binary/latest/17/ga/linux/x64/jdk/hotspot/normal/eclipse"
  mkdir -p jdk && tar xzf jdk.tgz -C jdk --strip-components=1 && rm jdk.tgz
fi
if [ ! -x gradle-8.10.2/bin/gradle ]; then
  curl -fsSL -o gradle.zip "https://services.gradle.org/distributions/gradle-8.10.2-bin.zip"
  unzip -q gradle.zip && rm gradle.zip
fi
"$T/jdk/bin/java" -version
