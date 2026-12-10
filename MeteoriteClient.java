package dev.meteorite.client;

import java.util.Random;

import dev.meteorite.MeteorPayload;
import dev.meteorite.MeteorTimeline;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.Particle;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Клиентская часть: «звезда» и вспышки в небе (частицы, не GUI), тряска камеры и белая пелена.
 * Всё, что зависит от внутренностей Minecraft 26.3, собрано здесь и помечено API-RISK.
 */
public class MeteoriteClient implements ClientModInitializer {
	private static final Random RND = new Random();
	/** Расстояние от камеры, на котором рисуется небесное тело. */
	private static final double SKY_R = 70.0;

	private static final int SHAKE_TOTAL = 140;
	private static final int WHITE_TOTAL = 170;

	private static boolean active;
	private static long elapsed;
	private static Vec3 impact = Vec3.ZERO;
	private static float azimuth;
	private static int sinceSync;

	private static int entryFlash;
	private static int impactFlash;
	private static int shake;
	private static int white;
	private static float jitterYaw, jitterPitch;

	@Override
	public void onInitializeClient() {
		ClientPlayNetworking.registerGlobalReceiver(MeteorPayload.TYPE, (payload, context) -> {
			switch (payload.kind()) {
				case MeteorPayload.SYNC -> apply(payload);
				case MeteorPayload.ENTRY -> {
					apply(payload);
					entryFlash = 40;
				}
				case MeteorPayload.IMPACT -> {
					apply(payload);
					active = false;
					impactFlash = 24;
					shake = SHAKE_TOTAL;
					white = WHITE_TOTAL;
				}
				default -> active = false;
			}
		});

		ClientTickEvents.END_CLIENT_TICK.register(MeteoriteClient::onTick);

		// Белая пелена «белеет в глазах». API-RISK: в 26.x графика называется GuiGraphicsExtractor.
		HudElementRegistry.attachElementBefore(VanillaHudElements.CHAT,
				Identifier.fromNamespaceAndPath("meteorite", "whiteout"),
				(graphics, deltaTracker) -> {
					if (white <= 0) {
						return;
					}
					int t = WHITE_TOTAL - white;
					double a;
					if (t < 4) {
						a = t / 4.0;
					} else if (t < 40) {
						a = 1.0;
					} else {
						double k = (t - 40) / (double) (WHITE_TOTAL - 40);
						a = 1.0 - k * k * (3 - 2 * k);
					}
					int alpha = Mth.clamp((int) (a * 255), 0, 255);
					Minecraft mc = Minecraft.getInstance();
					int w = mc.getWindow().getGuiScaledWidth();
					int h = mc.getWindow().getGuiScaledHeight();
					graphics.fill(0, 0, w, h, (alpha << 24) | 0xFFFFFF);
				});
	}

	private static void apply(MeteorPayload p) {
		active = true;
		elapsed = p.elapsed();
		impact = new Vec3(p.x(), p.y(), p.z());
		azimuth = p.azimuth();
		sinceSync = 0;
	}

	private static void onTick(Minecraft mc) {
		if (mc.level == null || mc.player == null) {
			active = false;
			return;
		}
		if (mc.isPaused()) {
			return;
		}
		if (white > 0) {
			white--;
		}
		shakeTick(mc);
		if (mc.level.dimension() != Level.OVERWORLD) {
			return;
		}
		flashTick(mc);
		if (!active) {
			return;
		}
		elapsed++;
		if (++sinceSync > 200) {
			active = false;
			return;
		}
		skyTick(mc);
	}

	// ------------------------------------------------------------ тряска камеры

	private static void shakeTick(Minecraft mc) {
		float ny = 0f, np = 0f;
		if (shake > 0) {
			float amp = 2.2f * (shake / (float) SHAKE_TOTAL);
			ny = (RND.nextFloat() - 0.5f) * 2f * amp;
			np = (RND.nextFloat() - 0.5f) * 2f * amp * 0.7f;
			shake--;
		}
		if (ny != 0f || np != 0f || jitterYaw != 0f || jitterPitch != 0f) {
			mc.player.setYRot(mc.player.getYRot() - jitterYaw + ny);
			mc.player.setXRot(Mth.clamp(mc.player.getXRot() - jitterPitch + np, -90f, 90f));
			jitterYaw = ny;
			jitterPitch = np;
		}
	}

	// ------------------------------------------------------------ вспышки

	private static void flashTick(Minecraft mc) {
		Vec3 eye = mc.player.getEyePosition();
		if (entryFlash > 0) {
			entryFlash--;
			Vec3 p = impact.add(MeteorTimeline.direction(azimuth).scale(MeteorTimeline.distance(elapsed)));
			Vec3 n = p.subtract(eye);
			if (n.lengthSqr() > 1) {
				Vec3 c = eye.add(n.normalize().scale(SKY_R));
				for (int i = 0; i < 3; i++) {
					spawn(mc, ParticleTypes.END_ROD, c, Vec3.ZERO, 90f + RND.nextFloat() * 60f, 12, 1f, 0.95f, 0.85f);
				}
			}
		}
		if (impactFlash > 0) {
			impactFlash--;
			Vec3 n = impact.subtract(eye);
			double len = n.length();
			if (len > 8) {
				Vec3 c = eye.add(n.scale(1.0 / len).scale(Math.min(SKY_R, len)));
				for (int i = 0; i < 4; i++) {
					spawn(mc, ParticleTypes.END_ROD, c, Vec3.ZERO, 120f + RND.nextFloat() * 80f, 16, 1f, 1f, 1f);
				}
			}
		}
	}

