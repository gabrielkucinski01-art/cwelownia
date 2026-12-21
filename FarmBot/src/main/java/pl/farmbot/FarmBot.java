package pl.farmbot;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.block.BarrelBlock;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.CropBlock;
import net.minecraft.block.enums.ChestType;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import org.lwjgl.glfw.GLFW;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;

public class FarmBot {

    public enum Mode {
        BOTH(true, true), PLANT(false, true), HARVEST(true, false);
        final boolean harvest, plant;
        Mode(boolean harvest, boolean plant) { this.harvest = harvest; this.plant = plant; }
    }

    enum State { IDLE, FARM, TO_CHEST, DEPOSIT }

    // ---- USTAWIENIA ----
    static final int EAT_BELOW = 14;            // jedz gdy głód <= 14 (z 20)
    static final int KEEP_SEEDS = 64;           // tyle nasion zostaje w ekwipunku
    static final double CHEST_REACH = 3.5;      // jak blisko skrzynki stanąć
    static final double PRICE = 0.88;           // $ za jedną zebraną pszenicę
    static final int ACTION_DELAY = 6;          // ticków między niszczeniem/sadzeniem (+0..3 losowo)
    static final int DEPOSIT_DELAY = 8;         // ticków między przeniesieniem stacków do skrzyni (+0..4)
    static final float ROT_YAW = 20f;           // max obrót w poziomie na tick (stopnie)
    static final float ROT_PITCH = 14f;         // max obrót w pionie na tick (stopnie)

    static final Set<Item> BAD_FOOD = Set.of(
            Items.ROTTEN_FLESH, Items.SPIDER_EYE, Items.PUFFERFISH, Items.POISONOUS_POTATO,
            Items.CHICKEN, Items.SUSPICIOUS_STEW, Items.CHORUS_FRUIT,
            Items.GOLDEN_APPLE, Items.ENCHANTED_GOLDEN_APPLE);

    static final Random rnd = new Random();
    static KeyBinding guiKey;

    static State state = State.IDLE;
    static Mode mode = Mode.BOTH;
    static boolean running = false;
    static final BlockPos[] points = new BlockPos[4];
    static BlockPos chestPos;

    // statystyki
    static long runTicks = 0;
    static int harvested = 0, planted = 0, deposits = 0;
    static BlockPos pendingBreak, pendingPlant;

    static BlockPos target;
    static int targetTicks, tickCounter, cooldown, alignTicks, chestAlign;
    static final Map<BlockPos, Integer> blacklist = new HashMap<>();

    static boolean eating, warnedFood, warnedChest;
    static int chestTicks, depositTicks, depositIdle, depositCooldown, chestFails;
    static final Set<Integer> tried = new HashSet<>();

    static float yawDev, pitchDev;

