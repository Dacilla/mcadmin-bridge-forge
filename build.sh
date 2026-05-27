#!/bin/bash
# Build McAdminBridge for Forge 1.20.1 on alfie
set -e

SERVER_BASE="/opt/minecraft/liminal"
FORGE_VER="1.20.1-47.4.13"
LIBS="$SERVER_BASE/libraries"

FORGE_JAR="$LIBS/net/minecraftforge/forge/$FORGE_VER/forge-$FORGE_VER-universal.jar"
SRG_JAR="$LIBS/net/minecraft/server/1.20.1-20230612.114412/server-1.20.1-20230612.114412-srg.jar"

# Build classpath from the actual server classpath minus bootstrapper stuff
CP="$FORGE_JAR:$SRG_JAR"
CP="$CP:$LIBS/net/minecraftforge/eventbus/6.0.5/eventbus-6.0.5.jar"
CP="$CP:$LIBS/net/minecraftforge/forgespi/7.0.1/forgespi-7.0.1.jar"
CP="$CP:$LIBS/net/minecraftforge/fmlloader/$FORGE_VER/fmlloader-$FORGE_VER.jar"
CP="$CP:$LIBS/net/minecraftforge/fmlcore/$FORGE_VER/fmlcore-$FORGE_VER.jar"
CP="$CP:$LIBS/net/minecraftforge/javafmllanguage/$FORGE_VER/javafmllanguage-$FORGE_VER.jar"
CP="$CP:$LIBS/net/minecraftforge/coremods/5.2.4/coremods-5.2.4.jar"
CP="$CP:$LIBS/cpw/mods/modlauncher/10.0.9/modlauncher-10.0.9.jar"
CP="$CP:$LIBS/net/minecraftforge/unsafe/0.2.0/unsafe-0.2.0.jar"
CP="$CP:$LIBS/net/minecraftforge/mergetool/1.1.5/mergetool-1.1.5-api.jar"
CP="$CP:$LIBS/net/minecraftforge/accesstransformers/8.0.4/accesstransformers-8.0.4.jar"
CP="$CP:$LIBS/com/electronwill/night-config/core/3.6.4/core-3.6.4.jar"
CP="$CP:$LIBS/com/electronwill/night-config/toml/3.6.4/toml-3.6.4.jar"
CP="$CP:$LIBS/com/mojang/logging/1.1.1/logging-1.1.1.jar"
CP="$CP:$LIBS/com/mojang/brigadier/1.1.8/brigadier-1.1.8.jar"
CP="$CP:$LIBS/com/google/gson/gson/2.10/gson-2.10.jar"
CP="$CP:$LIBS/com/google/guava/guava/31.1-jre/guava-31.1-jre.jar"
CP="$CP:$LIBS/com/google/guava/failureaccess/1.0.1/failureaccess-1.0.1.jar"
CP="$CP:$LIBS/com/mojang/authlib/4.0.43/authlib-4.0.43.jar"
CP="$CP:$LIBS/com/mojang/datafixerupper/6.0.8/datafixerupper-6.0.8.jar"
CP="$CP:$LIBS/com/mojang/blocklist/1.0.10/blocklist-1.0.10.jar"
CP="$CP:$LIBS/org/slf4j/slf4j-api/2.0.1/slf4j-api-2.0.1.jar"
CP="$CP:$LIBS/org/apache/logging/log4j/log4j-api/2.19.0/log4j-api-2.19.0.jar"
CP="$CP:$LIBS/org/apache/logging/log4j/log4j-core/2.19.0/log4j-core-2.19.0.jar"
CP="$CP:$LIBS/org/apache/logging/log4j/log4j-slf4j2-impl/2.19.0/log4j-slf4j2-impl-2.19.0.jar"
CP="$CP:$LIBS/org/apache/commons/commons-lang3/3.12.0/commons-lang3-3.12.0.jar"
CP="$CP:$LIBS/commons-io/commons-io/2.11.0/commons-io-2.11.0.jar"
CP="$CP:$LIBS/it/unimi/dsi/fastutil/8.5.9/fastutil-8.5.9.jar"
CP="$CP:$LIBS/org/joml/joml/1.10.5/joml-1.10.5.jar"
CP="$CP:$LIBS/net/jodah/typetools/0.6.3/typetools-0.6.3.jar"
CP="$CP:$LIBS/io/netty/netty-all/4.1.82.Final/netty-all-4.1.82.Final.jar"

SRC="/tmp/forge-bridge-src"
rm -rf /tmp/forge-bridge-out "$SRC"
mkdir -p /tmp/forge-bridge-out "$SRC"

# Wait for source files to arrive
while [ ! -f "$SRC/.ready" ]; do sleep 1; done

echo "=== Compiling Forge 1.20.1 bridge ==="
javac -proc:none -cp "$CP" -d /tmp/forge-bridge-out $(find "$SRC" -name "*.java" | sort) 2>&1

echo "=== Packaging JAR ==="
cp -r "$SRC/main/resources/"* /tmp/forge-bridge-out/ 2>/dev/null || true
cd /tmp/forge-bridge-out
jar cf /tmp/McAdminBridge-forge.jar .
echo "=== Done: /tmp/McAdminBridge-forge.jar ==="
