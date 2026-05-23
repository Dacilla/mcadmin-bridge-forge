package net.lexylou.mcadminbridge;

import com.mojang.logging.LogUtils;
import de.maxhenkel.voicechat.api.ForgeVoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.PlayerConnectedEvent;
import de.maxhenkel.voicechat.api.events.PlayerDisconnectedEvent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.CommandEvent;
import net.minecraftforge.event.ServerChatEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import org.slf4j.Logger;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;

@Mod(McAdminBridgePlugin.MODID)
public class McAdminBridgePlugin {

    public static final String MODID = "mcadmin_bridge";
    private static final Logger LOGGER = LogUtils.getLogger();

    private static final ForgeConfigSpec.Builder BUILDER = new ForgeConfigSpec.Builder();
    private static final ForgeConfigSpec.ConfigValue<String> ENDPOINT = BUILDER
        .comment("Dashboard bridge endpoint URL")
        .define("endpoint", "http://10.81.12.68:8090/api/bridge/events");
    private static final ForgeConfigSpec.ConfigValue<String> TOKEN = BUILDER
        .comment("Shared secret token (must match MCADMIN_LIMINAL_BRIDGE_TOKEN)")
        .define("token", "");
    private static final ForgeConfigSpec.IntValue TIMEOUT_MS = BUILDER
        .comment("HTTP request timeout in milliseconds")
        .defineInRange("timeout-ms", 2500, 100, 30000);
    static final ForgeConfigSpec SPEC = BUILDER.build();

    private HttpClient client;
    private String endpoint = "http://10.81.12.68:8090/api/bridge/events";
    private String token = "";
    private int timeoutMs = 2500;
    private int tickCounter;
    private int discordPollCounter;
    private String discordRelayURL;
    private double tps;
    private int tpsTickCount;
    private long tpsLastNanos;

    // Reflection caches
    private Method playerListGetPlayers, levelDim, rkLocation, componentGetString;
    private Method entityGetUUID, entityGetName, entityGetLevel;
    private Method damageGetLocalizedDeathMessage;
    private Method sourceGetEntity;
    private Method serverGetMaxPlayers, serverGetAllLevels;
    private Method componentLiteral, playerListBroadcast;

