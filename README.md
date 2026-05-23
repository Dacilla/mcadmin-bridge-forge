# McAdminBridge — Forge 1.20.1

A server-side Forge mod that bridges Liminal Industries (Forge 1.20.1) to the mcadmin dashboard. Posts player events (join/quit/chat/death/command) and server status to the dashboard API. Supports bidirectional Discord chat relay.

## Architecture

```
Liminal Server (alfie, Forge 1.20.1)
  └── McAdminBridge-forge.jar
        ├── POST /api/bridge/events       → dashboard (join/quit/chat/death/command/status)
        ├── GET  /api/bridge/discord      → dashboard (poll Discord→MC messages every 2s)
        └── VoicechatServerApi polling     → voice_connected events every 10s
```

## Critical: SRG Naming

Forge 1.20.1 uses **SRG naming** at runtime (`ModLauncher naming: srg`). All Minecraft class method access uses reflection with SRG names as primary lookups:

| Method | SRG Name | Class |
|--------|----------|-------|
| `getUUID()` | `m_20148_` | Entity |
| `getGameProfile()` | `m_36316_` | Player |
| `level()` | `m_9236_` | Entity |
| `dimension()` | `m_46472_` | Level |
| `getPlayers()` | `m_11314_` | PlayerList |
| `getPlayerList()` | `m_6846_` | MinecraftServer |
| `getMaxPlayers()` | `m_7022_` | MinecraftServer |
| `getAllLevels()` | `m_129785_` | MinecraftServer |
| `broadcastSystemMessage()` | `m_240416_` | PlayerList |
| `Component.literal()` | `m_237115_` | Component |
| `Component.getString()` | `m_130663_` | Component |

MCP names are included as fallbacks but SRG names are tried first.

## Build

Must be compiled on alfie (10.81.12.102) where the Forge 1.20.1 libraries are installed:

```bash
# From alfie:
BASE=/opt/minecraft/liminal/libraries
CP="/opt/minecraft/liminal/mods/voicechat-forge-1.20.1-2.5.30.jar"
for jar in $(find "$BASE" -name "*.jar" | grep -vE "slim\.jar|unpacked|bootstraplauncher|securejarhandler|JarJar"); do
  CP="$CP:$jar"
done

mkdir -p out
javac -proc:none -cp "$CP" -d out src/main/java/net/lexylou/mcadminbridge/McAdminBridgePlugin.java
cp -r src/main/resources/META-INF out/
cd out && jar cf McAdminBridge-forge.jar .
```

Or use `build.sh` after copying source to alfie.

## Deploy

```bash
# On alfie:
sudo cp McAdminBridge-forge.jar /opt/minecraft/liminal/mods/
sudo chown alex:alex /opt/minecraft/liminal/mods/McAdminBridge-forge.jar
sudo systemctl restart liminal
```

## Config

`/opt/minecraft/liminal/config/mcadmin_bridge-common.toml`:

```toml
endpoint = "http://10.81.12.68:8090/api/bridge/events"
token = "liminal-bridge-f7d2e3a8c191b64492ec078106cd75bf"
timeout-ms = 2500
```

## Key Gotchas

- **Config loading**: `ForgeConfigSpec.get()` returns defaults until Forge parses the TOML file. Must call in `onServerStarted`, NOT the `@Mod` constructor.
- **`@Mod` constructor**: Forge 1.20.1 expects a no-arg constructor. Use `ModLoadingContext.get().registerConfig()` instead of `container.addConfig()`.
- **Voice chat events**: `PlayerConnectedEvent` does NOT fire on backend servers behind a Velocity proxy. Use `VoicechatServerApi.getConnectionOf(uuid).isInstalled()` polling instead.
- **Event bus**: `MinecraftForge.EVENT_BUS.register(this)` for Forge events. Config events use `ModLoadingContext`, not the event bus.
