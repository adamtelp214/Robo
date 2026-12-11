package com.example.robo;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.FoodComponent;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.ai.goal.*;
import net.minecraft.entity.attribute.DefaultAttributeContainer;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.mob.CreeperEntity;
import net.minecraft.entity.mob.HostileEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.mob.PathAwareEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Formatting;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Robo's physical body: follows, guards, fetches, laser-mines, lights caves, feeds and heals its owner. */
public class RoboEntity extends PathAwareEntity {
    public enum Mode { FOLLOW, STAY, GUARD, COLLECT, MINE }

    private static final Set<Item> BAD_FOOD = Set.of(Items.ROTTEN_FLESH, Items.SPIDER_EYE, Items.POISONOUS_POTATO,
        Items.PUFFERFISH, Items.CHORUS_FRUIT, Items.GOLDEN_APPLE, Items.ENCHANTED_GOLDEN_APPLE);

    private UUID ownerUuid;
    private Mode mode = Mode.FOLLOW;
    private boolean autoTorch = false;
    private int healCooldown = 0;   // seconds
    private int alertCooldown = 0;  // seconds
    private int torchCooldown = 0;  // seconds
    private int mineCooldown = 0;   // seconds
    private long lastNightDay = -1;

    public RoboEntity(EntityType<? extends RoboEntity> type, World world) {
        super(type, world);
    }

    public static DefaultAttributeContainer.Builder createRoboAttributes() {
        return MobEntity.createMobAttributes()
            .add(EntityAttributes.GENERIC_MAX_HEALTH, 40.0)
            .add(EntityAttributes.GENERIC_MOVEMENT_SPEED, 0.3)
            .add(EntityAttributes.GENERIC_ATTACK_DAMAGE, 6.0)
            .add(EntityAttributes.GENERIC_FOLLOW_RANGE, 32.0);
    }

    // ---------------- owner / mode ----------------
    public UUID getOwnerUuid() { return ownerUuid; }
    public void setOwnerUuid(UUID id) { this.ownerUuid = id; updateLook(); }
    public Mode getMode() { return mode; }
    public boolean isAutoTorch() { return autoTorch; }
    public void setAutoTorch(boolean on) { this.autoTorch = on; }

    public void setMode(Mode m) {
        this.mode = m;
        if (m != Mode.GUARD) setTarget(null);
        getNavigation().stop();
        updateLook();
    }

    public void warpTo(ServerPlayerEntity p) {
        refreshPositionAndAngles(p.getX() + 1.5, p.getY(), p.getZ() + 1.5, getYaw(), getPitch());
        getNavigation().stop();
    }

