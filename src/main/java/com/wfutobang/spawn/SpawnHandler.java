package com.wfutobang.spawn;

import com.mojang.logging.LogUtils;

import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

/**
 * 出生在负世界（wfutobang:evitagen）。
 * 出生：以负世界 (0,0) 为中心、半径 2 区块螺旋搜索地表落点；
 *       找不到则取 (0,100,0) 向下扫描落点；仍找不到就在 (0,100,0) 原地放置。
 * 重生：回当初记录的出生点（无记录时走同样的搜索逻辑）。
 */
@EventBusSubscriber(modid = NegativeSpawnAddon.MODID)
public final class SpawnHandler {

    private static final ResourceKey<Level> NEGATIVE_LEVEL = ResourceKey.create(
            Registries.DIMENSION,
            ResourceLocation.fromNamespaceAndPath("wfutobang", "evitagen"));

    private static final String SPAWNED_FLAG = "wfutobang_spawn_spawned_in_negative";
    private static final String PENDING_FLAG = "wfutobang_spawn_pending";
    private static final String SPAWN_X = "wfutobang_spawn_x";
    private static final String SPAWN_Y = "wfutobang_spawn_y";
    private static final String SPAWN_Z = "wfutobang_spawn_z";

    /** 出生点搜索范围：以 (0,0) 为中心螺旋搜索的最大区块半径。 */
    private static final int MAX_RADIUS_CHUNKS = 2;
    /** 搜索失败后的默认出生坐标。 */
    private static final BlockPos FALLBACK_POS = new BlockPos(0, 100, 0);

    private static final org.slf4j.Logger LOGGER = LogUtils.getLogger();