    public McAdminBridgePlugin() {
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, SPEC);
        MinecraftForge.EVENT_BUS.register(this);
    }

    private void loadConfig() {
        endpoint = ENDPOINT.get();
        token = TOKEN.get();
        timeoutMs = TIMEOUT_MS.get();
        if (client == null) {
            client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(timeoutMs)).build();
        }
        LOGGER.info("McAdminBridge config loaded — endpoint={}", endpoint);
    }

    @SubscribeEvent
    public void onConfigReload(ModConfigEvent.Reloading event) {
        if (event.getConfig().getModId().equals(MODID)) {
            loadConfig();
        }
    }

    @SubscribeEvent
    public void onServerStarted(ServerStartedEvent event) {
        voiceInstance = this;
        loadConfig();
        initReflection(event);
        LOGGER.info("McAdminBridge Forge enabled");
    }

    private void initReflection(ServerStartedEvent event) {
        try {
            Class<?> serverClass = event.getServer().getClass();
            // Try common method names for max players
            serverGetMaxPlayers = findMethod(serverClass, "getMaxPlayers", "m_7022_");
            serverGetAllLevels = findMethod(serverClass, "getAllLevels", "m_129785_");

            playerListGetPlayers = findMethod(
                Class.forName("net.minecraft.server.players.PlayerList"),
                "getPlayers", "m_11314_");

            Class<?> levelClass = Class.forName("net.minecraft.world.level.Level");
            levelDim = findMethod(levelClass, "m_46472_", "dimension");

            rkLocation = findMethod(Class.forName("net.minecraft.resources.ResourceKey"),
                "location", "m_211136_");
            componentGetString = findMethod(Class.forName("net.minecraft.network.chat.Component"),
                "getString", "m_130663_");

            Class<?> entityClass = ServerPlayer.class;
            entityGetUUID = findMethod(entityClass, "m_20148_", "getUUID");
            entityGetName = findMethod(entityClass, "m_36316_", "getGameProfile");
            entityGetLevel = findMethod(entityClass, "m_9236_", "level", "getCommandSenderWorld");

            damageGetLocalizedDeathMessage = findMethodWithArg(
                Class.forName("net.minecraft.world.damagesource.DamageSource"),
                Class.forName("net.minecraft.world.entity.LivingEntity"),
                "getLocalizedDeathMessage", "m_19289_");

            sourceGetEntity = findMethod(
                Class.forName("net.minecraft.commands.CommandSourceStack"),
                "getEntity", "m_81373_");

            Class<?> componentClass = Class.forName("net.minecraft.network.chat.Component");
            try {
                for (String name : new String[]{"literal", "m_237115_"}) {
                    try { componentLiteral = componentClass.getMethod(name, String.class); break; }
                    catch (NoSuchMethodException ignored) {}
                }
            } catch (Exception ignored) {}

            Class<?> playerListClass = Class.forName("net.minecraft.server.players.PlayerList");
            try {
                for (String name : new String[]{"m_240416_", "broadcastSystemMessage"}) {
                    try {
                        playerListBroadcast = playerListClass.getMethod(name, componentClass, boolean.class);
                        break;
                    } catch (NoSuchMethodException ignored) {}
                }
            } catch (Exception ignored) {}
        } catch (Exception e) {
            LOGGER.warn("Failed to init reflection: {}", e.getMessage());
        }
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        tickCounter++;
        if (tickCounter >= 200) {
            tickCounter = 0;
            sendStatus(event);
        }
        tpsTickCount++;
        if (tpsTickCount >= 20) {
            long now = System.nanoTime();
            if (tpsLastNanos > 0) {
                double elapsed = (now - tpsLastNanos) / 1e9;
                tps = elapsed > 0 ? 20.0 / elapsed : 20.0;
            }
            tpsLastNanos = now;
            tpsTickCount = 0;
        }
        discordPollCounter++;
        if (discordPollCounter >= 40) {
            discordPollCounter = 0;
            pollDiscord(event);
        }
    }

    @SubscribeEvent
    public void onPlayerJoin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            send("join", reflectUUID(player), reflectName(player), reflectDim(player), "");
        }
    }

    @SubscribeEvent
    public void onPlayerLeave(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            send("leave", reflectUUID(player), reflectName(player), reflectDim(player), "");
        }
    }

    @SubscribeEvent
    public void onPlayerChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            send("world_change", reflectUUID(player), reflectName(player), reflectDim(player),
                "from " + reflectResourceKey(event.getFrom()));
        }
    }

    @SubscribeEvent
    public void onChat(ServerChatEvent event) {
        if (event.getPlayer() instanceof ServerPlayer player) {
            String msg = reflectCompStr(event.getMessage());
            send("chat", reflectUUID(player), reflectName(player), reflectDim(player), msg);
        }
    }

    @SubscribeEvent
    public void onCommand(CommandEvent event) {
        Object source = event.getParseResults().getContext().getSource();
        Object entity = reflectGetEntity(source);
        if (entity instanceof ServerPlayer player) {
            send("command", reflectUUID(player), reflectName(player), reflectDim(player),
                event.getParseResults().getReader().getString());
        }
    }

    @SubscribeEvent
    public void onDeath(LivingDeathEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            String msg = reflectDeathMsg(event.getSource(), player);
            send("death", reflectUUID(player), reflectName(player), reflectDim(player), msg);
        }
    }

    private void pollDiscord(TickEvent.ServerTickEvent event) {
        if (token == null || token.isBlank()) return;
        if (discordRelayURL == null) {
            discordRelayURL = endpoint.replace("/api/bridge/events", "/api/bridge/discord?server=liminal");
            LOGGER.info("Discord relay URL: {}", discordRelayURL);
        }
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(discordRelayURL))
                .timeout(Duration.ofMillis(timeoutMs))
                .GET().build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200 && !resp.body().equals("[]")) {
                var msgs = parseDiscordMessages(resp.body());
                for (var msg : msgs) {
                    broadcastToGame(event, msg.username, msg.content);
                }
            }
        } catch (Exception e) {
            LOGGER.warn("Discord poll failed: {}", e.getMessage());
        }
    }

    private void broadcastToGame(TickEvent.ServerTickEvent event, String username, String content) {
        try {
            Object server = event.getServer();
            Method getPlayerList = findMethod(server.getClass(), "getPlayerList", "m_6846_");
            if (getPlayerList == null) return;
            Object playerList = getPlayerList.invoke(server);
            if (playerList == null || componentLiteral == null || playerListBroadcast == null) return;
            String text = "§8[§9D§8]§7 " + username + "§8:§f " + content;
            Object component = componentLiteral.invoke(null, text);
            playerListBroadcast.invoke(playerList, component, false);
        } catch (Exception ignored) {}
    }

    private record DiscordMessage(String username, String content) {}

    private static java.util.List<DiscordMessage> parseDiscordMessages(String json) {
        var list = new java.util.ArrayList<DiscordMessage>();
        int pos = 0;
        while (true) {
            pos = json.indexOf("\"username\"", pos);
            if (pos < 0) break;
            int nameStart = json.indexOf('"', pos + 11) + 1;
            int nameEnd = json.indexOf('"', nameStart);
            String user = json.substring(nameStart, nameEnd);

            pos = json.indexOf("\"content\"", nameEnd);
            int contStart = json.indexOf('"', pos + 10) + 1;
            int contEnd = json.indexOf('"', contStart);
            String content = json.substring(contStart, contEnd)
                .replace("\\\"", "\"").replace("\\n", "\n").replace("\\\\", "\\");

            list.add(new DiscordMessage(user, content));
        }
        return list;
    }

    private void sendStatus(TickEvent.ServerTickEvent event) {
        if (token == null || token.isBlank()) return;
        var server = event.getServer();
        double currentTps = tps > 0 ? Math.min(20.0, tps) : 20.0;
        int max = 20;
        if (serverGetMaxPlayers != null) {
            int val = invokeInt(server, serverGetMaxPlayers, 20);
            if (val > 0) max = val;
        }
        int online = getOnlineCount(server);
        StringBuilder worlds = new StringBuilder();
        try {
            if (serverGetAllLevels != null) {
                Object allLevels = serverGetAllLevels.invoke(server);
                if (allLevels instanceof Iterable<?> levels) {
                    for (Object lvl : levels) {
                        if (worlds.length() > 0) worlds.append("\",\"");
                        if (levelDim != null && rkLocation != null) {
                            Object key = levelDim.invoke(lvl);
                            Object loc = rkLocation.invoke(key);
                            worlds.append(loc.toString());
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        String extra = "{\"maxPlayers\":" + max + ",\"online\":" + online +
            ",\"tps\":\"" + String.format("%.1f", currentTps) + "\"" +
            ",\"worlds\":[\"" + worlds + "\"]}";
        post(jsonBody("status", "", "", "", "", extra));
        pollVoiceStatus(server);
    }

    private void pollVoiceStatus(Object server) {
        if (voiceApi == null) return;
        try {
            Class<?> serverClass = server.getClass();
            Method getPlayerList = findMethod(serverClass, "getPlayerList", "m_6846_");
            if (getPlayerList == null || playerListGetPlayers == null) return;
            Object playerList = getPlayerList.invoke(server);
            Object playersObj = playerListGetPlayers.invoke(playerList);
            if (!(playersObj instanceof java.util.List<?> players)) return;
            boolean anyVoice = false;
            for (Object player : players) {
                try {
                    java.util.UUID uuid = (java.util.UUID) entityGetUUID.invoke(player);
                    VoicechatConnection conn = voiceApi.getConnectionOf(uuid);
                    boolean installed = conn != null && conn.isInstalled();
                    LOGGER.info("Voice poll: uuid={}, conn={}, installed={}", uuid, conn != null, installed);
                    if (installed) {
                        anyVoice = true;
                        sendVoice("voice_connected", uuid);
                    }
                } catch (Exception ignored) {}
            }
            if (!anyVoice) {
                LOGGER.info("Voice poll: no voice connections found among {} players", players.size());
            }
        } catch (Exception ignored) {}
    }

    private int getOnlineCount(Object server) {
        try {
            Class<?> serverClass = server.getClass();
            Method getPlayerList = findMethod(serverClass, "getPlayerList", "m_6846_");
            if (getPlayerList == null) return 0;
            Object playerList = getPlayerList.invoke(server);
            if (playerList != null && playerListGetPlayers != null) {
                Object players = playerListGetPlayers.invoke(playerList);
                if (players instanceof java.util.List<?> list) {
                    return list.size();
                }
            }
        } catch (Exception ignored) {}
        return 0;
    }

    private Method findMethod(Class<?> clazz, String... names) {
        for (String name : names) {
            if (name.contains(".")) continue; // skip class names interleaved with method names
            try { return clazz.getMethod(name); } catch (NoSuchMethodException ignored) {}
        }
        // Walk the full hierarchy
        for (String name : names) {
            if (name.contains(".")) continue;
            for (java.lang.reflect.Method m : clazz.getMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == 0) return m;
            }
        }
        return null;
    }

    private Method findMethodWithArg(Class<?> clazz, Class<?> argType, String... names) {
        for (String name : names) {
            try { return clazz.getMethod(name, argType); } catch (NoSuchMethodException ignored) {}
        }
        for (String name : names) {
            for (java.lang.reflect.Method m : clazz.getMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == 1
                    && m.getParameterTypes()[0].isAssignableFrom(argType))
                    return m;
            }
        }
        return null;
    }

    private String reflectUUID(Object player) {
        try {
            if (entityGetUUID == null) return "";
            Object result = entityGetUUID.invoke(player);
            return result != null ? result.toString() : "";
        } catch (Exception e) { return ""; }
    }

    private String reflectName(Object player) {
        try {
            if (entityGetName == null) return "";
            Object result = entityGetName.invoke(player);
            if (result == null) return "";
            if (result instanceof String s) return s;
            try {
                Method getName = result.getClass().getMethod("getName");
                return getName.invoke(result).toString();
            } catch (NoSuchMethodException ignored2) {}
            try {
                Method getString = result.getClass().getMethod("getString");
                return (String) getString.invoke(result);
            } catch (NoSuchMethodException ignored2) {}
            return result.toString();
        } catch (Exception e) { return ""; }
    }

    private String reflectDim(Object player) {
        try {
            if (entityGetLevel != null && levelDim != null && rkLocation != null) {
                Object level = entityGetLevel.invoke(player);
                Object key = levelDim.invoke(level);
                return rkLocation.invoke(key).toString();
            }
        } catch (Exception ignored) {}
        return "unknown";
    }

    private String reflectResourceKey(Object key) {
        try { return rkLocation != null ? rkLocation.invoke(key).toString() : "unknown"; }
        catch (Exception e) { return "unknown"; }
    }

    private String reflectCompStr(Object comp) {
        try {
            if (componentGetString != null) return (String) componentGetString.invoke(comp);
        } catch (Exception ignored) {}
        return "";
    }

    private String reflectDeathMsg(Object damageSource, Object player) {
        try {
            if (damageGetLocalizedDeathMessage != null && componentGetString != null) {
                Object comp = damageGetLocalizedDeathMessage.invoke(damageSource, player);
                return (String) componentGetString.invoke(comp);
            }
        } catch (Exception ignored) {}
        return "died";
    }

    private int invokeInt(Object obj, Method method, int fallback) {
        try {
            if (method != null) {
                Object result = method.invoke(obj);
                if (result instanceof Integer i) return i;
            }
        } catch (Exception ignored) {}
        return fallback;
    }

    private Object reflectGetEntity(Object source) {
        try { return sourceGetEntity != null ? sourceGetEntity.invoke(source) : null; }
        catch (Exception e) { return null; }
    }

    private void send(String kind, String uuid, String player, String world, String message) {
        post(jsonBody(kind, uuid, player, world, message, "{}"));
    }

    private String jsonBody(String kind, String uuid, String player, String world, String message, String extraJson) {
        if (token == null || token.isBlank()) return null;
        return "{"
            + json("kind", kind) + ","
            + json("uuid", uuid) + ","
            + json("player", player) + ","
            + json("world", world) + ","
            + json("message", message == null ? "" : message) + ","
            + "\"extraJson\":\"" + escape(extraJson != null ? extraJson : "{}") + "\","
            + json("createdAt", Instant.now().toString())
            + "}";
    }

    private void post(String body) {
        if (body == null) return;
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofMillis(timeoutMs))
                .header("Content-Type", "application/json")
                .header("X-Mcadmin-Bridge-Token", token)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 300) {
                LOGGER.warn("Dashboard rejected bridge event: HTTP {} {}", response.statusCode(), response.body());
            }
        } catch (IOException e) {
            LOGGER.warn("Dashboard bridge post failed (IO): {}", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.warn("Dashboard bridge post interrupted");
        } catch (Exception e) {
            LOGGER.warn("Dashboard bridge post failed: {} {}", e.getClass().getSimpleName(), e.getMessage());
        }
    }

    private static String json(String key, String value) {
        return "\"" + escape(key) + "\":\"" + escape(value == null ? "" : value) + "\"";
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "");
    }

    void sendVoice(String kind, java.util.UUID uuid) {
        send(kind, uuid.toString(), "", "", "");
    }

    @ForgeVoicechatPlugin
    public static class McAdminVoicePlugin implements VoicechatPlugin {
        @Override
        public String getPluginId() {
            return "mcadmin_bridge_voice";
        }

        @Override
        public void initialize(VoicechatApi api) {
            LOGGER.info("VoicePlugin initialize called, api class: {}", api.getClass().getName());
            if (api instanceof VoicechatServerApi serverApi) {
                voiceApi = serverApi;
                LOGGER.info("McAdminVoicePlugin: VoicechatServerApi obtained");
            } else {
                LOGGER.warn("VoicePlugin: API is NOT VoicechatServerApi, it is {}", api.getClass().getName());
            }
        }

        @Override
        public void registerEvents(EventRegistration registration) {
            LOGGER.info("McAdminVoicePlugin registering voice events");
            registration.registerEvent(PlayerConnectedEvent.class,
                event -> {
                    LOGGER.info("Voice CONNECT: uuid={}", event.getConnection().getPlayer().getUuid());
                    McAdminBridgePlugin instance = getInstance();
                    if (instance != null) {
                        instance.sendVoice("voice_connected",
                            event.getConnection().getPlayer().getUuid());
                    }
                });
            registration.registerEvent(PlayerDisconnectedEvent.class,
                event -> {
                    LOGGER.info("Voice DISCONNECT: uuid={}", event.getPlayerUuid());
                    McAdminBridgePlugin instance = getInstance();
                    if (instance != null) {
                        instance.sendVoice("voice_disconnected",
                            event.getPlayerUuid());
                    }
                });
        }
    }

    private static McAdminBridgePlugin voiceInstance;
    private static VoicechatServerApi voiceApi;

    private static McAdminBridgePlugin getInstance() {
        return voiceInstance;
    }
}