    /** Name tag + held item show what mode Robo is in. */
    private void updateLook() {
        setCustomName(Text.literal("Robo [" + mode.name() + "]"));
        setCustomNameVisible(true);
        switch (mode) {
            case GUARD -> equipStack(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_SWORD));
            case COLLECT -> equipStack(EquipmentSlot.MAINHAND, new ItemStack(Items.CHEST));
            case MINE -> equipStack(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_PICKAXE));
            default -> equipStack(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
        }
    }

    public ServerPlayerEntity getOwnerPlayer() {
        if (ownerUuid == null || getWorld().isClient) return null;
        PlayerEntity p = getWorld().getPlayerByUuid(ownerUuid);
        return p instanceof ServerPlayerEntity sp ? sp : null;
    }

    public void say(String msg) {
        ServerPlayerEntity o = getOwnerPlayer();
        if (o != null) o.sendMessage(Text.literal("<Robo> ").formatted(Formatting.AQUA)
            .append(Text.literal(msg).formatted(Formatting.WHITE)));
    }

    // ---------------- AI goals ----------------
    @Override
    protected void initGoals() {
        goalSelector.add(0, new SwimGoal(this));
        goalSelector.add(1, new MeleeAttackGoal(this, 1.2, true));
        goalSelector.add(2, new CollectGoal());
        goalSelector.add(3, new FollowOwnerGoal());
        goalSelector.add(4, new LookAtEntityGoal(this, PlayerEntity.class, 8.0f));
        goalSelector.add(5, new LookAroundGoal(this));
        targetSelector.add(1, new ActiveTargetGoal<>(this, HostileEntity.class, 10, true, false, e -> {
            if (mode != Mode.GUARD || e instanceof CreeperEntity) return false;
            ServerPlayerEntity o = getOwnerPlayer();
            return o != null && e.squaredDistanceTo(o) < 20 * 20;
        }));
    }

    private class FollowOwnerGoal extends Goal {
        private ServerPlayerEntity owner;
        private int recalc;

        FollowOwnerGoal() { setControls(EnumSet.of(Control.MOVE, Control.LOOK)); }

        @Override public boolean canStart() {
            if (mode == Mode.STAY) return false;
            owner = getOwnerPlayer();
            return owner != null && !owner.isSpectator() && squaredDistanceTo(owner) > 6 * 6;
        }
        @Override public boolean shouldContinue() {
            return mode != Mode.STAY && owner != null && owner.isAlive()
                && !getNavigation().isIdle() && squaredDistanceTo(owner) > 3 * 3;
        }
        @Override public void start() { recalc = 0; }
        @Override public void stop() { owner = null; getNavigation().stop(); }
        @Override public void tick() {
            getLookControl().lookAt(owner, 10.0f, getMaxLookPitchChange());
            if (--recalc > 0) return;
            recalc = 10;
            if (squaredDistanceTo(owner) >= 24 * 24) warpTo(owner);
            else getNavigation().startMovingTo(owner, 1.2);
        }
    }

    private class CollectGoal extends Goal {
        private ItemEntity target;
        private int recalc;

        CollectGoal() { setControls(EnumSet.of(Control.MOVE)); }

        @Override public boolean canStart() {
            if (mode != Mode.COLLECT) return false;
            ServerPlayerEntity owner = getOwnerPlayer();
            if (owner == null) return false;
            List<ItemEntity> items = getWorld().getEntitiesByClass(ItemEntity.class,
                getBoundingBox().expand(12), i -> i.isAlive() && i.squaredDistanceTo(owner) < 24 * 24);
            target = items.stream().min(Comparator.comparingDouble(RoboEntity.this::squaredDistanceTo)).orElse(null);
            return target != null;
        }
        @Override public boolean shouldContinue() { return mode == Mode.COLLECT && target != null && target.isAlive(); }
        @Override public void start() { recalc = 0; }
        @Override public void stop() { target = null; getNavigation().stop(); }
        @Override public void tick() {
            if (squaredDistanceTo(target) < 2.5) {
                ServerPlayerEntity owner = getOwnerPlayer();
                if (owner != null) {
                    ItemStack s = target.getStack().copy();
                    target.discard();
                    give(owner, s);
                    playSound(SoundEvents.ENTITY_ITEM_PICKUP, 0.4f, 1.0f);
                }
                target = null;
                return;
            }
            if (--recalc <= 0) {
                recalc = 10;
                getNavigation().startMovingTo(target, 1.3);
            }
        }
    }

    private void give(ServerPlayerEntity owner, ItemStack s) {
        owner.getInventory().insertStack(s);
        if (!s.isEmpty()) owner.dropItem(s, false);
    }

    // ---------------- passive + active helper features ----------------
    @Override
    public void tick() {
        super.tick();
        if (getWorld().isClient || ownerUuid == null) return;
        if (age % 100 == 0 && getHealth() < getMaxHealth()) heal(1.0f);   // slow self-repair
        if (age % 20 != 0) return;
        ServerPlayerEntity owner = getOwnerPlayer();
        if (owner == null) return;
        if (healCooldown > 0) healCooldown--;
        if (alertCooldown > 0) alertCooldown--;
        if (torchCooldown > 0) torchCooldown--;
        if (mineCooldown > 0) mineCooldown--;

        if (mode == Mode.MINE && mineCooldown == 0 && squaredDistanceTo(owner) < 20 * 20 && laserMine(owner)) mineCooldown = 2;
        if (autoTorch && torchCooldown == 0) placeTorch(owner);

        // emergency repair kit
        if (owner.getHealth() <= 6 && healCooldown == 0 && squaredDistanceTo(owner) < 16 * 16) {
            owner.addStatusEffect(new StatusEffectInstance(StatusEffects.REGENERATION, 200, 1));
            healCooldown = 180;
            say("Emergency repair kit deployed! Regeneration on the way.");
            return;
        }

        // auto-feed when hungry
        boolean hungry = owner.getHungerManager().getFoodLevel() <= 6;
        if (hungry && feed(owner)) return;
        if (alertCooldown > 0) return;

        int hostiles = getWorld().getEntitiesByClass(HostileEntity.class, owner.getBoundingBox().expand(12), e -> true).size();
        long tod = getWorld().getTimeOfDay() % 24000;
        long day = getWorld().getTimeOfDay() / 24000;
        if (hostiles >= 3) {
            say("Warning: " + hostiles + " hostile mobs nearby! " + (mode == Mode.GUARD ? "I've got your back." : "Say 'guard' and I'll fight."));
            alertCooldown = 20;
        } else if (hungry) {
            say("You're hungry and I can't find safe food in your inventory!");
            alertCooldown = 60;
        } else if (tod >= 13000 && lastNightDay != day) {
            lastNightDay = day;
            say("Night is falling. Light up the area or find a bed!");
            alertCooldown = 20;
        }
    }

    private boolean feed(ServerPlayerEntity owner) {
        for (ItemStack s : owner.getInventory().main) {
            if (s.isEmpty() || BAD_FOOD.contains(s.getItem())) continue;
            FoodComponent f = s.get(DataComponentTypes.FOOD);
            if (f == null) continue;
            String name = s.getName().getString();
            owner.getHungerManager().eat(f);
            s.decrement(1);
            playSound(SoundEvents.ENTITY_GENERIC_EAT, 0.6f, 1.0f);
            say("You were starving, so I fed you " + name + ".");
            return true;
        }
        return false;
    }

    private void placeTorch(ServerPlayerEntity owner) {
        BlockPos pos = getBlockPos();
        if (getWorld().getLightLevel(pos) >= 7 || !getWorld().getBlockState(pos).isAir()) return;
        BlockState torch = Blocks.TORCH.getDefaultState();
        if (!torch.canPlaceAt(getWorld(), pos)) return;
        for (ItemStack s : owner.getInventory().main) {
            if (s.isOf(Items.TORCH)) {
                getWorld().setBlockState(pos, torch);
                s.decrement(1);
                torchCooldown = 4;
                playSound(SoundEvents.BLOCK_WOOD_PLACE, 0.6f, 1.0f);
                return;
            }
        }
    }

    /** Fires a laser at the nearest ore within a few blocks and sends the drops to the owner. */
    private boolean laserMine(ServerPlayerEntity owner) {
        ServerWorld w = (ServerWorld) getWorld();
        BlockPos origin = getBlockPos();
        BlockPos best = null;
        double bestD = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.iterate(origin.add(-5, -3, -5), origin.add(5, 3, 5))) {
            BlockState s = w.getBlockState(p);
            if (s.isAir() || !RoboMod.isOre(s)) continue;
            double d = p.getSquaredDistance(origin);
            if (d < bestD) { bestD = d; best = p.toImmutable(); }
        }
        if (best == null) return false;

        BlockState state = w.getBlockState(best);
        List<ItemStack> drops = Block.getDroppedStacks(state, w, best, w.getBlockEntity(best), this, new ItemStack(Items.IRON_PICKAXE));
        Vec3d from = getEyePos();
        Vec3d to = Vec3d.ofCenter(best);
        for (int i = 0; i <= 10; i++) {
            double t = i / 10.0;
            w.spawnParticles(ParticleTypes.END_ROD, from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t,
                from.z + (to.z - from.z) * t, 1, 0, 0, 0, 0);
        }
        playSound(SoundEvents.BLOCK_AMETHYST_BLOCK_CHIME, 0.8f, 1.5f);
        w.breakBlock(best, false);
        for (ItemStack d : drops) give(owner, d.copy());
        return true;
    }

    // ---------------- interaction ----------------
    @Override
    protected ActionResult interactMob(PlayerEntity player, Hand hand) {
        if (getWorld().isClient) return ActionResult.SUCCESS;
        if (ownerUuid == null || !ownerUuid.equals(player.getUuid())) return ActionResult.PASS;

        ItemStack held = player.getStackInHand(hand);
        if (held.isOf(Items.IRON_INGOT) && getHealth() < getMaxHealth()) {   // repair
            heal(10.0f);
            if (!player.isCreative()) held.decrement(1);
            playSound(SoundEvents.BLOCK_ANVIL_USE, 0.4f, 1.4f);
            say("Repaired with iron. Thanks!");
            return ActionResult.CONSUME;
        }
        if (player.isSneaking()) {                                          // cycle mode
            setMode(Mode.values()[(mode.ordinal() + 1) % Mode.values().length]);
            say("Mode: " + mode.name());
        } else {
            say("Mode: " + mode.name() + " | HP " + Math.round(getHealth()) + "/" + Math.round(getMaxHealth())
                + " | Torches: " + (autoTorch ? "ON" : "OFF") + ". Sneak + right-click to change mode.");
        }
        return ActionResult.CONSUME;
    }

    @Override
    public void onDeath(DamageSource source) {
        super.onDeath(source);
        if (!getWorld().isClient) say("Systems failing... craft a Robo Core or use /robo summon to rebuild me.");
    }

    @Override public boolean canImmediatelyDespawn(double distanceSquared) { return false; }

    // ---------------- save / load ----------------
    @Override
    public void writeCustomDataToNbt(NbtCompound nbt) {
        super.writeCustomDataToNbt(nbt);
        if (ownerUuid != null) nbt.putUuid("RoboOwner", ownerUuid);
        nbt.putString("RoboMode", mode.name());
        nbt.putBoolean("RoboTorches", autoTorch);
    }

    @Override
    public void readCustomDataFromNbt(NbtCompound nbt) {
        super.readCustomDataFromNbt(nbt);
        if (nbt.containsUuid("RoboOwner")) ownerUuid = nbt.getUuid("RoboOwner");
        try { mode = Mode.valueOf(nbt.getString("RoboMode")); } catch (Exception e) { mode = Mode.FOLLOW; }
        autoTorch = nbt.getBoolean("RoboTorches");
        updateLook();
    }
}