    @SubscribeEvent
    public static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || player.level().isClientSide()) {
            return;
        }
        var data = player.getPersistentData();
        if (data.getBooleanOr(SPAWNED_FLAG, false)) {
            return;
        }
        MinecraftServer server = player.level().getServer();
        if (server == null || server.getLevel(NEGATIVE_LEVEL) == null) {
            return;
        }
        data.putBoolean(PENDING_FLAG, true);
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            var data = player.getPersistentData();
            if (!data.getBooleanOr(PENDING_FLAG, false)) {
                continue;
            }
            data.putBoolean(PENDING_FLAG, false);
            ServerLevel destination = server.getLevel(NEGATIVE_LEVEL);
            if (destination == null) {
                continue;
            }
            BlockPos spawn = findSpawnPos(destination);
            saveSpawnPos(data, spawn);
            data.putBoolean(SPAWNED_FLAG, true);
            LOGGER.info("[wfutobang-spawn] 负世界Y范围 {}~{}, 出生落点 {}",
                    destination.getMinY(), destination.getMaxY(), spawn);
            player.teleportTo(destination,
                    spawn.getX() + 0.5D, spawn.getY(), spawn.getZ() + 0.5D,
                    Set.of(), player.getYRot(), player.getXRot(), true);
        }
    }

    @SubscribeEvent
    public static void onPlayerRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || player.level().isClientSide()) {
            return;
        }
        MinecraftServer server = player.level().getServer();
        if (server == null) {
            return;
        }
        ServerLevel destination = server.getLevel(NEGATIVE_LEVEL);
        if (destination == null) {
            return;
        }
        var data = player.getPersistentData();
        if (!data.getBooleanOr(SPAWNED_FLAG, false)) {
            return;
        }
        BlockPos spawn = loadSpawnPos(data, destination);
        player.teleportTo(destination,
                spawn.getX() + 0.5D, spawn.getY(), spawn.getZ() + 0.5D,
                Set.of(), player.getYRot(), player.getXRot(), true);
        LOGGER.info("[wfutobang-spawn] 玩家 {} 重生回负世界 {}",
                player.getName().getString(), spawn);
    }

    /** 螺旋搜索出生落点；失败则 (0,100,0) 向下扫；仍失败原地放置。 */
    private static BlockPos findSpawnPos(ServerLevel level) {
        BlockPos pos = spiralSearch(level);
        if (pos == null) {
            pos = scanDown(level, FALLBACK_POS);
        }
        return pos;
    }

    private static BlockPos spiralSearch(ServerLevel level) {
        Heightmap.Types type = Heightmap.Types.MOTION_BLOCKING_NO_LEAVES;
        int minY = level.getMinY();
        for (int radius = 0; radius <= MAX_RADIUS_CHUNKS; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
                        continue;
                    }
                    int x = dx * 16 + 8;
                    int z = dz * 16 + 8;
                    ChunkPos cp = new ChunkPos(x, z);
                    LevelChunk chunk = level.getChunk(cp.x, cp.z);
                    int surface = chunk.getHeight(type, x & 15, z & 15) + 1;
                    if (surface <= minY + 1) {
                        continue;
                    }
                    BlockPos pos = new BlockPos(x, surface, z);
                    if (isSafeStand(level, pos)) {
                        return pos;
                    }
                }
            }
        }
        return null;
    }

    /** 从 startY 向下逐格扫描，找到脚下实心且身体空的落点；失败则原地返回 startY。 */
    private static BlockPos scanDown(ServerLevel level, BlockPos start) {
        for (int y = start.getY(); y > level.getMinY(); y--) {
            BlockPos pos = new BlockPos(start.getX(), y, start.getZ());
            if (isSafeStand(level, pos)) {
                return pos;
            }
        }
        LOGGER.warn("[wfutobang-spawn] (0,100,0) 向下扫描无落点，原地放置");
        return start;
    }

    private static void saveSpawnPos(var data, BlockPos pos) {
        data.putDouble(SPAWN_X, pos.getX() + 0.5D);
        data.putDouble(SPAWN_Y, pos.getY());
        data.putDouble(SPAWN_Z, pos.getZ() + 0.5D);
    }

    private static BlockPos loadSpawnPos(var data, ServerLevel level) {
        if (data.contains(SPAWN_X)) {
            return new BlockPos((int) data.getDoubleOr(SPAWN_X, 0.5D),
                    (int) data.getDoubleOr(SPAWN_Y, 100),
                    (int) data.getDoubleOr(SPAWN_Z, 0.5D));
        }
        BlockPos pos = spiralSearch(level);
        if pos == null:
            pos = scanDown(level, FALLBACK_POS);
        }
        return pos;
    }

    private static BlockPos spiralSearch(ServerLevel level) {
        Heightmap.Types type = Heightmap.Types.MOTION_BLOCKING_NO_LEAVES;
        int minY = level.getMinY();
        for (int radius = 0; radius <= MAX_RADIUS_CHUNKS; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
                        continue;
                    }
                    int x = dx * 16 + 8;
                    int z = dz * 16 + 8;
                    ChunkPos cp = new ChunkPos(x, z);
                    LevelChunk chunk = level.getChunk(cp.x, cp.z);
                    int surface = chunk.getHeight(type, x & 15, z & 15) + 1;
                    if (surface <= minY + 1) {
                        continue;
                    }
                    BlockPos pos = new BlockPos(x, surface, z);
                    if (isSafeStand(level, pos)) {
                        return pos;
                    }
                }
            }
        }
        return null;
    }

    /** 从 startY 向下逐格扫描，找到脚下实心且身体空的落点；失败则原地返回 startY。 */
    private static BlockPos scanDown(ServerLevel level, BlockPos start) {
        for (int y = start.getY(); y > level.getMinY(); y--) {
            BlockPos pos = new BlockPos(start.getX(), y, start.getZ());
            if (isSafeStand(level, pos)) {
                return pos;
            }
        }
        LOGGER.warn("[wfutobang-spawn] (0,100,0) 向下扫描无落点，原地放置");
        return start;
    }

    private static void saveSpawnPos(var data, BlockPos pos) {
        data.putDouble(SPAWN_X, pos.getX() + 0.5D);
        data.putDouble(SPAWN_Y, pos.getY());
        data.putDouble(SPAWN_Z, pos.getZ() + 0.5D);
    }

    private static BlockPos loadSpawnPos(var data, ServerLevel level) {
        if (data.contains(SPAWN_X)) {
            return new BlockPos((int) data.getDoubleOr(SPAWN_X, 0.5D),
                    (int) data.getDoubleOr(SPAWN_Y, 100),
                    (int) data.getDoubleOr(SPAWN_Z, 0.5D));
        }
        BlockPos pos = spiralSearch(level);
        if (pos == null) {
            pos = scanDown(level, FALLBACK_POS);
        }
        return pos;
    }

    private static boolean isSafeStand(ServerLevel level, BlockPos pos) {
        var feet = level.getBlockState(pos);
        var head = level.getBlockState(pos.above());
        var ground = level.getBlockState(pos.below());
        return ground.isSolidRender()
                && feet.getCollisionShape(level, pos).isEmpty()
                && head.getCollisionShape(level, pos).isEmpty();
    }
}
