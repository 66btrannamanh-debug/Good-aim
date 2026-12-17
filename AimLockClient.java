package com.example.aimlock;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

public class AimLockClient implements ClientModInitializer {
	private static KeyMapping pickKey, toggleKey, respUp, respDown, speedUp, speedDown;

	private static boolean enabled = true;
	private static int targetId = -1;
	private static boolean playerLocked = false;

	private static final double RANGE = 8.0;
	private static float RESPONSE = 14.0f;
	private static float MAX_SPEED = 540f; // do/giay
	private static long lastNanos = System.nanoTime();

	@Override
	public void onInitializeClient() {
		loadConfig();

		KeyMapping.Category cat = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("aimlock", "main"));
		pickKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
			"key.aimlock.pick", InputConstants.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, cat));
		toggleKey = KeyBindingHelper.registerKeyBinding(
			new KeyMapping("key.aimlock.power", GLFW.GLFW_KEY_O, cat));
		respUp = KeyBindingHelper.registerKeyBinding(
			new KeyMapping("key.aimlock.resp_up", GLFW.GLFW_KEY_UP, cat));
		respDown = KeyBindingHelper.registerKeyBinding(
			new KeyMapping("key.aimlock.resp_down", GLFW.GLFW_KEY_DOWN, cat));
		speedUp = KeyBindingHelper.registerKeyBinding(
			new KeyMapping("key.aimlock.speed_up", GLFW.GLFW_KEY_RIGHT, cat));
		speedDown = KeyBindingHelper.registerKeyBinding(
			new KeyMapping("key.aimlock.speed_down", GLFW.GLFW_KEY_LEFT, cat));

		HudRenderCallback.EVENT.register((graphics, tickCounter) -> {
			long now = System.nanoTime();
			float dt = Math.min((now - lastNanos) / 1_000_000_000f, 0.05f);
			lastNanos = now;
			Minecraft mc = Minecraft.getInstance();
			if (enabled && targetId != -1 && mc.player != null && mc.level != null) aim(mc, dt);
		});

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			if (client.player == null || client.level == null) return;

			while (toggleKey.consumeClick()) {
				enabled = !enabled;
				if (!enabled) { targetId = -1; playerLocked = false; }
				msg(client, "AimLock: " + (enabled ? "BAT" : "TAT"));
			}
			if (!enabled) {
				while (pickKey.consumeClick()) {}
				while (respUp.consumeClick()) {}
				while (respDown.consumeClick()) {}
				while (speedUp.consumeClick()) {}
				while (speedDown.consumeClick()) {}
				return;
			}

			boolean changed = false;
			while (respUp.consumeClick()) { RESPONSE = Math.min(RESPONSE + 1f, 40f); changed = true; }
			while (respDown.consumeClick()) { RESPONSE = Math.max(RESPONSE - 1f, 1f); changed = true; }
			while (speedUp.consumeClick()) { MAX_SPEED = Math.min(MAX_SPEED + 10f, 1440f); changed = true; }
			while (speedDown.consumeClick()) { MAX_SPEED = Math.max(MAX_SPEED - 10f, 10f); changed = true; }
			if (changed) {
				saveConfig();
				msg(client, "Response: " + RESPONSE + " | Speed: " + (int) MAX_SPEED);
			}

			while (pickKey.consumeClick()) {
				Entity t = pickPlayerNearCrosshair(client, 6.0);
				if (t != null) { lock(t); playerLocked = true; }
				else if (playerLocked) clear();
			}
			if (!playerLocked) autoLockMob(client);
		});
	}

	private static boolean isValidTarget(Minecraft mc, Entity e) {
		if (e == mc.player || !(e instanceof LivingEntity le) || !le.isAlive()) return false;
		if (e instanceof AbstractClientPlayer p) return !p.isSpectator();
		return e instanceof Enemy;
	}

	private static boolean canSee(Minecraft mc, Entity target) {
		Vec3 from = mc.player.getEyePosition();
		Vec3 to = target.position().add(0, target.getBbHeight() * 0.85, 0);
		HitResult hit = mc.level.clip(new ClipContext(
			from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mc.player));
		return hit.getType() == HitResult.Type.MISS;
	}

	private static Entity pickPlayerNearCrosshair(Minecraft mc, double maxAngle) {
		Vec3 look = mc.player.getViewVector(1.0f).normalize();
		Vec3 eye = mc.player.getEyePosition();
		Entity best = null;
		double bestAngle = maxAngle;
		for (Entity e : mc.level.entitiesForRendering()) {
			if (!(e instanceof AbstractClientPlayer)) continue;
			if (!isValidTarget(mc, e)) continue;
			if (mc.player.distanceToSqr(e) > RANGE * RANGE) continue;
			if (!canSee(mc, e)) continue;
			Vec3 dir = e.position().add(0, e.getBbHeight() * 0.5, 0).subtract(eye).normalize();
			double angle = Math.toDegrees(Math.acos(Mth.clamp(look.dot(dir), -1.0, 1.0)));
			if (angle < bestAngle) { bestAngle = angle; best = e; }
		}
		return best;
	}

	private static void autoLockMob(Minecraft mc) {
		if (targetId != -1) return;
		Entity best = null;
		double bestDist = RANGE * RANGE;
		for (Entity e : mc.level.entitiesForRendering()) {
			if (!(e instanceof Enemy) || !isValidTarget(mc, e)) continue;
			double d = mc.player.distanceToSqr(e);
			if (d > bestDist || !canSee(mc, e)) continue;
			bestDist = d;
			best = e;
		}
		if (best != null) targetId = best.getId();
	}

	private static void aim(Minecraft mc, float dt) {
		if (mc.screen != null) return;
		Entity target = mc.level.getEntity(targetId);
		if (target == null || !target.isAlive()
			|| mc.player.distanceToSqr(target) > RANGE * RANGE) {
			if (playerLocked) clear();
			else targetId = -1;
			return;
		}
		if (!canSee(mc, target)) return;

		Vec3 from = mc.player.getEyePosition();
		Vec3 to = target.position().add(0, target.getBbHeight() * 0.85, 0);
		double dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;

		float yawGoal = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
		float pitchGoal = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));

		float k = 1f - (float) Math.exp(-RESPONSE * dt);
		float maxStep = MAX_SPEED * dt;

		float dYaw = Mth.wrapDegrees(yawGoal - mc.player.getYRot()) * k;
		float dPitch = (pitchGoal - mc.player.getXRot()) * k;

		mc.player.setYRot(mc.player.getYRot() + Mth.clamp(dYaw, -maxStep, maxStep));
		mc.player.setXRot(Mth.clamp(
			mc.player.getXRot() + Mth.clamp(dPitch, -maxStep, maxStep), -90f, 90f));
	}

	private static void lock(Entity e) {
		targetId = e.getId();
	}

	private static void clear() {
		targetId = -1;
		playerLocked = false;
	}

	private static void msg(Minecraft mc, String s) {
		if (mc.player != null) mc.player.displayClientMessage(Component.literal(s), true);
	}

	private static Path configPath() {
		return FabricLoader.getInstance().getConfigDir().resolve("aimlock.properties");
	}

	private static void loadConfig() {
		Path path = configPath();
		Properties p = new Properties();
		try {
			if (!Files.exists(path)) { saveConfig(); return; }
			try (var in = Files.newInputStream(path)) { p.load(in); }
			RESPONSE = Float.parseFloat(p.getProperty("response", "14.0"));
			MAX_SPEED = Float.parseFloat(p.getProperty("maxSpeed", "540"));
		} catch (Exception ignored) {}
	}

	private static void saveConfig() {
		Properties p = new Properties();
		p.setProperty("response", String.valueOf(RESPONSE));
		p.setProperty("maxSpeed", String.valueOf(MAX_SPEED));
		try (var out = Files.newOutputStream(configPath())) {
			p.store(out, "AimLock");
		} catch (Exception ignored) {}
	}
}
