package com.wfutobang.spawn;

import net.neoforged.fml.common.Mod;

/**
 * wfutobang 附属模组：玩家出生在负世界（wfutobang:evitagen）。
 * <p>
 * 独立模组，不修改主模组任何文件；事件监听见 {@link SpawnHandler}。
 */
@Mod(NegativeSpawnAddon.MODID)
public final class NegativeSpawnAddon {
    public static final String MODID = "wfutobang_spawn";

    public NegativeSpawnAddon() {
        // 事件用 @EventBusSubscriber 自动注册，无需手动 addListener
    }
}
