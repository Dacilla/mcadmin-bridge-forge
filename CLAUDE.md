# CLAUDE.md

This file provides guidance to Claude Code when working with this repository.

## What This Is

A Forge 1.20.1 server-side mod that bridges the Liminal Industries Minecraft server to the mcadmin dashboard. Posts player events and server status to the dashboard API, supports bidirectional Discord chat relay, and voice chat presence tracking.

## Project Structure

```
mcadmin-bridge-forge/
├── src/main/java/net/lexylou/mcadminbridge/
│   └── McAdminBridgePlugin.java    # Main mod class (~540 lines)
├── src/main/resources/META-INF/
│   └── mods.toml                   # Forge mod metadata
├── build.sh                        # Compile on alfie
└── README.md
```

Single-class mod. The entire plugin is one Java file — no complex class hierarchy.

## Architecture

- **Forge event subscription**: `@SubscribeEvent` methods registered on `MinecraftForge.EVENT_BUS`
- **Dashboard communication**: Java `HttpClient` POST/GET to `http://10.81.12.68:8090/api/bridge/events`
- **Voice chat**: `@ForgeVoicechatPlugin` inner class implementing `VoicechatPlugin`, with polling via `VoicechatServerApi.getConnectionOf()`
- **Discord relay**: Polls `GET /api/bridge/discord?server=liminal` every 2 seconds, broadcasts via reflection `Component.literal()` + `PlayerList.broadcastSystemMessage()`

## SRG Naming (Critical)

Forge 1.20.1 runs with `ModLauncher naming: srg`. ALL Minecraft class method calls MUST use reflection with SRG names. Direct method calls on Minecraft classes won't compile against the SRG jar.

SRG name reference (see README for full table):
- Player UUID: `m_20148_()` on Entity
- Player name: `m_36316_()` on Player → returns GameProfile → `.getName()`
- Player world: `m_9236_()` on Entity → returns Level → `m_46472_()` → returns ResourceKey → `.location()`
- Broadcast: `m_240416_(Component, boolean)` on PlayerList

## Build & Deploy

Must be compiled on alfie (10.81.12.102) against the Forge 1.20.1 libraries and voicechat mod jar.

```bash
# On alfie:
cd mcadmin-bridge-forge
bash build.sh

# Deploy:
sudo cp McAdminBridge-forge.jar /opt/minecraft/liminal/mods/
sudo systemctl restart liminal

# Logs:
sudo journalctl -u liminal -f | grep McAdminBridge
```

## Config

The TOML config file is at `/opt/minecraft/liminal/config/mcadmin_bridge-common.toml`. Forge auto-generates it with default values on first load. Edit to set the token:

```toml
token = "liminal-bridge-f7d2e3a8c191b64492ec078106cd75bf"
```

**Important**: `TOKEN.get()` inside the `@Mod` constructor returns `""` (default). Config values must be read in `onServerStarted()`, which fires after Forge has parsed the TOML file.

## The Dashboard

The dashboard lives at `/home/alex/mcadmin-dashboard/` (repo: `https://github.com/Dacilla/mcadmin-dashboard`). Key integration points:

- `POST /api/bridge/events` — accepts events (token auth via `X-Mcadmin-Bridge-Token` header)
- `GET /api/bridge/discord?server=liminal` — polls queued Discord messages
- Bridge token `liminal-bridge-f7d2e3a8c191b64492ec078106cd75bf` maps to `server = "liminal"` in `server.go`
- `relay.go` handles Discord webhook forwarding and message queuing for all servers

## Related Servers

| Server | Host | Modloader | Bridge |
|--------|------|-----------|--------|
| Vanilla | peanut (10.81.12.68) | Paper/Purpur | `plugin/McAdminBridge.jar` |
| ATM10 | alfie (10.81.12.102) | NeoForge 1.21.1 | `plugin-neoforge/McAdminBridge-neoforge.jar` |
| Liminal | alfie (10.81.12.102) | Forge 1.20.1 | This mod |
