# Source this file: puts the local JDK 17 and Gradle on PATH (no sudo needed).
# Install them first with scripts/toolchain.sh.
T="${DECIQUEUE_TOOLCHAIN:-$HOME/.local/share/deciqueue-toolchain}"
export JAVA_HOME="$T/jdk"
export PATH="$T/jdk/bin:$T/gradle-8.10.2/bin:$PATH"
