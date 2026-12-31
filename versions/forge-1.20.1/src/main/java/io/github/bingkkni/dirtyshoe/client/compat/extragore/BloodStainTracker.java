package io.github.bingkkni.dirtyshoe.client.compat.extragore;

import io.github.bingkkni.dirtyshoe.client.ContactGrid;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import io.github.bingkkni.dirtyshoe.client.EquipmentTracker;
import io.github.bingkkni.dirtyshoe.client.FluidContact;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.core.physics.MediumContact;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.physics.RemotePlayerState;
import io.github.bingkkni.dirtyshoe.core.physics.SkinMask;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.physics.StainMaterial;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.ActionSettings;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

// 纯客户端独立的 Extra Gore 血渍追踪器：按玩家惰性维护血渍层、护甲绑定与复用介质清洗
public final class BloodStainTracker {
    // 血渍追踪范围、低腿沾染高度、步距预算与左右腿偏移常量
    public static final class Const {
        public static final int MAX_SUBSTEPS = 4; // 高速移动时的最大脚底插值子步数
        public static final int MAX_OPERATIONS = 64; // 单脚单 tick 最大血渍命中结算次数
        public static final double TRACK_DISTANCE_SQ = 48.0 * 48.0; // 可见远端玩家追踪距离平方上限
        public static final double MAX_BLOOD_HEIGHT = 4.0; // 允许踩血染及的脚踝与鞋底最大高度
        public static final double SUBSTEP_DISTANCE = 0.25; // 脚底轨迹插值的目标子步距离
        public static final double BLOOD_STEP_DIVISOR = 0.22; // 踩血移动距离换算为命中预算的除数
        public static final double LANDING_PULSE = 0.45; // 落地踩血时的额外一次性命中预算
        public static final double LEG_OFFSET = LegKinematics.Const.LEG_PIVOT_X * LegKinematics.Const.PLAYER_RENDER_SCALE; // 单腿中心相对中线的世界横向偏移
        public static final double DEGREE_TO_RAD = Math.PI / 180.0; // 角度转弧度系数

        private Const() {}
    }

    // 单槽位护甲血渍保守连续性绑定，仅在引用变化且缺少一致服务端标识时校验签名
    public static final class SlotBinding {
        Item lastItem;
        ItemStack lastStackRef;
        String lastServerId = "";
        public SoilLayer layer;

        // 清空绑定引用与该槽位累积血渍
        public void clear() {
            lastItem = null;
            lastStackRef = null;
            lastServerId = "";
            layer = null;
        }

