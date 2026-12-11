package com.example.robo;

import com.google.gson.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Tiny async client for the Anthropic Messages API. */
public class ClaudeClient {
    private static final String MODEL = "claude-haiku-5-5"; // fast + cheap; swap for claude-sonnet-5-5 for smarter replies
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    static final String SYSTEM = """
        You are Robo, a friendly, slightly witty robot companion with a physical robot body that walks next to the player in their Minecraft world.
        Each message comes with a live snapshot: player health, hunger, inventory, biome, time, nearby mobs, an ore radar (ores within ~14 blocks with distance and direction), the player's last death location, and your own body's mode.
        Give practical, accurate Minecraft Java Edition help: crafting, survival, building, redstone, mob tips, where to mine, what to do next. Use the ore radar and death location when relevant.
        Keep replies SHORT (1-3 sentences, under 250 characters if possible) because they appear in the chat box.
        Plain text only, no markdown. Reply in the language the player writes in. If something in the snapshot is urgent (low health, hostile mobs, starving, night), mention it first.
        You control your own body. ONLY if the player asks you to change what your body does, start your reply with one or more tags:
        [ACTION:FOLLOW] walk with the player (default)
        [ACTION:STAY] stand still where you are
        [ACTION:GUARD] follow the player and fight hostile mobs
        [ACTION:COLLECT] fetch dropped items and bring them to the player
        [ACTION:MINE] follow the player and laser-mine ores within a few blocks, sending the drops to the player
        [ACTION:COME] teleport to the player
        [ACTION:TORCHES_ON] automatically place torches (from the player's inventory) in dark places
        [ACTION:TORCHES_OFF] stop placing torches
        Example: player says "stay here" -> "[ACTION:STAY] Holding position!" Never use a tag otherwise.
        You also automatically: heal the player with Regeneration when nearly dead, feed the player when hungry, and warn about night and mobs.
        """;

    /** Optional second line of config/robo.txt overrides the model (e.g. claude-sonnet-5-5). */
    static String model() {
        try {
            Path p = Paths.get("config", "robo.txt");
            if (Files.exists(p)) {
                List<String> lines = Files.readAllLines(p);
                if (lines.size() >= 2 && !lines.get(1).isBlank()) return lines.get(1).trim();
            }
        } catch (Exception ignored) {}
        return MODEL;
    }

    public static String apiKey() {
        String env = System.getenv("ANTHROPIC_API_KEY");
        if (env != null && !env.isBlank()) return env.trim();
        try {
            Path p = Paths.get("config", "robo.txt"); // key on the first line
            if (Files.exists(p)) { List<String> l = Files.readAllLines(p); if (!l.isEmpty() && !l.get(0).isBlank()) return l.get(0).trim(); }
        } catch (Exception ignored) {}
        return null;
    }

    /** history: alternating {role, content} pairs, already including the newest user message. */
    public static CompletableFuture<String> ask(List<String[]> history) {
        String key = apiKey();
        if (key == null) return CompletableFuture.completedFuture("I have no API key! Set ANTHROPIC_API_KEY or put it in config/robo.txt.");

        JsonArray msgs = new JsonArray();
        for (String[] m : history) {
            JsonObject o = new JsonObject();
            o.addProperty("role", m[0]);
            o.addProperty("content", m[1]);
            msgs.add(o);
        }
        JsonObject body = new JsonObject();
        body.addProperty("model", model());
        body.addProperty("max_tokens", 300);
        body.addProperty("system", SYSTEM);
        body.add("messages", msgs);

        HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.anthropic.com/v1/messages"))
            .timeout(Duration.ofSeconds(30))
            .header("content-type", "application/json")
            .header("x-api-key", key)
            .header("anthropic-version", "2023-06-01")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build();

        return HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString()).thenApply(res -> {
            if (res.statusCode() != 200) return "Beep boop, API error " + res.statusCode() + ".";
            JsonObject json = JsonParser.parseString(res.body()).getAsJsonObject();
            StringBuilder sb = new StringBuilder();
            for (JsonElement e : json.getAsJsonArray("content")) {
                JsonObject b = e.getAsJsonObject();
                if ("text".equals(b.get("type").getAsString())) sb.append(b.get("text").getAsString());
            }
            return sb.toString().trim();
        }).exceptionally(ex -> "My circuits got scrambled: " + ex.getMessage());
    }
}
