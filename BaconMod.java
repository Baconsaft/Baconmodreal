package de.baconmod;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.FishingBobberEntity;
import net.minecraft.item.FishingRodItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Formatting;
import net.minecraft.util.Hand;
import net.minecraft.util.TypedActionResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public class BaconMod implements ModInitializer {

    public static final String MOD_ID = "baconmod";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    // Tracks which players currently hold the bacon fishing rod
    public static final Set<UUID> BACON_ROD_HOLDERS = new HashSet<>();

    @Override
    public void onInitialize() {
        LOGGER.info("[BaconMod] Initialisiert! Schreibe 'Bacon' im Chat für die Orbital-Strike-Angel!");

        // Listen for chat messages
        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> {
            String raw = message.getContent().getString();
            if (raw.equalsIgnoreCase("Bacon")) {
                giveBaconRod(sender);
            }
        });

        // Intercept right-click with the bacon rod → orbital strike
        UseItemCallback.EVENT.register((player, world, hand) -> {
            if (world.isClient()) return TypedActionResult.pass(player.getStackInHand(hand));

            ItemStack stack = player.getStackInHand(hand);
            if (!isBaconRod(stack)) return TypedActionResult.pass(stack);

            // Only trigger if player is NOT already fishing (rod not cast)
            if (player.fishHook == null) {
                // Let vanilla cast happen first, then schedule strike
                scheduleOrbitalStrike((ServerPlayerEntity) player, (ServerWorld) world);
            }

            return TypedActionResult.pass(stack);
        });
    }

    /**
     * Gives the player the special Bacon Fishing Rod.
     */
    private void giveBaconRod(ServerPlayerEntity player) {
        ItemStack rod = new ItemStack(Items.FISHING_ROD);

        // Custom name via NBT component
        rod.setCustomName(Text.literal("☄ Bacon Orbital-Strike-Angel ☄")
                .formatted(Formatting.GOLD, Formatting.BOLD));

        // Mark it as the special rod using a custom component tag (via NBT lore trick)
        // We use the item's nbt to set a marker
        rod.getOrCreateNbt().putBoolean("BaconOrbitalRod", true);

        player.giveItemStack(rod);
        BACON_ROD_HOLDERS.add(player.getUuid());

        player.sendMessage(
                Text.literal("☄ Du hast die Bacon Orbital-Strike-Angel erhalten! Wirf sie aus für einen Orbital-Strike! ☄")
                        .formatted(Formatting.GOLD),
                false
        );
        LOGGER.info("[BaconMod] {} hat die Orbital-Strike-Angel erhalten.", player.getName().getString());
    }

    /**
     * Checks if an ItemStack is the special bacon rod.
     */
    public static boolean isBaconRod(ItemStack stack) {
        if (!(stack.getItem() instanceof FishingRodItem)) return false;
        var nbt = stack.getNbt();
        return nbt != null && nbt.getBoolean("BaconOrbitalRod");
    }

    /**
     * Schedules an orbital strike at the fishing bobber's landing position.
     * The strike fires 3 seconds after the bobber lands.
     */
    private void scheduleOrbitalStrike(ServerPlayerEntity player, ServerWorld world) {
        // Wait for bobber to land, then strike
        // We use a delayed task via the server tick scheduler
        world.getServer().execute(() -> {
            // Schedule a repeated check for bobber landing
            new BaconStrikeTracker(player, world).start();
        });
    }

    /**
     * Inner class that tracks the fishing bobber and triggers the strike.
     */
    public static class BaconStrikeTracker implements Runnable {
        private final ServerPlayerEntity player;
        private final ServerWorld world;
        private int ticksWaited = 0;
        private static final int MAX_WAIT_TICKS = 200; // 10 seconds max
        private static final int STRIKE_DELAY_TICKS = 60; // 3 sec after bobber lands
        private Vec3d strikeTarget = null;
        private int strikeCountdown = -1;

        public BaconStrikeTracker(ServerPlayerEntity player, ServerWorld world) {
            this.player = player;
            this.world = world;
        }

        public void start() {
            world.getServer().execute(this);
        }

        @Override
        public void run() {
            ticksWaited++;

            if (ticksWaited > MAX_WAIT_TICKS && strikeTarget == null) {
                // Gave up waiting
                return;
            }

            // Phase 1: Wait for bobber to land
            if (strikeTarget == null) {
                FishingBobberEntity bobber = player.fishHook;
                if (bobber != null && !bobber.isRemoved()) {
                    // Check if bobber has landed in water or ground (velocity near zero)
                    Vec3d vel = bobber.getVelocity();
                    if (Math.abs(vel.y) < 0.05 && ticksWaited > 10) {
                        strikeTarget = bobber.getPos();
                        strikeCountdown = STRIKE_DELAY_TICKS;

                        // Send warning message
                        player.sendMessage(
                                Text.literal("⚠ Orbital-Strike wird ausgerichtet... ⚠")
                                        .formatted(Formatting.RED, Formatting.BOLD),
                                true
                        );

                        // Play warning sound
                        world.playSound(null, strikeTarget.x, strikeTarget.y, strikeTarget.z,
                                SoundEvents.ENTITY_LIGHTNING_BOLT_THUNDER, SoundCategory.WEATHER, 0.5f, 2.0f);
                    }
                } else if (bobber == null && ticksWaited > 5) {
                    // Bobber was retracted or never cast
                    return;
                }
            }

            // Phase 2: Count down to strike
            if (strikeTarget != null && strikeCountdown > 0) {
                strikeCountdown--;

                // Spawn spiraling warning particles
                if (strikeCountdown % 5 == 0) {
                    spawnWarningParticles(strikeTarget);
                }

                // Announce at 2 seconds
                if (strikeCountdown == 40) {
                    player.sendMessage(
                            Text.literal("☄ ORBITAL STRIKE IN 2 SEKUNDEN! ☄")
                                    .formatted(Formatting.RED, Formatting.BOLD),
                            true
                    );
                }
            }

            // Phase 3: Execute the strike!
            if (strikeTarget != null && strikeCountdown == 0) {
                executeOrbitalStrike(strikeTarget);
                return; // Done, no reschedule
            }

            // Reschedule next tick
            if (strikeTarget != null || ticksWaited <= MAX_WAIT_TICKS) {
                world.getServer().execute(this);
            }
        }

        /**
         * Spawns spiraling particles around the target zone.
         */
        private void spawnWarningParticles(Vec3d pos) {
            double radius = 3.0;
            int count = 12;
            double angle = (ticksWaited * 15) * Math.PI / 180.0;
            for (int i = 0; i < count; i++) {
                double theta = angle + (2 * Math.PI * i / count);
                double px = pos.x + radius * Math.cos(theta);
                double pz = pos.z + radius * Math.sin(theta);
                world.spawnParticles(ParticleTypes.FLAME, px, pos.y + 0.5, pz, 1, 0, 0.1, 0, 0.05);
                world.spawnParticles(ParticleTypes.SOUL_FIRE_FLAME, px, pos.y + 1.5, pz, 1, 0, 0.1, 0, 0.05);
            }
            // Column of particles descending from sky
            for (int h = 0; h < 20; h += 2) {
                world.spawnParticles(ParticleTypes.ELECTRIC_SPARK,
                        pos.x + (Math.random() - 0.5) * 0.5,
                        pos.y + h,
                        pos.z + (Math.random() - 0.5) * 0.5,
                        1, 0.1, 0, 0.1, 0.1);
            }
        }

        /**
         * The actual orbital strike: massive explosion, lightning, particles, AOE damage.
         */
        private void executeOrbitalStrike(Vec3d pos) {
            // 1. Giant particle column from sky to ground
            for (int h = 0; h <= 60; h += 1) {
                double spread = Math.max(0, (30 - h) / 10.0);
                world.spawnParticles(ParticleTypes.EXPLOSION,
                        pos.x + (Math.random() - 0.5) * spread,
                        pos.y + h,
                        pos.z + (Math.random() - 0.5) * spread,
                        3, 0.2, 0, 0.2, 0.05);
                world.spawnParticles(ParticleTypes.FLAME,
                        pos.x + (Math.random() - 0.5) * spread * 0.5,
                        pos.y + h,
                        pos.z + (Math.random() - 0.5) * spread * 0.5,
                        2, 0.1, 0, 0.1, 0.1);
            }

            // 2. Multiple lightning bolts at and around the impact zone
            int boltCount = 5;
            for (int i = 0; i < boltCount; i++) {
                double bx = pos.x + (Math.random() - 0.5) * 6;
                double bz = pos.z + (Math.random() - 0.5) * 6;
                world.spawnLightningBolt(net.minecraft.server.world.ServerWorld.class.cast(world),
                        new net.minecraft.util.math.BlockPos((int) bx, (int) pos.y, (int) bz),
                        false, null);
            }
            // Central bolt
            world.spawnLightningBolt(world,
                    new net.minecraft.util.math.BlockPos((int) pos.x, (int) pos.y, (int) pos.z),
                    false, null);

            // 3. Giant explosions (no griefing — power 0 for no block damage, handled manually)
            world.createExplosion(null, pos.x, pos.y, pos.z,
                    6.0f, World.ExplosionSourceType.NONE);

            // 4. AOE damage + knockback to all nearby entities in 10-block radius
            Box aoeBox = new Box(pos.x - 10, pos.y - 5, pos.z - 10,
                    pos.x + 10, pos.y + 10, pos.z + 10);
            List<Entity> entities = world.getOtherEntities(player, aoeBox);

            for (Entity entity : entities) {
                if (entity instanceof LivingEntity living && !living.equals(player)) {
                    double dist = entity.getPos().distanceTo(pos);
                    if (dist <= 10) {
                        float damage = (float) (40.0 - dist * 3); // 40 dmg at center, scales with distance
                        damage = Math.max(5, damage);
                        living.damage(world.getDamageSources().lightningBolt(), damage);

                        // Knockback away from impact
                        Vec3d knockback = entity.getPos().subtract(pos).normalize().multiply(2.5);
                        entity.addVelocity(knockback.x, 1.5, knockback.z);
                        entity.velocityModified = true;
                    }
                }
            }

            // 5. Big shockwave particles expanding outward
            for (int ring = 1; ring <= 5; ring++) {
                double r = ring * 2.0;
                int points = ring * 8;
                for (int i = 0; i < points; i++) {
                    double angle = 2 * Math.PI * i / points;
                    double px = pos.x + r * Math.cos(angle);
                    double pz = pos.z + r * Math.sin(angle);
                    world.spawnParticles(ParticleTypes.EXPLOSION_EMITTER, px, pos.y, pz, 1, 0, 0, 0, 0);
                    world.spawnParticles(ParticleTypes.LAVA, px, pos.y + 0.5, pz, 3, 0.2, 0.1, 0.2, 0.3);
                }
            }

            // 6. Sound effects
            world.playSound(null, pos.x, pos.y, pos.z,
                    SoundEvents.ENTITY_GENERIC_EXPLODE, SoundCategory.WEATHER, 5.0f, 0.5f);
            world.playSound(null, pos.x, pos.y, pos.z,
                    SoundEvents.ENTITY_LIGHTNING_BOLT_IMPACT, SoundCategory.WEATHER, 5.0f, 0.8f);

            // 7. Notify player
            player.sendMessage(
                    Text.literal("☄ ORBITAL STRIKE EINGESCHLAGEN! ☄")
                            .formatted(Formatting.GOLD, Formatting.BOLD),
                    true
            );

            LOGGER.info("[BaconMod] Orbital Strike bei ({}, {}, {}) ausgeführt!",
                    (int) pos.x, (int) pos.y, (int) pos.z);
        }
    }
}
