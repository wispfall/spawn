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
 * <p>
 * 本类不引用主模组任何类，只按维度 ID 判断，因此主模组不在时本附属模组也不崩。
 * <ul>
 *   <li>第一次进入存档（新建世界的"出生"）→ 传到负世界地表并打标记；</li>
 *   <li>之后登录不拉人（玩家可自由往返主世界/负世界）；</li>
 *   <li>死亡重生走原版逻辑（床/重生点），不受影响。</li>
 * </ul>
 */
@EventBusSubscriber(modid = NegativeSpawnAddon.MODID)
public final class SpawnHandler {

    /** 目标维度：主模组数据包生成的倒转世界。 */
    private static final ResourceKey<Level> NEGATIVE_LEVEL = ResourceKey.create(
            Registries.DIMENSION,
            ResourceLocation.fromNamespaceAndPath("wfutobang", "evitagen"));

    /** 持久数据标记键：是否已经完成过负世界出生传送。 */
    private static final String SPAWNED_FLAG = "wfutobang_spawn_spawned_in_negative";

    /** 出生点搜索范围：以 (0,0) 为中心螺旋搜索的最大区块半径。 */
    private static final int MAX_RADIUS_CHUNKS = 2;
    private static final String PENDING_FLAG = "wfutobang_spawn_pending";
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
        if (server == null) {
            return;
        }
        if (server.getLevel(NEGATIVE_LEVEL) == null) {
            return;
        }
        data.putBoolean(PENDING_FLAG, true);
    }

    /** 延迟一 tick 再传送：登录事件时玩家未完全就位，直接传会掉虚空。 */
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
            if (spawn == null) {
                LOGGER.warn("[wfutobang-spawn] 未找到安全落点，本次不传送，下次登录重试");
                return;
            }
            LOGGER.info("[wfutobang-spawn] 负世界Y范围 {}~{}, 落点 {}",
                    destination.getMinY(), destination.getMaxY(), spawn);
            data.putBoolean(SPAWNED_FLAG, true);
            player.teleportTo(destination,
                    spawn.getX() + 0.5D, spawn.getY(), spawn.getZ() + 0.5D,
                    Set.of(), player.getYRot(), player.getXRot(), true);
        }
    }

    /**
     * 从 (0,0) 开始螺旋搜索地表落脚点。
     * 1.21.9 起 {@code Level.getHeight} 对未加载区块不去生成、直接返回 min_y，
     * 所以必须先 {@code getChunk} 同步触发区块生成，再查区块高度图。
     */
    private static BlockPos findSpawnPos(ServerLevel level) {
        Heightmap.Types type = Heightmap.Types.MOTION_BLOCKING_NO_LEAVES;
        int minY = level.getMinY();
        for (int radius = 0; radius <= MAX_RADIUS_CHUNKS; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
                        continue; // 只扫当前环
                    }
                    int x = dx * 16 + 8;
                    int z = dz * 16 + 8;
                    ChunkPos cp = new ChunkPos(x, z);
                    LevelChunk chunk = level.getChunk(cp.x, cp.z);
                    int surface = chunk.getHeight(type, x & 15, z & 15) + 1;
                    if (surface <= minY + 1) {
                        continue; // 高度图没生成好（全是 min_y），换下一个点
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

    /** 落脚点要求：脚下实心、身体两格无碰撞（不会卡进方块）。 */
    private static boolean isSafeStand(ServerLevel level, BlockPos pos) {
        var feet = level.getBlockState(pos);
        var head = level.getBlockState(pos.above());
        var ground = level.getBlockState(pos.below());
        return ground.isSolidRender()
                && feet.getCollisionShape(level, pos).isEmpty()
                && head.getCollisionShape(level, pos).isEmpty();
    }

    /** 死亡重生：有床/重生锚就走原版；没有重生点时回负世界地表，避免被原版逻辑丢回主世界出生点。 */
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
        // 只对曾以负世界为初始出生点的玩家生效
        if (!data.getBooleanOr(SPAWNED_FLAG, false)) {
            return;
        }
        // 有有效重生点（床/锚）时不干预，交给原版
        if (player.getRespawnPosition() != null && !player.getRespawnPosition().equals(destination.dimension())
                || player.isRespawnForced()) {
            return;
        }
        BlockPos spawn = findSpawnPos(destination);
        if (spawn == null) {
            LOGGER.warn("[wfutobang-spawn] 重生未找到安全落点，交给原版逻辑");
            return;
        }
        data.putBoolean(SPAWNED_FLAG, true);
        player.teleportTo(destination,
                spawn.getX() + 0.5D, spawn.getY(), spawn.getZ() + 0.5D,
                Set.of(), player.getYRot(), player.getXRot(), true);
        LOGGER.info("[wfutobang-spawn] 玩家 {} 重生回负世界 {}", player.getName().getString(), spawn);
    }
}