	// ------------------------------------------------------------ звезда, сближение, падение

	private static void skyTick(Minecraft mc) {
		Vec3 eye = mc.player.getEyePosition();
		Vec3 dir = MeteorTimeline.direction(azimuth);
		double d = MeteorTimeline.distance(elapsed);
		Vec3 p = impact.add(dir.scale(d));

		if (d < 300) {
			worldTrail(mc, p, dir);
		}
		if (d <= MeteorTimeline.SKY_UNTIL) {
			return;
		}

		Vec3 v = p.subtract(eye);
		double len = v.length();
		if (len < 1) {
			return;
		}
		Vec3 n = v.scale(1.0 / len);
		Vec3 c = eye.add(n.scale(SKY_R));

		// Угловой размер: от точки-звезды (~0.35°) до физического размера камня.
		double angDeg = Math.max(0.35 * Math.sqrt(MeteorTimeline.STAR_DIST / d),
				Math.toDegrees(Math.atan(MeteorTimeline.METEOR_RADIUS / len)));
		angDeg = Math.min(angDeg, 20.0);
		double rad = SKY_R * Math.tan(Math.toRadians(angDeg));

		boolean falling = elapsed >= MeteorTimeline.ENTRY_TICK;
		float cr = 1f, cg = falling ? 0.8f : 0.55f, cb = falling ? 0.45f : 0.1f;

		Vec3 up = Math.abs(n.y) > 0.95 ? new Vec3(1, 0, 0) : new Vec3(0, 1, 0);
		Vec3 a = n.cross(up).normalize();
		Vec3 b = n.cross(a);
		float scale = (float) Mth.clamp(3.0 + rad * 1.5, 3.0, 14.0);
		double quad = 0.15 * scale;
		int count = (int) Mth.clamp(Math.PI * rad * rad / (quad * quad) * 1.3, 1, 80);
		for (int i = 0; i < count; i++) {
			double r = rad * Math.sqrt(RND.nextDouble());
			double th = RND.nextDouble() * Math.PI * 2;
			Vec3 pos = c.add(a.scale(r * Math.cos(th))).add(b.scale(r * Math.sin(th)));
			spawn(mc, ParticleTypes.FLAME, pos, Vec3.ZERO, scale, 2, cr, cg, cb);
		}

		// Огненный хвост в небе (только при падении)
		if (falling) {
			for (int k = 1; k <= 10; k++) {
				double dd = d + k * Math.max(12.0, d * 0.04);
				Vec3 pk = impact.add(dir.scale(dd)).subtract(eye);
				if (pk.lengthSqr() < 1) {
					continue;
				}
				Vec3 ck = eye.add(pk.normalize().scale(SKY_R * 0.98));
				float sk = Math.max(1.5f, scale * (1f - k / 12f));
				spawn(mc, ParticleTypes.FLAME, ck, Vec3.ZERO, sk, 2, 1f, 0.6f, 0.2f);
			}
		}
	}

	/** Огонь и дым за настоящим объектом, когда он уже виден вблизи. */
	private static void worldTrail(Minecraft mc, Vec3 p, Vec3 dir) {
		for (int i = 0; i < 14; i++) {
			Vec3 q = p.add(dir.scale(RND.nextDouble() * 45)).add(jitter(2.5));
			spawn(mc, ParticleTypes.FLAME, q, dir.scale(0.2), 8f, -1, 1f, 1f, 1f);
		}
		for (int i = 0; i < 6; i++) {
			Vec3 q = p.add(dir.scale(10 + RND.nextDouble() * 80)).add(jitter(3.5));
			spawn(mc, ParticleTypes.LARGE_SMOKE, q, dir.scale(0.1), 6f, -1, 1f, 1f, 1f);
		}
	}

	private static Vec3 jitter(double s) {
		return new Vec3((RND.nextDouble() - 0.5) * 2 * s, (RND.nextDouble() - 0.5) * 2 * s, (RND.nextDouble() - 0.5) * 2 * s);
	}

	/**
	 * API-RISK: создаёт частицу напрямую через движок частиц, чтобы задать ей размер, цвет и короткую жизнь
	 * (иначе «звезда» оставляла бы шлейф призраков при ходьбе). Если в 26.3 имена изменились, правится только тут.
	 */
	private static void spawn(Minecraft mc, ParticleOptions type, Vec3 pos, Vec3 vel,
			float scale, int lifetime, float r, float g, float b) {
		Particle particle = mc.particleEngine.createParticle(type, pos.x, pos.y, pos.z, vel.x, vel.y, vel.z);
		if (particle == null) {
			return;
		}
		particle.scale(scale);
		if (lifetime > 0) {
			particle.setLifetime(lifetime);
		}
		particle.setColor(r, g, b);
	}
}