    public static void init() {
        guiKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.farmbot.gui", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_V,
                "key.categories.misc"));
        ClientTickEvents.END_CLIENT_TICK.register(FarmBot::tick);
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> register(dispatcher));
    }

    // ================= KOMENDY =================

    static void register(CommandDispatcher<FabricClientCommandSource> d) {
        d.register(ClientCommandManager.literal("set")
                .then(ClientCommandManager.argument("nr", IntegerArgumentType.integer(1, 4)).executes(c -> {
                    int nr = IntegerArgumentType.getInteger(c, "nr");
                    points[nr - 1] = lookPos(true);
                    msg("Punkt " + nr + ": " + points[nr - 1].toShortString() + " (" + pointCount() + "/4)");
                    return 1;
                })));

        d.register(ClientCommandManager.literal("seed").executes(c -> { begin(Mode.PLANT); return 1; }));
        d.register(ClientCommandManager.literal("plug").executes(c -> { begin(Mode.HARVEST); return 1; }));

        d.register(ClientCommandManager.literal("farmbot")
                .then(ClientCommandManager.literal("chest").executes(c -> {
                    MinecraftClient mc = MinecraftClient.getInstance();
                    if (mc.crosshairTarget instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
                        BlockPos q = bhr.getBlockPos();
                        BlockState st = mc.world.getBlockState(q);
                        if (st.getBlock() instanceof ChestBlock) {
                            chestPos = q.toImmutable();
                            boolean dbl = st.get(ChestBlock.CHEST_TYPE) != ChestType.SINGLE;
                            msg((dbl ? "Podwójna skrzynia" : "Skrzynia") + " ustawiona: " + chestPos.toShortString());
                            return 1;
                        }
                        if (st.getBlock() instanceof BarrelBlock) {
                            chestPos = q.toImmutable();
                            msg("Beczka ustawiona: " + chestPos.toShortString());
                            return 1;
                        }
                    }
                    msg("Patrz bezpośrednio na skrzynię (lub beczkę) i wpisz komendę ponownie.");
                    return 0;
                }))
                .then(ClientCommandManager.literal("start").executes(c -> { begin(Mode.BOTH); return 1; }))
                .then(ClientCommandManager.literal("stop").executes(c -> { stop("FarmBot STOP"); return 1; }))
                .then(ClientCommandManager.literal("status").executes(c -> {
                    msg("Stan: " + state + " (" + mode + "), punkty pola: " + pointCount() + "/4, skrzynia=" + chestPos);
                    return 1;
                })));
    }

    static void begin(Mode m) {
        if (pointCount() < 2) {
            msg("Najpierw zaznacz pole: /set 1, /set 2, /set 3, /set 4 (min. 2 punkty).");
            return;
        }
        if (chestPos == null) msg("Uwaga: brak skrzyni (/farmbot chest) - nie będę odkładać rzeczy.");
        mode = m;
        running = true;
        state = State.FARM;
        target = null;
        eating = false;
        warnedFood = false;
        warnedChest = false;
        cooldown = 0;
        pendingBreak = null;
        pendingPlant = null;
        msg("FarmBot START (" + m + ")");
    }

    static void resetStats() {
        runTicks = 0;
        harvested = 0;
        planted = 0;
        deposits = 0;
    }

    static int pointCount() {
        int n = 0;
        for (BlockPos q : points) if (q != null) n++;
        return n;
    }

    /** Blok na który patrzysz (pole uprawne -> przesuwa na poziom roślin). */
    static BlockPos lookPos(boolean cropLevel) {
        MinecraftClient mc = MinecraftClient.getInstance();
        BlockPos pos;
        if (mc.crosshairTarget instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            pos = bhr.getBlockPos();
        } else {
            pos = mc.player.getBlockPos().down();
        }
        if (cropLevel && mc.world.getBlockState(pos).isOf(Blocks.FARMLAND)) pos = pos.up();
        return pos.toImmutable();
    }

    static void msg(String s) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player != null) mc.player.sendMessage(Text.literal("[FarmBot] " + s), false);
    }

    static void stop(String why) {
        running = false;
        state = State.IDLE;
        target = null;
        eating = false;
        releaseKeys(MinecraftClient.getInstance());
        if (why != null) msg(why);
    }

    // ================= GŁÓWNA PĘTLA =================

    static void tick(MinecraftClient mc) {
        while (guiKey.wasPressed()) {
            if (mc.currentScreen == null && mc.player != null) mc.setScreen(new FarmBotScreen());
        }
        if (!running) return;
        ClientPlayerEntity p = mc.player;
        if (p == null || mc.world == null || mc.interactionManager == null) {
            running = false;
            state = State.IDLE;
            return;
        }
        if (p.isDead()) { stop("Zginąłeś - FarmBot zatrzymany."); return; }
        tickCounter++;
        if (cooldown > 0) cooldown--;

        if (state == State.DEPOSIT) { runTicks++; deposit(mc, p); return; }
        if (mc.currentScreen != null) { releaseKeys(mc); return; } // pauza przy otwartym oknie
        runTicks++;

        // jedzenie ma priorytet - przy jedzeniu bot nie niszczy ani nie sadzi
        if (handleEating(mc, p)) return;

        if (state == State.FARM && chestPos != null && freeSlots(p) == 0) {
            state = State.TO_CHEST;
            chestTicks = 0;
            chestAlign = 0;
            target = null;
            msg("Ekwipunek pełny - idę do skrzyni.");
        } else if (state == State.FARM && chestPos == null && freeSlots(p) == 0 && !warnedChest) {
            warnedChest = true;
            msg("Ekwipunek pełny, a nie ustawiono skrzyni!");
        }

        if (state == State.TO_CHEST) { goToChest(mc, p); return; }
        farm(mc, p);
    }

    // ================= FARMIENIE =================

    static void farm(MinecraftClient mc, ClientPlayerEntity p) {
        World w = mc.world;

        // zaliczanie statystyk dopiero gdy serwer potwierdził zmianę (brak cofnięcia)
        if (cooldown == 0) {
            if (pendingBreak != null) {
                if (w.getBlockState(pendingBreak).isAir()) harvested++;
                pendingBreak = null;
            }
            if (pendingPlant != null) {
                if (w.getBlockState(pendingPlant).isOf(Blocks.WHEAT)) planted++;
                pendingPlant = null;
            }
        }

        boolean seeds = mode.plant && countSeeds(p) > 0;
        if (target != null && !isWork(w, target, seeds)) target = null;
        if (target == null && tickCounter % 4 == 0) {
            target = findTarget(mc, p, seeds);
            targetTicks = 0;
            alignTicks = 0;
        }
        if (target == null) { releaseKeys(mc); return; }

        Vec3d c = Vec3d.ofCenter(target);
        double dx = c.x - p.getX(), dz = c.z - p.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);

        if (horiz > 1.2 || Math.abs(c.y - p.getY()) > 3) {
            walkTo(mc, p, c);
            if (++targetTicks > 200) {
                blacklist.put(target, tickCounter + 600);
                target = null;
            }
            return;
        }
        releaseKeys(mc);

        boolean harvest = w.getBlockState(target).isOf(Blocks.WHEAT);
        BlockPos aimBlock = harvest ? target : target.down();
        Vec3d aim = harvest ? Vec3d.ofCenter(target) : Vec3d.ofCenter(aimBlock).add(0, 0.5, 0);

        smoothLook(p, aim);
        if (yawDev > 4 || pitchDev > 4) return;
        if (cooldown > 0) return;

        if (!harvest && !equipSeeds(mc, p)) return;
        if (cooldown > 0) return; // po podmianie slotu poczekaj

        // działamy na tym, na co faktycznie wskazuje celownik (jak prawdziwy gracz)
        BlockHitResult hit = null;
        if (mc.crosshairTarget instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK
                && bhr.getBlockPos().equals(aimBlock)) {
            hit = bhr;
        }
        if (hit == null) {
            if (++alignTicks < 10) return;
            hit = new BlockHitResult(aim, Direction.UP, aimBlock, false);
        }
        alignTicks = 0;

        if (harvest) {
            mc.interactionManager.attackBlock(target, hit.getSide());
            p.swingHand(Hand.MAIN_HAND);
            pendingBreak = target;
        } else {
            ActionResult r = mc.interactionManager.interactBlock(p, Hand.MAIN_HAND, hit);
            if (r.isAccepted()) p.swingHand(Hand.MAIN_HAND);
            pendingPlant = target;
        }
        cooldown = ACTION_DELAY + rnd.nextInt(4);
    }

    static boolean isWork(World w, BlockPos q, boolean seeds) {
        BlockState s = w.getBlockState(q);
        if (mode.harvest && s.getBlock() instanceof CropBlock cb && s.isOf(Blocks.WHEAT) && cb.isMature(s)) return true;
        return seeds && s.isAir() && w.getBlockState(q.down()).isOf(Blocks.FARMLAND);
    }

    static BlockPos findTarget(MinecraftClient mc, ClientPlayerEntity p, boolean seeds) {
        int x1 = Integer.MAX_VALUE, y1 = Integer.MAX_VALUE, z1 = Integer.MAX_VALUE;
        int x2 = Integer.MIN_VALUE, y2 = Integer.MIN_VALUE, z2 = Integer.MIN_VALUE;
        for (BlockPos q : points) {
            if (q == null) continue;
            x1 = Math.min(x1, q.getX()); y1 = Math.min(y1, q.getY()); z1 = Math.min(z1, q.getZ());
            x2 = Math.max(x2, q.getX()); y2 = Math.max(y2, q.getY()); z2 = Math.max(z2, q.getZ());
        }
        BlockPos min = new BlockPos(x1, y1, z1);
        BlockPos max = new BlockPos(x2, y2, z2);
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (BlockPos q : BlockPos.iterate(min, max)) {
            Integer ban = blacklist.get(q);
            if (ban != null && ban > tickCounter) continue;
            if (!isWork(mc.world, q, seeds)) continue;
            double dx = q.getX() + 0.5 - p.getX(), dy = q.getY() - p.getY(), dz = q.getZ() + 0.5 - p.getZ();
            double d = dx * dx + dy * dy * 4 + dz * dz;
            if (d < bd) { bd = d; best = q.toImmutable(); }
        }
        return best;
    }

    // ================= JEDZENIE =================

    static boolean handleEating(MinecraftClient mc, ClientPlayerEntity p) {
        int food = p.getHungerManager().getFoodLevel();
        if (!eating) {
            if (food > EAT_BELOW) return false;
            if (findFood(p) < 0) {
                if (!warnedFood) { warnedFood = true; msg("Brak jedzenia w ekwipunku!"); }
                return false;
            }
            eating = true;
        }
        if (food >= 20) {
            eating = false;
            mc.options.useKey.setPressed(false);
            return false;
        }
        if (!p.isUsingItem()) {
            int slot = findFood(p);
            if (slot < 0) { eating = false; mc.options.useKey.setPressed(false); return false; }
            p.getInventory().setSelectedSlot(toHotbar(mc, p, slot));
        }
        mc.options.forwardKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
        mc.options.useKey.setPressed(true);
        warnedFood = false;
        return true;
    }

    static int findFood(ClientPlayerEntity p) {
        for (int i = 0; i < 36; i++) {
            ItemStack st = p.getInventory().getStack(i);
            if (!st.isEmpty() && st.contains(DataComponentTypes.FOOD) && !BAD_FOOD.contains(st.getItem())) return i;
        }
        return -1;
    }

    // ================= SKRZYNIA =================

    static boolean isChestPart(World w, BlockPos q) {
        if (q.equals(chestPos)) return true;
        BlockState a = w.getBlockState(q);
        BlockState b = w.getBlockState(chestPos);
        if (!(a.getBlock() instanceof ChestBlock) || !(b.getBlock() instanceof ChestBlock)) return false;
        return q.getY() == chestPos.getY()
                && Math.abs(q.getX() - chestPos.getX()) + Math.abs(q.getZ() - chestPos.getZ()) == 1
                && a.get(ChestBlock.CHEST_TYPE) != ChestType.SINGLE;
    }

    static void goToChest(MinecraftClient mc, ClientPlayerEntity p) {
        Vec3d c = Vec3d.ofCenter(chestPos);
        if (p.getEyePos().squaredDistanceTo(c) > CHEST_REACH * CHEST_REACH) {
            walkTo(mc, p, c);
            if (++chestTicks > 1200) stop("Nie mogę dojść do skrzyni - zatrzymuję bota.");
            return;
        }
        releaseKeys(mc);
        smoothLook(p, c);
        if (yawDev > 4 || pitchDev > 4) return;
        if (cooldown > 0) return;

        // otwieramy jak prawdziwy gracz: patrzymy na skrzynię i klikamy w to, co wskazuje celownik
        BlockHitResult hit = null;
        if (mc.crosshairTarget instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK
                && isChestPart(mc.world, bhr.getBlockPos())) {
            hit = bhr;
        }
        if (hit == null) {
            if (++chestAlign > 40) stop("Nie mogę otworzyć skrzyni - coś ją zasłania.");
            return;
        }
        chestAlign = 0;
        mc.interactionManager.interactBlock(p, Hand.MAIN_HAND, hit);
        p.swingHand(Hand.MAIN_HAND);
        state = State.DEPOSIT;
        depositTicks = 0;
        depositIdle = 0;
        depositCooldown = 0;
        tried.clear();
    }

    static void deposit(MinecraftClient mc, ClientPlayerEntity p) {
        depositTicks++;
        if (!(p.currentScreenHandler instanceof GenericContainerScreenHandler h)) {
            if (depositTicks > 40) {
                if (++chestFails > 3) { stop("Nie udało się otworzyć skrzyni."); return; }
                state = State.TO_CHEST;
                chestTicks = 0;
                chestAlign = 0;
            }
            return;
        }
        if (depositTicks < 12) return;                 // chwila po otwarciu
        if (depositCooldown > 0) { depositCooldown--; return; }

        int containerSize = h.slots.size() - 36;       // działa dla pojedynczej i podwójnej skrzyni
        int seedsKept = 0;
        for (int s = containerSize; s < h.slots.size(); s++) {
            ItemStack st = h.getSlot(s).getStack();
            if (st.isEmpty()) continue;
            if (st.isOf(Items.WHEAT_SEEDS) && seedsKept < KEEP_SEEDS) { seedsKept += st.getCount(); continue; }
            if (st.contains(DataComponentTypes.FOOD) && !BAD_FOOD.contains(st.getItem())) continue;
            if (st.isDamageable()) continue;           // narzędzia, miecze, zbroje zostają
            if (tried.contains(s)) continue;
            tried.add(s);
            mc.interactionManager.clickSlot(h.syncId, s, 0, SlotActionType.QUICK_MOVE, p);
            depositIdle = 0;
            depositCooldown = DEPOSIT_DELAY + rnd.nextInt(5);
            return;
        }
        if (++depositIdle < 5) return;                 // poczekaj na odpowiedź serwera

        p.closeHandledScreen();
        chestFails = 0;
        if (freeSlots(p) == 0) { stop("Skrzynia jest pełna - zatrzymuję bota."); return; }
        deposits++;
        state = State.FARM;
        target = null;
        cooldown = 10;
        msg("Odłożono rzeczy, wracam do pracy.");
    }

    // ================= EKWIPUNEK =================

    static int freeSlots(ClientPlayerEntity p) {
        int n = 0;
        for (int i = 0; i < 36; i++) if (p.getInventory().getStack(i).isEmpty()) n++;
        return n;
    }

    static int countSeeds(ClientPlayerEntity p) {
        int n = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack st = p.getInventory().getStack(i);
            if (st.isOf(Items.WHEAT_SEEDS)) n += st.getCount();
        }
        return n;
    }

    static boolean equipSeeds(MinecraftClient mc, ClientPlayerEntity p) {
        if (p.getMainHandStack().isOf(Items.WHEAT_SEEDS)) return true;
        for (int i = 0; i < 36; i++) {
            if (p.getInventory().getStack(i).isOf(Items.WHEAT_SEEDS)) {
                p.getInventory().setSelectedSlot(toHotbar(mc, p, i));
                return p.getMainHandStack().isOf(Items.WHEAT_SEEDS);
            }
        }
        return false;
    }

    /** Zwraca numer slotu paska szybkiego; w razie potrzeby podmienia ze slotem 9 (indeks 8). */
    static int toHotbar(MinecraftClient mc, ClientPlayerEntity p, int invIndex) {
        if (invIndex < 9) return invIndex;
        mc.interactionManager.clickSlot(p.playerScreenHandler.syncId, invIndex, 8, SlotActionType.SWAP, p);
        cooldown = Math.max(cooldown, 5);
        return 8;
    }

    // ================= RUCH =================

    static void walkTo(MinecraftClient mc, ClientPlayerEntity p, Vec3d t) {
        smoothLook(p, t);
        // idź dopiero gdy z grubsza patrzysz w dobrą stronę
        mc.options.forwardKey.setPressed(yawDev < 40);
        boolean onFarmland = mc.world.getBlockState(p.getBlockPos().down()).isOf(Blocks.FARMLAND);
        // nie skaczemy na polu uprawnym (rozdeptywanie)
        mc.options.jumpKey.setPressed(p.horizontalCollision && p.isOnGround() && !onFarmland);
    }

    static void releaseKeys(MinecraftClient mc) {
        if (mc == null || mc.options == null) return;
        mc.options.forwardKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
        mc.options.useKey.setPressed(false);
    }

    /** Płynny obrót w stronę punktu (limit stopni na tick). Odchyłki zapisuje w yawDev / pitchDev. */
    static void smoothLook(ClientPlayerEntity p, Vec3d t) {
        Vec3d eye = p.getEyePos();
        double dx = t.x - eye.x, dy = t.y - eye.y, dz = t.z - eye.z;
        double h = Math.sqrt(dx * dx + dz * dz);
        float ty = (float) (MathHelper.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float tp = (float) -(MathHelper.atan2(dy, h) * 180.0 / Math.PI);
        float dYaw = MathHelper.wrapDegrees(ty - p.getYaw());
        float dPitch = tp - p.getPitch();
        p.setYaw(p.getYaw() + MathHelper.clamp(dYaw, -ROT_YAW, ROT_YAW));
        p.setPitch(MathHelper.clamp(p.getPitch() + MathHelper.clamp(dPitch, -ROT_PITCH, ROT_PITCH), -90f, 90f));
        yawDev = Math.abs(MathHelper.wrapDegrees(ty - p.getYaw()));
        pitchDev = Math.abs(tp - p.getPitch());
    }
}
