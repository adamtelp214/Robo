package com.example.robo;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.entity.mob.HostileEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemGroups;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.TagKey;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class RoboMod implements ModInitializer {
    public static final EntityType<RoboEntity> ROBO = Registry.register(
        Registries.ENTITY_TYPE, Identifier.of("robo", "robo"),
        EntityType.Builder.create(RoboEntity::new, SpawnGroup.CREATURE).dimensions(0.6f, 1.8f).build("robo"));

    public static final Item ROBO_CORE = Registry.register(
        Registries.ITEM, Identifier.of("robo", "robo_core"),
        new RoboCoreItem(new Item.Settings().maxCount(16)));

    private static final List<TagKey<Block>> ORE_TAGS = List.of(
        BlockTags.COAL_ORES, BlockTags.IRON_ORES, BlockTags.COPPER_ORES, BlockTags.GOLD_ORES,
        BlockTags.REDSTONE_ORES, BlockTags.LAPIS_ORES, BlockTags.DIAMOND_ORES, BlockTags.EMERALD_ORES);

    private static final Pattern ACTION = Pattern.compile("^\\s*\\[ACTION:(\\w+)\\]\\s*");
    private static final int MAX_HISTORY = 12;
    private static final Map<UUID, String> LAST_DEATH = new ConcurrentHashMap<>();
    private final Map<UUID, List<String[]>> memory = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastAsk = new ConcurrentHashMap<>();

    @Override
    public void onInitialize() {
        FabricDefaultAttributeRegistry.register(ROBO, RoboEntity.createRoboAttributes());
        ItemGroupEvents.modifyEntriesEvent(ItemGroups.INGREDIENTS).register(entries -> entries.add(ROBO_CORE));

        // remember where the player died
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof ServerPlayerEntity p) {
                LAST_DEATH.put(p.getUuid(), p.getBlockPos().toShortString() + " in " + p.getServerWorld().getRegistryKey().getValue());
            }
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, registry, env) ->
            dispatcher.register(CommandManager.literal("robo")
                .then(CommandManager.literal("summon").executes(ctx -> { summon(ctx.getSource().getPlayerOrThrow()); return 1; }))
                .then(CommandManager.literal("dismiss").executes(ctx -> {
                    ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                    robotsOf(p, 128).forEach(Entity::discard);
                    reply(p, "Powering down. See you!");
                    return 1;
                }))
                .then(CommandManager.literal("come").executes(ctx -> {
                    ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                    applyAction(p, "COME");
                    return 1;
                }))
                .then(CommandManager.literal("mode").then(CommandManager.argument("mode", StringArgumentType.word())
                    .executes(ctx -> {
                        ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                        if (!applyAction(p, StringArgumentType.getString(ctx, "mode").toUpperCase()))
                            reply(p, "Modes: follow, stay, guard, collect, mine");
                        return 1;
                    })))
                .then(CommandManager.literal("torches").then(CommandManager.argument("state", StringArgumentType.word())
                    .executes(ctx -> {
                        ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                        boolean on = StringArgumentType.getString(ctx, "state").equalsIgnoreCase("on");
                        applyAction(p, on ? "TORCHES_ON" : "TORCHES_OFF");
                        reply(p, "Auto torches " + (on ? "ON (I use torches from your inventory)." : "OFF."));
                        return 1;
                    })))
                .then(CommandManager.literal("scan").executes(ctx -> {
                    ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                    List<String> ores = oreReport(p, 16);
                    if (ores.isEmpty()) reply(p, "No ores within 16 blocks.");
                    else { reply(p, "Ore radar (16 blocks):"); ores.forEach(l -> reply(p, " - " + l)); }
                    return 1;
                }))
                .then(CommandManager.literal("death").executes(ctx -> {
                    ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                    String d = LAST_DEATH.get(p.getUuid());
                    reply(p, d == null ? "You haven't died yet. Keep it that way!" : "You last died at " + d);
                    return 1;
                }))
                .then(CommandManager.literal("help").executes(ctx -> {
                    ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                    reply(p, "/robo summon | dismiss | come | mode <follow|stay|guard|collect|mine> | torches <on|off> | scan | death");
                    reply(p, "Or just chat: 'Robo, stay here' / 'Robo, mine for me' / 'Robo, where's diamond?'");
                    return 1;
                }))
                .then(CommandManager.argument("message", StringArgumentType.greedyString())
                    .executes(ctx -> {
                        talk(ctx.getSource().getPlayerOrThrow(), StringArgumentType.getString(ctx, "message"));
                        return 1;
                    }))));

        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> {
            String text = message.getSignedContent();
            if (text.toLowerCase().startsWith("robo")) talk(sender, text);
        });
    }

    // ---------------- helpers ----------------
    static void reply(ServerPlayerEntity p, String text) {
        p.sendMessage(Text.literal("<Robo> ").formatted(Formatting.AQUA).append(Text.literal(text).formatted(Formatting.WHITE)));
    }

    private static List<RoboEntity> robotsOf(ServerPlayerEntity p, double range) {
        return p.getServerWorld().getEntitiesByClass(RoboEntity.class, p.getBoundingBox().expand(range),
            r -> p.getUuid().equals(r.getOwnerUuid()));
    }

    public static boolean isOre(BlockState s) {
        for (TagKey<Block> t : ORE_TAGS) if (s.isIn(t)) return true;
        return false;
    }

    public static void summon(ServerPlayerEntity p) {
        robotsOf(p, 128).forEach(Entity::discard);
        RoboEntity r = ROBO.create(p.getServerWorld());
        if (r == null) return;
        r.refreshPositionAndAngles(p.getX(), p.getY(), p.getZ(), p.getYaw(), 0);
        r.setOwnerUuid(p.getUuid());
        r.setPersistent();
        p.getServerWorld().spawnEntity(r);
        r.say("Robo online! Type /robo help to see what I can do.");
    }

    /** Applies an action word (from a command or from Claude). Returns false if unknown. */
    private static boolean applyAction(ServerPlayerEntity p, String action) {
        List<RoboEntity> bots = robotsOf(p, 128);
        if (bots.isEmpty()) { reply(p, "I don't have a body yet. Use /robo summon or craft a Robo Core."); return true; }
        switch (action) {
            case "COME" -> bots.forEach(r -> r.warpTo(p));
            case "TORCHES_ON" -> bots.forEach(r -> r.setAutoTorch(true));
            case "TORCHES_OFF" -> bots.forEach(r -> r.setAutoTorch(false));
            default -> {
                try {
                    RoboEntity.Mode m = RoboEntity.Mode.valueOf(action);
                    bots.forEach(r -> r.setMode(m));
                } catch (IllegalArgumentException e) { return false; }
            }
        }
        return true;
    }

    static String describe(BlockPos t, BlockPos from) {
        int dx = t.getX() - from.getX(), dy = t.getY() - from.getY(), dz = t.getZ() - from.getZ();
        long dist = Math.round(Math.sqrt((double) dx * dx + dy * dy + dz * dz));
        return dist + " blocks (" + Math.abs(dx) + (dx >= 0 ? " east, " : " west, ")
            + Math.abs(dz) + (dz >= 0 ? " south, " : " north, ")
            + Math.abs(dy) + (dy >= 0 ? " up)" : " down)");
    }

    /** Ore radar: for each ore type, how many and where the nearest one is. */
    static List<String> oreReport(ServerPlayerEntity p, int r) {
        ServerWorld w = p.getServerWorld();
        BlockPos o = p.getBlockPos();
        Map<String, BlockPos> nearest = new LinkedHashMap<>();
        Map<String, Integer> counts = new HashMap<>();
        for (BlockPos pos : BlockPos.iterate(o.add(-r, -r, -r), o.add(r, r, r))) {
            BlockState s = w.getBlockState(pos);
            if (s.isAir() || !isOre(s)) continue;
            String name = s.getBlock().getName().getString();
            counts.merge(name, 1, Integer::sum);
            BlockPos cur = nearest.get(name);
            if (cur == null || pos.getSquaredDistance(o) < cur.getSquaredDistance(o)) nearest.put(name, pos.toImmutable());
        }
        List<String> out = new ArrayList<>();
        nearest.forEach((n, pos) -> out.add(n + " x" + counts.get(n) + ", nearest " + describe(pos, o)));
        return out;
    }

    // ---------------- talking to Claude ----------------
    private void talk(ServerPlayerEntity player, String userText) {
        long now = System.currentTimeMillis();
        Long prev = lastAsk.put(player.getUuid(), now);
        if (prev != null && now - prev < 3000) { reply(player, "Easy there! Give me a second to think."); return; }

        String snapshot = snapshot(player);
        List<String[]> hist = memory.computeIfAbsent(player.getUuid(), k -> new ArrayList<>());
        synchronized (hist) {
            hist.add(new String[]{"user", "[GAME STATE]\n" + snapshot + "\n[PLAYER SAYS]\n" + userText});
            while (hist.size() > MAX_HISTORY) hist.remove(0);
            if (!hist.isEmpty() && !hist.get(0)[0].equals("user")) hist.remove(0);
        }
        player.sendMessage(Text.literal("<Robo> ...").formatted(Formatting.GRAY), true);

        List<String[]> copy;
        synchronized (hist) { copy = new ArrayList<>(hist); }
        ClaudeClient.ask(copy).thenAccept(answer -> player.server.execute(() -> {
            String clean = answer;
            Matcher m = ACTION.matcher(clean);
            while (m.find()) {
                applyAction(player, m.group(1).toUpperCase());
                clean = clean.substring(m.end());
                m = ACTION.matcher(clean);
            }
            synchronized (hist) { hist.add(new String[]{"assistant", answer}); }
            reply(player, clean);
        }));
    }

    private String snapshot(ServerPlayerEntity p) {
        ServerWorld world = p.getServerWorld();
        BlockPos pos = p.getBlockPos();
        long tod = world.getTimeOfDay() % 24000;
        String biome = world.getBiome(pos).getKey().map(k -> k.getValue().toString()).orElse("unknown");
        int hostiles = world.getEntitiesByClass(HostileEntity.class, p.getBoundingBox().expand(16), e -> true).size();

        Map<String, Integer> inv = new LinkedHashMap<>();
        for (ItemStack s : p.getInventory().main) {
            if (!s.isEmpty()) inv.merge(s.getName().getString(), s.getCount(), Integer::sum);
        }
        List<RoboEntity> bots = robotsOf(p, 128);
        String body = bots.isEmpty() ? "not summoned (player can use /robo summon or craft a Robo Core)"
            : "mode " + bots.get(0).getMode() + ", HP " + Math.round(bots.get(0).getHealth()) + "/40, auto torches "
              + (bots.get(0).isAutoTorch() ? "ON" : "OFF");
        List<String> ores = oreReport(p, 14);
        String death = LAST_DEATH.get(p.getUuid());

        return "Name: " + p.getName().getString()
            + "\nDimension: " + world.getRegistryKey().getValue()
            + "\nBiome: " + biome
            + "\nPosition: " + pos.toShortString()
            + "\nHealth: " + Math.round(p.getHealth()) + "/20, Hunger: " + p.getHungerManager().getFoodLevel() + "/20"
            + "\nTime of day (ticks): " + tod + (tod >= 13000 ? " (NIGHT)" : " (day)")
            + "\nHostile mobs within 16 blocks: " + hostiles
            + "\nHolding: " + p.getMainHandStack().getName().getString()
            + "\nInventory: " + (inv.isEmpty() ? "empty" : inv.toString())
            + "\nOre radar: " + (ores.isEmpty() ? "none nearby" : String.join("; ", ores))
            + "\nLast death: " + (death == null ? "never" : death)
            + "\nYour robot body: " + body;
    }
}
