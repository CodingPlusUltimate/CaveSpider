package com.logandyo.cavespiderkiller.handler;

import com.logandyo.cavespiderkiller.client.ClientSetup;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.monster.CaveSpider;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Comparator;
import java.util.List;
import java.util.Random;

@OnlyIn(Dist.CLIENT)
@Mod.EventBusSubscriber(modid = "litematica", bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public class ClientTickHandler {

    // ── Estado general ────────────────────────────────────────────────────────
    private static boolean modEnabled = false;
    private static final int ATTACK_COOLDOWN_TICKS = 13;
    private static int attackTimer = 0;
    private static final double SEARCH_RADIUS = 5.0;
    private static final double ATTACK_REACH = 3.0;
    private static CaveSpider currentTarget = null;
    private static boolean keyWasDown = false;

    // ── Agacharse naturalmente ────────────────────────────────────────────────
    private static final Random random = new Random();
    private static int sneakTimer = 0;
    private static int sneakDuration = 0;
    private static boolean isSneaking = false;
    private static final int SNEAK_INTERVAL_MIN = 15;
    private static final int SNEAK_INTERVAL_MAX = 35;
    private static final int SNEAK_DURATION_MIN = 15;
    private static final int SNEAK_DURATION_MAX = 35;

    // ── Control de estado del mundo ───────────────────────────────────────────
    private static volatile boolean worldReady = false;

    // ── Aim suave ─────────────────────────────────────────────────────────────
    private static float aimNoiseYaw = 0f;
    private static float aimNoisePitch = 0f;
    private static int aimNoiseTimer = 0;
    private static float aimNoiseTargetYaw = 0f;
    private static float aimNoiseTargetPitch = 0f;

    // ── Modo venta ────────────────────────────────────────────────────────────
    private enum SellState {
        IDLE,
        OPENING_CHAT,
        TYPING_COMMAND,
        SENDING_COMMAND,
        WAITING_SHOP_MAIN,
        CLICKING_MOB_DROP,
        WAITING_SHOP_MOB_DROP,
        SELLING_STRING,
        SELLING_SPIDER_EYE,
        CLOSING_SHOP,
        RESUMING
    }

    private static SellState sellState = SellState.IDLE;
    private static int sellDelayTimer = 0;
    private static int sellRetryCount = 0;
    private static final int SELL_MAX_RETRIES = 60;
    private static boolean isSelling = false;
    private static final String SHOP_COMMAND = "/shop";
    private static int commandCharIndex = 0;

    // ── Eventos de conexión ───────────────────────────────────────────────────

    @SubscribeEvent
    public static void onPlayerLogIn(ClientPlayerNetworkEvent.LoggingIn event) {
        worldReady = true;
        modEnabled = false;
        currentTarget = null;
        attackTimer = 0;
        sneakTimer = 0;
        resetSellState();
    }

    @SubscribeEvent
    public static void onPlayerLogOut(ClientPlayerNetworkEvent.LoggingOut event) {
        worldReady = false;
        modEnabled = false;
        currentTarget = null;
        resetSellState();
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (!worldReady) return;

        Minecraft mc = Minecraft.getInstance();

        if (mc == null) return;
        if (mc.level == null) { worldReady = false; return; }
        if (mc.player == null) { worldReady = false; return; }
        if (mc.gameMode == null) return;
        if (!mc.player.isAlive()) return;

        LocalPlayer player = mc.player;

        // Toggle ON/OFF — solo si no estamos vendiendo
        if (!isSelling) {
            if (mc.screen != null) return;

            boolean keyDown = ClientSetup.TOGGLE_KEY.isDown();
            if (keyDown && !keyWasDown) {
                modEnabled = !modEnabled;
                currentTarget = null;
                attackTimer = 0;
                sneakTimer = randomSneakInterval();
                if (!modEnabled) {
                    stopMovement();
                    stopSneak();
                }
                player.displayClientMessage(
                        Component.literal(modEnabled
                                ? "§a[AutoKill] §fActivado"
                                : "§c[AutoKill] §fDesactivado"),
                        true
                );
            }
            keyWasDown = keyDown;
        }
        keyWasDown = ClientSetup.TOGGLE_KEY.isDown();

        if (!modEnabled) return;

        // ── Modo venta activo ─────────────────────────────────────────────────
        if (isSelling) {
            tickSellMode(mc, player);
            return;
        }

        // ── Pantalla abierta (no es venta) — pausar farmeo ────────────────────
        if (mc.screen != null) return;

        // ── Chequeo de inventario lleno → entrar en modo venta ───────────────
        if (isInventoryFull(player)) {
            enterSellMode(player);
            return;
        }

        // ── Buscar arañas ─────────────────────────────────────────────────────
        List<CaveSpider> spidersInRange = mc.level.getEntitiesOfClass(
                CaveSpider.class,
                player.getBoundingBox().inflate(SEARCH_RADIUS),
                spider -> spider.isAlive() && spider.onGround() && spider.getY() <= player.getY() + 1.0
        );

        if (spidersInRange.isEmpty()) {
            currentTarget = null;
            stopMovement();
            tickSneak(false);
            return;
        }

        currentTarget = spidersInRange.stream()
                .min(Comparator.comparingDouble(s -> s.distanceTo(player)))
                .orElse(null);

        if (currentTarget == null) return;

        aimAtTarget(player, currentTarget);
        moveTowardTarget(player, currentTarget);
        tickSneak(true);

        attackTimer++;
        if (attackTimer >= ATTACK_COOLDOWN_TICKS) {
            attackTimer = 0;
            CaveSpider toAttack = spidersInRange.stream()
                    .filter(s -> s.distanceTo(player) <= ATTACK_REACH)
                    .min(Comparator.comparingDouble(s -> s.distanceTo(player)))
                    .orElse(null);

            if (toAttack != null) {
                MultiPlayerGameMode gameMode = mc.gameMode;
                if (gameMode != null) {
                    gameMode.attack(player, toAttack);
                    player.swing(player.getUsedItemHand());
                }
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // MODO VENTA
    // ─────────────────────────────────────────────────────────────────────────

    private static void enterSellMode(LocalPlayer player) {
        isSelling = true;
        sellState = SellState.OPENING_CHAT;
        sellDelayTimer = 0;
        sellRetryCount = 0;
        stopMovement();
        stopSneak();
        currentTarget = null;

        // Sonido de aviso (el mismo de anvil que ya usaba el mod)
        player.level().playLocalSound(
                player.getX(), player.getY(), player.getZ(),
                SoundEvents.ANVIL_LAND,
                SoundSource.PLAYERS,
                1.0f, 1.0f, false
        );
        player.displayClientMessage(
                Component.literal("§e[AutoKill] §fInventario lleno - §6Vendiendo objetos..."),
                true
        );
    }

    private static void tickSellMode(Minecraft mc, LocalPlayer player) {
        // Tick down del delay entre pasos
        if (sellDelayTimer > 0) {
            sellDelayTimer--;
            return;
        }

        switch (sellState) {

            // ── 1a. Abrir el chat ─────────────────────────────────────────────
            case OPENING_CHAT: {
                mc.setScreen(new net.minecraft.client.gui.screens.ChatScreen(""));
                commandCharIndex = 0;
                // Delay humano antes de empezar a escribir: 3-6 ticks
                sellDelayTimer = 3 + random.nextInt(4);
                sellState = SellState.TYPING_COMMAND;
                break;
            }

            // ── 1b. Escribir /shop carácter a carácter ────────────────────────
            case TYPING_COMMAND: {
                if (!(mc.screen instanceof net.minecraft.client.gui.screens.ChatScreen chatScreen)) {
                    // Chat se cerró inesperadamente, reintentar
                    sellState = SellState.OPENING_CHAT;
                    sellDelayTimer = 2;
                    break;
                }
                if (commandCharIndex < SHOP_COMMAND.length()) {
                    String currentText = SHOP_COMMAND.substring(0, commandCharIndex + 1);
                    try {
                        java.lang.reflect.Field inputField =
                                net.minecraft.client.gui.screens.ChatScreen.class.getDeclaredField("input");
                        inputField.setAccessible(true);
                        net.minecraft.client.gui.components.EditBox editBox =
                                (net.minecraft.client.gui.components.EditBox) inputField.get(chatScreen);
                        editBox.setValue(currentText);
                    } catch (Exception ignored) {}
                    commandCharIndex++;
                    // Delay humano entre caracteres: 2-4 ticks (~0.1-0.2s)
                    sellDelayTimer = 2 + random.nextInt(3);
                } else {
                    // Terminó de escribir, pausa humana antes de dar Enter
                    sellDelayTimer = 5 + random.nextInt(10);
                    sellState = SellState.SENDING_COMMAND;
                }
                break;
            }

            // ── 1c. Presionar Enter para enviar ──────────────────────────────
            case SENDING_COMMAND: {
                if (mc.screen instanceof net.minecraft.client.gui.screens.ChatScreen) {
                    if (mc.getConnection() != null) {
                        // Enviar sin la '/' ya que sendCommand no la requiere
                        mc.getConnection().sendCommand(SHOP_COMMAND.substring(1));
                    }
                    mc.setScreen(null);
                }
                sellState = SellState.WAITING_SHOP_MAIN;
                sellRetryCount = 0;
                // Delay: 20-35 ticks para que el servidor responda y abra el GUI
                sellDelayTimer = 20 + random.nextInt(16);
                break;
            }

            // ── 2. Esperar que abra "Selecciona una categoría..." ─────────────
            case WAITING_SHOP_MAIN: {
                if (isScreenOpen(mc, "Selecciona")) {
                    sellRetryCount = 0;
                    sellDelayTimer = 8 + random.nextInt(9);
                    sellState = SellState.CLICKING_MOB_DROP;
                } else {
                    sellRetryCount++;
                    if (sellRetryCount >= SELL_MAX_RETRIES) {
                        abortSell(player, "§c[AutoKill] No se pudo abrir /shop. Reintentando farmeo...");
                    } else {
                        sellDelayTimer = 3;
                    }
                }
                break;
            }

            // ── 3. Click en slot 26 (Tienda de DROP DE MOBS) ─────────────────
            case CLICKING_MOB_DROP: {
                if (!(mc.screen instanceof AbstractContainerScreen<?> screen)) {
                    player.displayClientMessage(
                        Component.literal("§c[Sell Debug] CLICKING_MOB_DROP: screen es null o no es container"),
                        true
                    );
                    abortSell(player, "§c[AutoKill] GUI cerrada inesperadamente. Reintentando farmeo...");
                    break;
                }

                player.displayClientMessage(
                    Component.literal("§a[Sell Debug] CLICKING_MOB_DROP | slots: " + screen.getMenu().slots.size() + " | title: " + screen.getTitle().getString()),
                    true
                );

                int slot = 25;
                if (screen.getMenu().slots.size() <= slot) {
                    abortSell(player, "§c[AutoKill] Slot 26 fuera de rango. Reintentando farmeo...");
                    break;
                }

                clickSlot(mc, player, screen, slot, 0, ClickType.PICKUP);
                sellState = SellState.WAITING_SHOP_MOB_DROP;
                sellRetryCount = 0;
                sellDelayTimer = 20 + random.nextInt(16);
                break;
            }

            // ── 4. Esperar que abra "Tienda de DROP DE MOBS" ─────────────────
            case WAITING_SHOP_MOB_DROP: {
                // Debug: mostrar qué screen hay después del click
                String screenTitle = (mc.screen != null) ? mc.screen.getTitle().getString() : "null";
                player.displayClientMessage(
                    Component.literal("§b[Sell Debug] MOB_DROP | retry: " + sellRetryCount + " | screen: " + screenTitle),
                    true
                );
                if (isScreenOpen(mc, "Tienda de DROP DE MOBS")) {
                    sellRetryCount = 0;
                    sellDelayTimer = 8 + random.nextInt(9);
                    sellState = SellState.SELLING_STRING;
                } else {
                    sellRetryCount++;
                    if (sellRetryCount >= SELL_MAX_RETRIES) {
                        abortSell(player, "§c[AutoKill] No se abrió la tienda de mobs. Reintentando farmeo...");
                    } else {
                        sellDelayTimer = 3;
                    }
                }
                break;
            }

            // ── 5. Shift + Click derecho en HILO ─────────────────────────────
            case SELLING_STRING: {
                if (!(mc.screen instanceof AbstractContainerScreen<?> screen)) {
                    abortSell(player, "§c[AutoKill] GUI cerrada inesperadamente. Reintentando farmeo...");
                    break;
                }

                int slot = findSlotByItem(screen, Items.STRING);
                if (slot != -1) {
                    // button=1 (click derecho) + QUICK_MOVE = shift+click derecho
                    clickSlot(mc, player, screen, slot, 1, ClickType.QUICK_MOVE);
                }
                // Continuar aunque no haya hilo (puede que el inventario esté vacío de ese item)
                sellState = SellState.SELLING_SPIDER_EYE;
                // Delay humano entre ventas: 15-25 ticks
                sellDelayTimer = 15 + random.nextInt(11);
                break;
            }

            // ── 6. Shift + Click derecho en OJO DE ARAÑA ─────────────────────
            case SELLING_SPIDER_EYE: {
                if (!(mc.screen instanceof AbstractContainerScreen<?> screen)) {
                    abortSell(player, "§c[AutoKill] GUI cerrada inesperadamente. Reintentando farmeo...");
                    break;
                }

                int slot = findSlotByItem(screen, Items.SPIDER_EYE);
                if (slot != -1) {
                    clickSlot(mc, player, screen, slot, 1, ClickType.QUICK_MOVE);
                }
                sellState = SellState.CLOSING_SHOP;
                // Delay humano antes de cerrar: 15-25 ticks
                sellDelayTimer = 15 + random.nextInt(11);
                break;
            }

            // ── 7. Cerrar inventario ──────────────────────────────────────────
            case CLOSING_SHOP: {
                player.closeContainer();
                if (mc.screen != null) {
                    mc.setScreen(null);
                }
                sellState = SellState.RESUMING;
                // Pequeño delay antes del mensaje: 10-15 ticks
                sellDelayTimer = 10 + random.nextInt(6);
                break;
            }

            // ── 8. Mensaje final y vuelta al farmeo ───────────────────────────
            case RESUMING: {
                player.displayClientMessage(
                        Component.literal("§a[AutoKill] §fInventario vendido - §2retomando farmeo..."),
                        true
                );
                resetSellState();
                // Reiniciar timer de sneak para no empezar inmediatamente
                sneakTimer = randomSneakInterval();
                attackTimer = 0;
                break;
            }

            default:
                resetSellState();
                break;
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // HELPERS DEL MODO VENTA
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Comprueba si la pantalla actual es un AbstractContainerScreen cuyo título
     * (sin códigos §) coincide exactamente con el nombre esperado.
     */
    private static boolean isScreenOpen(Minecraft mc, String exactTitle) {
        if (!(mc.screen instanceof AbstractContainerScreen<?> screen)) return false;
        String raw = screen.getTitle().getString();
        String clean = raw.replaceAll("§[0-9a-fk-orA-FK-OR]", "").trim();
        return clean.contains(exactTitle);
    }

    /**
     * Busca en los slots del cofre (excluyendo los 36 del inventario del jugador)
     * un slot cuyo display name limpio sea exactamente igual a targetName.
     * Devuelve el índice del slot o -1 si no se encuentra.
     */
    private static int findSlotByExactName(AbstractContainerScreen<?> screen, String targetName) {
        var menu = screen.getMenu();
        int chestSize = menu.slots.size() - 36;
        for (int i = 0; i < chestSize; i++) {
            var stack = menu.slots.get(i).getItem();
            if (stack.isEmpty()) continue;
            String raw = stack.getHoverName().getString();
            String clean = raw.replaceAll("§[0-9a-fk-orA-FK-OR]", "").trim();
            if (clean.equals(targetName)) return i;
        }
        return -1;
    }

    /**
     * Busca en los slots del cofre (excluyendo inventario del jugador)
     * un slot cuyo item sea del tipo indicado.
     * Devuelve el índice del slot o -1 si no se encuentra.
     */
    private static int findSlotByItem(AbstractContainerScreen<?> screen, net.minecraft.world.item.Item targetItem) {
        var menu = screen.getMenu();
        int chestSize = menu.slots.size() - 36;
        for (int i = 0; i < chestSize; i++) {
            var stack = menu.slots.get(i).getItem();
            if (stack.isEmpty()) continue;
            if (stack.getItem() == targetItem) return i;
        }
        return -1;
    }

    /**
     * Ejecuta un click en un slot del container activo.
     */
    private static void clickSlot(Minecraft mc, LocalPlayer player,
                                   AbstractContainerScreen<?> screen,
                                   int slot, int button, ClickType clickType) {
        var menu = screen.getMenu();
        mc.gameMode.handleInventoryMouseClick(
                menu.containerId,
                slot,
                button,
                clickType,
                player
        );
    }

    /**
     * Aborta el modo venta, muestra un mensaje y reanuda el farmeo.
     */
    private static void abortSell(LocalPlayer player, String message) {
        player.displayClientMessage(Component.literal(message), true);
        // Intentar cerrar cualquier GUI abierta
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null) {
            player.closeContainer();
            mc.setScreen(null);
        }
        resetSellState();
    }

    /**
     * Resetea todas las variables del modo venta y libera el flag isSelling.
     */
    private static void resetSellState() {
        isSelling = false;
        sellState = SellState.IDLE;
        sellDelayTimer = 0;
        sellRetryCount = 0;
        commandCharIndex = 0;
    }

    // ─────────────────────────────────────────────────────────────────────────
    // LÓGICA DE FARMEO (sin cambios)
    // ─────────────────────────────────────────────────────────────────────────

    private static void aimAtTarget(LocalPlayer player, CaveSpider target) {
        Vec3 eyes = player.getEyePosition();
        Vec3 targetCenter = target.getBoundingBox().getCenter();

        double dx = targetCenter.x - eyes.x;
        double dy = targetCenter.y - eyes.y;
        double dz = targetCenter.z - eyes.z;
        double hDist = Math.sqrt(dx * dx + dz * dz);

        float targetYaw   = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float targetPitch = (float) -Math.toDegrees(Math.atan2(dy, hDist));

        aimNoiseTimer--;
        if (aimNoiseTimer <= 0) {
            aimNoiseTimer = 10 + random.nextInt(10);
            aimNoiseTargetYaw   = (random.nextFloat() - 0.5f) * 3f;
            aimNoiseTargetPitch = (random.nextFloat() - 0.5f) * 2f;
        }
        aimNoiseYaw   += (aimNoiseTargetYaw   - aimNoiseYaw)   * 0.07f;
        aimNoisePitch += (aimNoiseTargetPitch - aimNoisePitch) * 0.07f;

        targetYaw   += aimNoiseYaw;
        targetPitch += aimNoisePitch;

        float currentYaw   = player.getYRot();
        float currentPitch = player.getXRot();

        float yawDiff = targetYaw - currentYaw;
        while (yawDiff >  180) yawDiff -= 360;
        while (yawDiff < -180) yawDiff += 360;

        float newYaw   = currentYaw   + yawDiff                      * 0.15f;
        float newPitch = currentPitch + (targetPitch - currentPitch)  * 0.15f;
        newPitch = Math.max(-90f, Math.min(90f, newPitch));

        player.setYRot(newYaw);
        player.setXRot(newPitch);
        player.yHeadRot = newYaw;
    }

    private static void moveTowardTarget(LocalPlayer player, CaveSpider target) {
        Vec3 playerPos = player.position();
        Vec3 targetPos = target.position();
        double dx = targetPos.x - playerPos.x;
        double dz = targetPos.z - playerPos.z;
        double dist = Math.sqrt(dx * dx + dz * dz);

        if (dist < 0.6) {
            stopMovement();
            return;
        }

        float targetYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float playerYaw = player.getYRot();
        float angleDiff = targetYaw - playerYaw;
        while (angleDiff >  180) angleDiff -= 360;
        while (angleDiff < -180) angleDiff += 360;
        player.setYRot(playerYaw + angleDiff * 0.15f);

        Minecraft mc = Minecraft.getInstance();
        mc.options.keyUp.setDown(true);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
    }

    private static void tickSneak(boolean isMoving) {
        if (!isMoving) { stopSneak(); return; }
        sneakTimer--;
        if (!isSneaking) {
            if (sneakTimer <= 0) {
                isSneaking = true;
                sneakDuration = SNEAK_DURATION_MIN + random.nextInt(SNEAK_DURATION_MAX - SNEAK_DURATION_MIN);
                Minecraft.getInstance().options.keyShift.setDown(true);
            }
        } else {
            sneakDuration--;
            if (sneakDuration <= 0) {
                isSneaking = false;
                sneakTimer = randomSneakInterval();
                Minecraft.getInstance().options.keyShift.setDown(false);
            }
        }
    }

    private static void stopSneak() {
        isSneaking = false;
        sneakTimer = randomSneakInterval();
        Minecraft.getInstance().options.keyShift.setDown(false);
    }

    private static int randomSneakInterval() {
        return SNEAK_INTERVAL_MIN + random.nextInt(SNEAK_INTERVAL_MAX - SNEAK_INTERVAL_MIN);
    }

    private static boolean isInventoryFull(LocalPlayer player) {
        var inventory = player.getInventory();
        for (int i = 0; i < 36; i++) {
            if (inventory.getItem(i).isEmpty()) return false;
        }
        return true;
    }

    private static void stopMovement() {
        Minecraft mc = Minecraft.getInstance();
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
    }
}