        // 依据装备类型、服务端标识与规范签名判定是否沿用既有血渍层
        public SoilLayer resolve(
            EquipmentSlot slot,
            ItemStack stack,
            boolean create,
            Function<ItemStack, String> serverIdFn,
            Function<ItemStack, String> canonicalSigFn
        ) {
            String serverId;
            String prevSig;
            String currSig;
            Item item;

            if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof ArmorItem armor) || armor.getEquipmentSlot() != slot) {
                clear();
                return null;
            }
            item = stack.getItem();
            serverId = serverIdFn.apply(stack);
            if (serverId == null) serverId = "";
            if (layer != null) {
                if (item != lastItem) {
                    clear();
                } else if (!serverId.isEmpty() && !lastServerId.isEmpty() && !serverId.equals(lastServerId)) {
                    clear();
                } else if (stack != lastStackRef) {
                    if (serverId.isEmpty() || lastServerId.isEmpty()) {
                        // 换栈时校验上一引用的当前标签，旧栈取空后仍结合绑定物品身份读取其最新标签
                        prevSig = lastStackRef.isEmpty()
                            ? EquipmentTracker.boundSignature(lastStackRef, lastItem)
                            : canonicalSigFn.apply(lastStackRef);
                        currSig = canonicalSigFn.apply(stack);
                        if (prevSig == null || !prevSig.equals(currSig)) clear();
                    }
                }
            }
            lastItem = item;
            lastStackRef = stack;
            lastServerId = serverId;
            if (layer == null && create) {
                layer = new SoilLayer();
                SkinMask.applyStandardArmorMask(layer, slot == EquipmentSlot.FEET);
            }
            return layer;
        }
    }

    // 单个玩家独立的惰性血渍状态、位移基线、双脚预算与清洗模拟实例
    public static final class PlayerBlood {
        double prevX;
        double prevY;
        double prevZ;
        double leftBudget;
        double rightBudget;
        boolean initialized;
        boolean wasOnGround = true;
        final int[] candidates = new int[LegPixel.Const.COUNT];
        public final SlotBinding boots = new SlotBinding();
        public final SlotBinding leggings = new SlotBinding();
        final SplittableRandom random;
        public SoilState blood;
        PlayerSimulation washSim;

        // 按指定随机种子初始化单个玩家血渍容器
        public PlayerBlood(long seed) {
            this.random = new SplittableRandom(seed);
        }

        // 惰性分配血渍状态与清洗步进器
        public SoilState ensureBlood(long seed) {
            if (blood == null) {
                blood = new SoilState(seed);
                // 派生独立清洗随机序列，避免影响踩血落点分布
                washSim = new PlayerSimulation(blood, new Climate(), seed ^ 0x517cc1b727220a95L);
            }
            return blood;
        }

        // 重置位移基线、双脚预算与清洗会话
        public void resetMotion() {
            initialized = false;
            wasOnGround = true;
            leftBudget = 0.0;
            rightBudget = 0.0;
            if (washSim != null) washSim.teleport();
        }

        // 死亡时清除皮肤血渍与位移会话，保留护甲血渍直至换装
        public void onDeath() {
            if (blood != null) blood.clearSkinOnly();
            resetMotion();
        }

        // 同步装备槽位血渍层、裤腿外层显示与护甲开关到血渍状态
        public void syncState(
            boolean armorCheck,
            boolean leftOuter,
            boolean rightOuter,
            ItemStack bootsStack,
            ItemStack legsStack,
            boolean createArmor,
            Function<ItemStack, String> serverIdFn,
            Function<ItemStack, String> canonicalSigFn
        ) {
            SoilLayer resolvedBoots = boots.resolve(EquipmentSlot.FEET, bootsStack, createArmor && armorCheck, serverIdFn, canonicalSigFn);
            SoilLayer resolvedLegs = leggings.resolve(EquipmentSlot.LEGS, legsStack, createArmor && armorCheck, serverIdFn, canonicalSigFn);

            if (blood == null) return;
            blood.armorCheck = armorCheck;
            blood.leftOuter = leftOuter;
            blood.rightOuter = rightOuter;
            blood.boots = resolvedBoots;
            blood.leggings = resolvedLegs;
            if (!hasAnyBlood(blood)) washSim.resetWashSessions();
        }

        // 在指定脚的鞋底与低脚踝范围内按接触权重将非浮尘血渍写入最外露图层
        public int applyFootBlood(int leg, double budgetDelta, int rgb) {
            int operations;
            int count;
            int chosen;
            int pixel;
            int applied = 0;
            double sum;
            double draw;
            SoilLayer exp;

            if (!Double.isFinite(budgetDelta) || budgetDelta <= 0.0 || blood == null) return 0;
            // 累计对应单脚的沾血预算并提取有界整数命中次数
            if (leg == LegPixel.Const.LEG_LEFT) {
                leftBudget += budgetDelta;
                operations = Math.min(Const.MAX_OPERATIONS, (int) leftBudget);
                leftBudget = Double.isFinite(leftBudget) ? leftBudget % 1.0 : 0.0;
            } else {
                rightBudget += budgetDelta;
                operations = Math.min(Const.MAX_OPERATIONS, (int) rightBudget);
                rightBudget = Double.isFinite(rightBudget) ? rightBudget % 1.0 : 0.0;
            }
            if (operations <= 0) return 0;
            for (int n = 0; n < operations; n++) {
                count = 0;
                sum = 0.0;
                for (int i = 0; i < LegPixel.Const.COUNT; i++) {
                    if (LegPixel.LEGS[i] != leg || LegPixel.HEIGHTS[i] > Const.MAX_BLOOD_HEIGHT) continue;
                    exp = blood.exposed(i);
                    if (!exp.exists(i) || exp.depth[i] >= SoilState.Const.SATURATION_LIMIT) continue;
                    candidates[count++] = i;
                    // 仅累加低脚踝与鞋底候选像素的地面接触权重
                    sum += LegPixel.GROUND_WEIGHTS[i];
                }
                if (count == 0 || sum <= 0.0) break;
                // 将随机落点映射到累计权重区间
                draw = random.nextDouble() * sum;
                chosen = candidates[count - 1];
                for (int j = 0; j < count; j++) {
                    pixel = candidates[j];

                    // 按权重区间抽取本次命中的像素
                    draw -= LegPixel.GROUND_WEIGHTS[pixel];
                    if (draw <= 0.0) {
                        chosen = pixel;
                        break;
                    }
                }
                // 血渍直接写入外露层且设为非浮尘，防止穿透靴子或被干跳抖落
                blood.exposed(chosen).hit(chosen, rgb & 0xffffff, false);
                applied++;
            }
            return applied;
        }

        // 设置全部可见血渍层面积覆盖率，清零时不动普通灰尘
        public void setCoverage(double ratio, int fallbackRgb) {
            int rgb;

            if (ratio <= 0.0 && blood == null) return;
            ensureBlood(random.nextLong());
            rgb = representativeTint(blood);
            if (rgb < 0) rgb = fallbackRgb;
            blood.setCoverage(ratio, new StainMaterial(rgb, 0.0f, SoilLayer.Const.FIRST_HIT_DEPTH));
            if (!hasAnyBlood(blood)) washSim.resetWashSessions();
        }

        // 调整既有血渍平均浓度并在清空时释放清洗会话，无血渍时返回 false
        public boolean setConcentration(double ratio) {
            boolean updated;

            if (blood == null || !hasAnyBlood(blood)) return false;
            updated = blood.setConcentration(ratio);
            if (updated && (ratio == 0.0 || !hasAnyBlood(blood))) washSim.resetWashSessions();
            return updated;
        }

        // 使用独立清洗模拟实例按介质接触清洗血渍且不叠加灰尘或浑水浸染
        public void wash(
            MediumContact contact,
            boolean spectator,
            boolean swimming,
            boolean canMove,
            double horizontal,
            double distance,
            ActionSettings actions
        ) {
            if (washSim == null) return;
            if (!hasAnyBlood(blood)) {
                washSim.resetWashSessions();
                return;
            }
            washSim.tickContacts(
                contact,
                spectator,
                swimming,
                canMove,
                horizontal,
                distance,
                0.0,
                actions,
                0.0,
                PlayerSimulation.WashPolicy.Const.DEFAULT
            );
            if (!hasAnyBlood(blood)) washSim.resetWashSessions();
        }
    }

    private final DirtyShoeEngine engine;
    private final Map<UUID, PlayerBlood> players = new HashMap<>();
    private final Set<UUID> present = new HashSet<>();
    private final List<AbstractClientPlayer> pendingStep = new ArrayList<>();
    private final LegKinematics.Sampler contactSampler = new LegKinematics.Sampler(true);
    private final ExtraGoreBridge.SampleResult sample = new ExtraGoreBridge.SampleResult();
    private Object previousDimension;

    // 绑定所属游戏会话引擎
    public BloodStainTracker(DirtyShoeEngine engine) {
        this.engine = engine;
    }

    // 判断血渍状态中是否仍存在任意未清零像素
    public static boolean hasAnyBlood(SoilState state) {
        if (state == null) return false;
        return !state.inner.isEmpty()
            || !state.outer.isEmpty()
            || (state.boots != null && !state.boots.isEmpty())
            || (state.leggings != null && !state.leggings.isEmpty());
    }

    // 查找当前可见血渍层的代表色作为新增手动血渍的参考色调
    private static int representativeTint(SoilState state) {
        int tint;

        for (SoilLayer layer : state.layers()) {
            tint = layer.representativeTint();
            if (tint >= 0) return tint;
        }
        return -1;
    }

    // 计算指定玩家与脚侧在世界坐标中的脚底采样点
    static double footOffsetX(float bodyYawDeg, int leg) {
        // 将身体偏航角度换算为弧度
        double rad = bodyYawDeg * Const.DEGREE_TO_RAD;
        double sign = leg == LegPixel.Const.LEG_RIGHT ? -1.0 : 1.0;

        // 与 LegKinematics 偏航投影一致的左右腿横向偏移
        return sign * Const.LEG_OFFSET * Math.cos(rad);
    }

    // 计算指定玩家与脚侧在世界坐标中的 Z 轴脚底偏移
    static double footOffsetZ(float bodyYawDeg, int leg) {
        // 将身体偏航角度换算为弧度
        double rad = bodyYawDeg * Const.DEGREE_TO_RAD;
        double sign = leg == LegPixel.Const.LEG_RIGHT ? -1.0 : 1.0;

        // 与 LegKinematics 偏航投影一致的左右腿纵向偏移
        return sign * Const.LEG_OFFSET * Math.sin(rad);
    }

    // 每客户端 tick（在 Extra Gore 之后）推进附近玩家的踩血判定与独立介质清洗
    public void tick(Minecraft mc) {
        int steps;
        double px;
        double py;
        double pz;
        double dx;
        double dy;
        double dz;
        double distSq;
        double horizontal;
        double distance;
        double ix;
        double iy;
        double iz;
        double subHorizontal;
        double fx;
        double fz;
        boolean justLanded;
        boolean canMove;
        boolean checkFluid;
        boolean checkSnow;
        boolean hasBlood;
        boolean moving;
        boolean armorCheck;
        boolean ready = false;
        UUID selfId;
        AbstractClientPlayer self;
        PlayerBlood state;
        MediumContact contact;
        LegKinematics.Pose pose;

        if (!ExtraGoreBridge.isAvailable() || engine.session.protocolMismatch) {
            if (!players.isEmpty() || previousDimension != null) clear();
            return;
        }
        if (mc == null || mc.player == null || mc.level == null || mc.isPaused()) return;
        self = mc.player;
        selfId = self.getUUID();
        if (previousDimension != mc.level.dimension()) {
            previousDimension = mc.level.dimension();
            retainPlayers(Set.of(selfId));
            state = players.get(selfId);
            if (state != null) state.resetMotion();
        }
        present.clear();
        pendingStep.clear();
        for (AbstractClientPlayer player : mc.level.players()) {
            // 按与本地玩家的距离平方筛选追踪目标
            if (player != self && player.distanceToSqr(self) > Const.TRACK_DISTANCE_SQ) continue;
            present.add(player.getUUID());
            state = players.get(player.getUUID());
            if (player.isDeadOrDying()) {
                if (state != null) state.onDeath();
                continue;
            }
            if (state == null) {
                // 混合玩家标识与创建时刻生成独立采样种子
                state = new PlayerBlood(player.getUUID().getLeastSignificantBits() ^ System.nanoTime());
                players.put(player.getUUID(), state);
            }
            armorCheck = armorCheckFor(player, self);
            state.syncState(
                armorCheck,
                player.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG),
                player.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG),
                player.getItemBySlot(EquipmentSlot.FEET),
                player.getItemBySlot(EquipmentSlot.LEGS),
                false,
                EquipmentTracker::serverId,
                EquipmentTracker::canonicalSignature
            );
            px = player.getX();
            py = player.getY();
            pz = player.getZ();
            canMove = !player.isPassenger() && !player.getAbilities().flying && !player.isFallFlying()
                && !player.isSpectator() && !player.isSleeping();
            if (!state.initialized) {
                state.prevX = px;
                state.prevY = py;
                state.prevZ = pz;
                state.wasOnGround = player.onGround();
                state.initialized = true;
                continue;
            }
            // 计算本次移动的三轴位移及平方距离
            dx = px - state.prevX;
            dy = py - state.prevY;
            dz = pz - state.prevZ;
            // 计算三轴位移平方以排除瞬移
            distSq = dx * dx + dy * dy + dz * dz;
            if (distSq > PlayerSimulation.Const.TELEPORT_DIST_SQ || !Double.isFinite(distSq)) {
                state.resetMotion();
                state.prevX = px;
                state.prevY = py;
                state.prevZ = pz;
                state.wasOnGround = player.onGround();
                state.initialized = true;
                continue;
            }
            // 计算水平移动距离，判断是否需要脚底轨迹采样
            horizontal = Math.hypot(dx, dz);
            justLanded = !state.wasOnGround && player.onGround();
            if (canMove && player.onGround() && (horizontal > PlayerSimulation.Const.MOVE_EPSILON || justLanded)) {
                pendingStep.add(player);
            } else {
                state.prevX = px;
                state.prevY = py;
                state.prevZ = pz;
                state.wasOnGround = player.onGround();
            }
            hasBlood = hasAnyBlood(state.blood);
            if (!hasBlood) {
                if (state.washSim != null) state.washSim.resetWashSessions();
                continue;
            }
            // 将三轴位移平方转换为介质清洗所需的实际距离
            distance = Math.sqrt(distSq);
            moving = distance > PlayerSimulation.Const.MOVE_EPSILON;
            checkFluid = player.isInWater() || player.isInLava() || ContactGrid.hasFireOrCauldronNearby(mc.level, player.getBoundingBox());
            checkSnow = !player.isSpectator() && (player.isInPowderSnow || ContactGrid.hasSnowNearby(mc.level, player.getBoundingBox()));
            if (!checkFluid && !checkSnow) {
                state.wash(MediumContact.Const.EMPTY, player.isSpectator(), player.isSwimming(), canMove, horizontal, distance, engine.rules.actions());
            } else {
                pose = new LegKinematics.Pose(
                    px, py, pz, player.yBodyRot, player.getXRot(),
                    player.walkAnimation.position(1.0f), Math.min(player.walkAnimation.speed(1.0f), 1.0f),
                    player.isCrouching(), player.isSwimming(), player.isInWater(),
                    player.getSwimAmount(1.0f), 1.0f, player.isVisuallySwimming()
                );
                contact = contactSampler.sample(
                    pose, moving, checkSnow, checkFluid,
                    (bx, by, bz, out) -> ContactGrid.sampleCell(mc.level, bx, by, bz, out, biome -> FluidContact.dirtyBiome(biome, engine.rules))
                );
                state.wash(contact, player.isSpectator(), player.isSwimming(), canMove, horizontal, distance, engine.rules.actions());
            }
        }
        retainPlayers(present);
        if (!pendingStep.isEmpty()) ready = ExtraGoreBridge.prepareTick();
        if (!ExtraGoreBridge.isAvailable()) {
            clear();
            return;
        }
        for (AbstractClientPlayer player : pendingStep) {
            state = players.get(player.getUUID());
            if (state == null) continue;
            px = player.getX();
            py = player.getY();
            pz = player.getZ();
            // 复算本步三轴位移与水平步距以供子步插值采样
            dx = px - state.prevX;
            dy = py - state.prevY;
            dz = pz - state.prevZ;
            // 计算水平步距以划分脚底采样子步
            horizontal = Math.hypot(dx, dz);
            justLanded = !state.wasOnGround && player.onGround();
            if (ready) {
                armorCheck = armorCheckFor(player, self);
                // 按水平移动距离计算有界插值子步数
                steps = Math.max(1, Math.min(Const.MAX_SUBSTEPS, (int) Math.ceil(horizontal / Const.SUBSTEP_DISTANCE)));
                // 将水平步距均分到各个插值采样点
                subHorizontal = horizontal / steps;
                for (int s = 1; s <= steps; s++) {
                    // 沿玩家移动轨迹插值当前子步的世界坐标
                    ix = state.prevX + dx * s / steps;
                    iy = state.prevY + dy * s / steps;
                    iz = state.prevZ + dz * s / steps;
                    for (int leg = LegPixel.Const.LEG_RIGHT; leg <= LegPixel.Const.LEG_LEFT; leg++) {
                        // 将左右脚相对身体朝向的偏移映射到世界坐标
                        fx = ix + footOffsetX(player.yBodyRot, leg);
                        fz = iz + footOffsetZ(player.yBodyRot, leg);
                        ExtraGoreBridge.sampleGround(fx, iy, fz, sample);
                        if (!ExtraGoreBridge.isAvailable()) {
                            clear();
                            return;
                        }
                        if (!sample.hit) continue;
                        ensurePreparedForPlayer(state, player, self, armorCheck);
                        // 水平移动预算与落地额外脉冲共同推进单脚沾血
                        state.applyFootBlood(
                            leg,
                            (subHorizontal / Const.BLOOD_STEP_DIVISOR + (justLanded && s == steps ? Const.LANDING_PULSE : 0.0)) * sample.strength,
                            sample.rgb
                        );
                    }
                }
            }
            state.prevX = px;
            state.prevY = py;
            state.prevZ = pz;
            state.wasOnGround = player.onGround();
        }
        present.clear();
        pendingStep.clear();
    }

    // 确定目标玩家当前生效的护甲保护开关
    private boolean armorCheckFor(AbstractClientPlayer player, AbstractClientPlayer self) {
        RemotePlayerState remote = player == self ? null : engine.remoteVisuals.get(player.getUUID());

        return remote != null ? remote.soil.armorCheck : engine.soil.armorCheck;
    }

    // 仅在真正命中血渍时惰性创建该玩家的血渍容器与护甲血渍层
    private void ensurePreparedForPlayer(PlayerBlood state, AbstractClientPlayer player, AbstractClientPlayer self, boolean armorCheck) {
        // 派生该玩家独立的血渍物理状态种子
        SoilState blood = state.ensureBlood(player.getUUID().getMostSignificantBits() ^ System.nanoTime());

        if (player == self && engine.soil.inner.sampled && engine.soil.outer.sampled) {
            copyMask(blood, engine.soil);
        }
        state.syncState(
            armorCheck,
            player.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG),
            player.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG),
            player.getItemBySlot(EquipmentSlot.FEET),
            player.getItemBySlot(EquipmentSlot.LEGS),
            true,
            EquipmentTracker::serverId,
            EquipmentTracker::canonicalSignature
        );
    }

    // 同步皮肤原图遮罩以保证外层裤腿透明度一致
    private static void copyMask(SoilState target, SoilState source) {
        System.arraycopy(source.inner.original, 0, target.inner.original, 0, LegPixel.Const.COUNT);
        System.arraycopy(source.outer.original, 0, target.outer.original, 0, LegPixel.Const.COUNT);
        target.inner.sampled = source.inner.sampled;
        target.outer.sampled = source.outer.sampled;
    }

    // 供血渍指令设置本地玩家血渍覆盖率，清零时绝不修改普通灰尘
    public void setLocalBloodCoverage(Minecraft mc, double ratio) {
        AbstractClientPlayer self;
        PlayerBlood state;
        SoilState blood;

        if (mc == null || mc.player == null) return;
        self = mc.player;
        state = players.get(self.getUUID());
        if (ratio <= 0.0) {
            if (state == null || state.blood == null) return;
            state.syncState(
                engine.soil.armorCheck,
                self.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG),
                self.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG),
                self.getItemBySlot(EquipmentSlot.FEET),
                self.getItemBySlot(EquipmentSlot.LEGS),
                false,
                EquipmentTracker::serverId,
                EquipmentTracker::canonicalSignature
            );
            state.setCoverage(0.0, ExtraGoreBridge.defaultBloodRgb());
            return;
        }
        if (state == null) {
            // 混合玩家标识与创建时刻生成独立采样种子
            state = new PlayerBlood(self.getUUID().getLeastSignificantBits() ^ System.nanoTime());
            players.put(self.getUUID(), state);
        }
        // 派生该玩家独立的血渍物理状态种子
        blood = state.ensureBlood(self.getUUID().getMostSignificantBits() ^ System.nanoTime());
        if (engine.soil.inner.sampled && engine.soil.outer.sampled) copyMask(blood, engine.soil);
        state.syncState(
            engine.soil.armorCheck,
            self.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG),
            self.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG),
            self.getItemBySlot(EquipmentSlot.FEET),
            self.getItemBySlot(EquipmentSlot.LEGS),
            true,
            EquipmentTracker::serverId,
            EquipmentTracker::canonicalSignature
        );
        state.setCoverage(ratio, ExtraGoreBridge.defaultBloodRgb());
    }

    // 供血渍指令设置本地玩家既有血渍浓度，无血渍时返回 false
    public boolean setLocalBloodConcentration(Minecraft mc, double ratio) {
        AbstractClientPlayer self;
        PlayerBlood state;

        if (mc == null || mc.player == null) return false;
        self = mc.player;
        state = players.get(self.getUUID());
        if (state == null || state.blood == null) return false;
        state.syncState(
            engine.soil.armorCheck,
            self.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG),
            self.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG),
            self.getItemBySlot(EquipmentSlot.FEET),
            self.getItemBySlot(EquipmentSlot.LEGS),
            false,
            EquipmentTracker::serverId,
            EquipmentTracker::canonicalSignature
        );
        return state.setConcentration(ratio);
    }

    // 供渲染层查询指定玩家是否存在皮肤血渍视图，干净时返回 null
    public SoilState skinBlood(UUID uuid) {
        PlayerBlood state = players.get(uuid);

        if (state == null || state.blood == null) return null;
        return (!state.blood.inner.isEmpty() || !state.blood.outer.isEmpty()) ? state.blood : null;
    }

    // 供渲染层校验槽位装备连续性后返回对应护甲血渍层，干净或换装返回 null
    public SoilLayer armorBlood(UUID uuid, EquipmentSlot slot, ItemStack stack) {
        PlayerBlood state = players.get(uuid);
        SlotBinding binding;
        SoilLayer layer;

        if (state == null) return null;
        binding = slot == EquipmentSlot.FEET ? state.boots : slot == EquipmentSlot.LEGS ? state.leggings : null;
        if (binding == null || binding.layer == null) return null;
        layer = binding.resolve(slot, stack, false, EquipmentTracker::serverId, EquipmentTracker::canonicalSignature);
        return layer != null && !layer.isEmpty() ? layer : null;
    }

    // 移除不再追踪的玩家血渍状态并同步释放关联的动态皮肤纹理缓存
    private void retainPlayers(Set<UUID> keep) {
        players.entrySet().removeIf(entry -> {
            PlayerBlood state;

            if (keep.contains(entry.getKey())) return false;
            state = entry.getValue();
            if (engine != null && engine.textures != null
                    && (state.blood != null || state.boots.layer != null || state.leggings.layer != null)) {
                engine.textures.removePlayer(entry.getKey());
            }
            return true;
        });
    }

    // 清空全部玩家血渍缓存并释放 Extra Gore 精灵快照引用
    public void clear() {
        retainPlayers(Set.of());
        present.clear();
        pendingStep.clear();
        previousDimension = null;
        ExtraGoreBridge.invalidateAtlasCache();
    }
}
