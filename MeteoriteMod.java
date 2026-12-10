package dev.meteorite;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import com.mojang.brigadier.CommandDispatcher;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

public class MeteoriteMod implements ModInitializer {
	public static final String MOD_ID = "meteorite";
	private static final double KILL_RADIUS = 20.0;

	private static MinecraftServer server;
	private static boolean active;
	private static boolean entryHandled;
	private static boolean objectSpawned;
	private static long elapsed;
	private static int ix, iy, iz;
	private static float azimuth;
	private static final List<UUID> objects = new ArrayList<>();
	private static Crater crater;

	@Override
	public void onInitialize() {
		PayloadTypeRegistry.clientboundPlay().register(MeteorPayload.TYPE, MeteorPayload.CODEC);
		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> registerCommand(dispatcher));
		ServerTickEvents.END_SERVER_TICK.register(MeteoriteMod::tick);
		ServerLifecycleEvents.SERVER_STARTED.register(MeteoriteMod::onStarted);
		ServerLifecycleEvents.SERVER_STOPPING.register(MeteoriteMod::save);
	}

	// ---------------------------------------------------------------- команды

	private static void registerCommand(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("meteorite")
				// Уровень доступа: поменяйте Permissions.COMMANDS_MODERATOR на более высокий при желании.
				.requires(src -> src.permissions().hasPermission(Permissions.COMMANDS_MODERATOR))
				.then(Commands.literal("stop").executes(ctx -> stop(ctx.getSource())))
				.then(Commands.literal("status").executes(ctx -> status(ctx.getSource())))
				.then(Commands.literal("skip").executes(ctx -> skip(ctx.getSource())))
				.then(Commands.argument("pos", BlockPosArgument.blockPos())
						.executes(ctx -> start(ctx.getSource(), BlockPosArgument.getBlockPos(ctx, "pos")))));
	}

	private static int start(CommandSourceStack src, BlockPos pos) {
		if (active || crater != null) {
			src.sendFailure(Component.literal("Метеорит уже в пути. Остановить: /meteorite stop"));
			return 0;
		}
		server = src.getServer();
		ServerLevel level = server.overworld();
		ix = pos.getX();
		iz = pos.getZ();
		iy = Crater.groundY(level, ix, iz);
		azimuth = (float) (new Random(ix * 341873128712L ^ iz * 132897987541L).nextDouble() * Math.PI * 2.0);
		elapsed = 0;
		entryHandled = false;
		objectSpawned = false;
		active = true;
		broadcast(level, MeteorPayload.SYNC);
		save(server);
		// Координаты в ответ специально не пишем.
		src.sendSuccess(() -> Component.literal("Метеорит запущен. До падения 4 игровых суток."), false);
		return 1;
	}

	private static int stop(CommandSourceStack src) {
		if (!active) {
			src.sendFailure(Component.literal("Активного метеорита нет."));
			return 0;
		}
		removeObjects();
		setForced(false);
		active = false;
		entryHandled = false;
		objectSpawned = false;
		broadcast(server.overworld(), MeteorPayload.CLEAR);
		save(server);
		src.sendSuccess(() -> Component.literal("Метеорит отменён."), false);
		return 1;
	}

	private static int status(CommandSourceStack src) {
		if (!active) {
			src.sendSuccess(() -> Component.literal("Метеорита нет."), false);
			return 1;
		}
		double days = (MeteorTimeline.IMPACT_TICK - elapsed) / 24000.0;
		String phase = elapsed < MeteorTimeline.STAR_TICKS ? "звезда"
				: elapsed < MeteorTimeline.ENTRY_TICK ? "сближение" : "падение";
		src.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
				"Фаза: %s. До падения: %.2f игровых суток.", phase, days)), false);
		return 1;
	}

	/** Для проверки: перематывает за 15 секунд до входа в атмосферу. */
	private static int skip(CommandSourceStack src) {
		if (!active) {
			src.sendFailure(Component.literal("Активного метеорита нет."));
			return 0;
		}
		elapsed = Math.max(elapsed, MeteorTimeline.ENTRY_TICK - 300);
		src.sendSuccess(() -> Component.literal("Перемотано: вход в атмосферу через 15 секунд."), false);
		return 1;
	}

	// ---------------------------------------------------------------- тик

	private static void tick(MinecraftServer s) {
		server = s;
		ServerLevel level = s.overworld();

		if (crater != null && crater.step(level)) {
			crater = null;
		}
		if (!active) {
			return;
		}

		elapsed++;
		if (elapsed % 10 == 0) {
			broadcast(level, MeteorPayload.SYNC);
		}
		if (elapsed % 200 == 0) {
			save(s);
		}

		if (elapsed >= MeteorTimeline.ENTRY_TICK && !entryHandled) {
			entryHandled = true;
			setForced(true);
			broadcast(level, MeteorPayload.ENTRY);
			playAll(level, "minecraft:entity.lightning_bolt.thunder", 1.0f, 0.5f);
			playAll(level, "minecraft:entity.firework_rocket.large_blast_far", 1.0f, 0.5f);
		}

		if (elapsed >= MeteorTimeline.IMPACT_TICK) {
			impact(level);
		} else if (elapsed >= MeteorTimeline.ENTRY_TICK) {
			fallTick(level);
		}
	}

	private static Vec3 impactVec() {
		return new Vec3(ix + 0.5, iy + 2.0, iz + 0.5);
	}

	private static void fallTick(ServerLevel level) {
		double d = MeteorTimeline.distance(elapsed);
		Vec3 c = impactVec().add(MeteorTimeline.direction(azimuth).scale(d));

		if (!objectSpawned && d <= MeteorTimeline.OBJECT_DIST) {
			spawnObject(c);
			objectSpawned = true;
		}
		if (objectSpawned) {
			for (UUID id : objects) {
				Entity e = level.getEntity(id);
				if (e != null) {
					e.setPos(c.x, c.y, c.z);
				}
			}
		}

		if (elapsed % 60 == 0) {
			playAll(level, "minecraft:entity.lightning_bolt.thunder", 0.8f, 0.5f);
		}
		if (elapsed % 15 == 0) {
			playAll(level, "minecraft:entity.ender_dragon.flap", 0.6f, 0.5f);
		}
		if (d < 300 && elapsed % 20 == 0) {
			playAll(level, "minecraft:entity.generic.explode", 0.5f, 0.5f);
		}
	}

	// ---------------------------------------------------------------- объект в небе

	/** Метеорит как настоящий объект: несколько повёрнутых блоков-дисплеев, вместе дающие крупный «валун». */
	private static void spawnObject(Vec3 c) {
		objects.clear();
		String[] blocks = {"minecraft:magma_block", "minecraft:smooth_basalt", "minecraft:blackstone", "minecraft:magma_block"};
		double[] sizes = {6.6, 7.0, 7.4, 7.8};
		double[][] axes = {{0, 1, 0}, {0, 1, 0}, {1, 0, 0}, {0, 0, 1}};
		double[] angles = {0, 45, 45, 45};

		for (int i = 0; i < blocks.length; i++) {
			double h = Math.toRadians(angles[i]) / 2.0;
			double sn = Math.sin(h);
			double qx = axes[i][0] * sn, qy = axes[i][1] * sn, qz = axes[i][2] * sn, qw = Math.cos(h);
			double half = sizes[i] / 2.0;
			double[] r = rotate(qx, qy, qz, qw, half, half, half);
			UUID id = UUID.randomUUID();
			long m = id.getMostSignificantBits(), l = id.getLeastSignificantBits();
			String nbt = "{UUID:[I;" + (int) (m >> 32) + "," + (int) m + "," + (int) (l >> 32) + "," + (int) l + "]"
					+ ",block_state:{Name:\"" + blocks[i] + "\"}"
					+ ",transformation:{left_rotation:[" + f(qx) + "," + f(qy) + "," + f(qz) + "," + f(qw) + "]"
					+ ",right_rotation:[0f,0f,0f,1f]"
					+ ",scale:[" + f(sizes[i]) + "," + f(sizes[i]) + "," + f(sizes[i]) + "]"
					+ ",translation:[" + f(-r[0]) + "," + f(-r[1]) + "," + f(-r[2]) + "]}"
					+ ",teleport_duration:2,view_range:5f,brightness:{sky:15,block:15}"
					+ ",Tags:[\"meteorite_obj\"]}";
			run(String.format(Locale.ROOT, "summon minecraft:block_display %.3f %.3f %.3f %s", c.x, c.y, c.z, nbt));
			objects.add(id);
		}
	}

	private static String f(double v) {
		return String.format(Locale.ROOT, "%.4ff", v);
	}

	/** Поворот вектора v кватернионом q. */
	private static double[] rotate(double qx, double qy, double qz, double qw, double vx, double vy, double vz) {
		double tx = 2 * (qy * vz - qz * vy);
		double ty = 2 * (qz * vx - qx * vz);
		double tz = 2 * (qx * vy - qy * vx);
		return new double[] {
				vx + qw * tx + (qy * tz - qz * ty),
				vy + qw * ty + (qz * tx - qx * tz),
				vz + qw * tz + (qx * ty - qy * tx)
		};
	}

	private static void removeObjects() {
		if (server == null) {
			return;
		}
		ServerLevel level = server.overworld();
		for (UUID id : objects) {
			Entity e = level.getEntity(id);
			if (e != null) {
				e.discard();
			}
		}
		objects.clear();
		objectSpawned = false;
	}

	// ---------------------------------------------------------------- удар

	private static void impact(ServerLevel level) {
		removeObjects();

		for (ServerPlayer p : new ArrayList<>(level.players())) {
			if (p.isSpectator() || !p.isAlive()) {
				continue;
			}
			if (p.distanceToSqr(ix + 0.5, iy, iz + 0.5) <= KILL_RADIUS * KILL_RADIUS) {
				// Сообщение о смерти: «<ник> сдавлен в лепёшку» (см. lang и damage_type)
				run("damage " + p.getUUID() + " 1000000 " + MOD_ID + ":meteorite_crushed");
			}
		}

		broadcast(level, MeteorPayload.IMPACT);
		playAll(level, "minecraft:entity.generic.explode", 1.0f, 0.5f);
		playAll(level, "minecraft:entity.generic.explode", 1.0f, 0.8f);
		playAll(level, "minecraft:entity.lightning_bolt.thunder", 1.0f, 0.4f);
		playAll(level, "minecraft:entity.warden.sonic_boom", 1.0f, 0.6f);

		crater = new Crater(ix, iy, iz);
		setForced(false);
		active = false;
		entryHandled = false;
		save(server);
	}

	// ---------------------------------------------------------------- вспомогательное

	private static void broadcast(ServerLevel level, int kind) {
		MeteorPayload payload = new MeteorPayload(kind, elapsed, ix + 0.5, iy + 2.0, iz + 0.5, azimuth);
		for (ServerPlayer p : level.players()) {
			ServerPlayNetworking.send(p, payload);
		}
	}

	private static void playAll(ServerLevel level, String sound, float volume, float pitch) {
		for (ServerPlayer p : level.players()) {
			run(String.format(Locale.ROOT, "playsound %s master %s %.2f %.2f %.2f %.2f %.2f",
					sound, p.getUUID(), p.getX(), p.getY(), p.getZ(), volume, pitch));
		}
	}

	private static void run(String command) {
		server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), command);
	}

	/** Чанки вдоль траектории падения: держим загруженными, чтобы объект не пропал. */
	private static void setForced(boolean add) {
		ServerLevel level = server.overworld();
		Vec3 c = impactVec();
		Vec3 dir = MeteorTimeline.direction(azimuth);
		Set<Long> seen = new HashSet<>();
		List<int[]> chunks = new ArrayList<>();
		for (double d = 0; d <= MeteorTimeline.OBJECT_DIST + 24; d += 8) {
			Vec3 q = c.add(dir.scale(d));
			addChunk(seen, chunks, (int) Math.floor(q.x) >> 4, (int) Math.floor(q.z) >> 4);
		}
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				addChunk(seen, chunks, (ix >> 4) + dx, (iz >> 4) + dz);
			}
		}
		for (int[] ch : chunks) {
			level.setChunkForced(ch[0], ch[1], add);
		}
	}

	private static void addChunk(Set<Long> seen, List<int[]> out, int cx, int cz) {
		if (seen.add(((long) cx << 32) ^ (cz & 0xffffffffL))) {
			out.add(new int[] {cx, cz});
		}
	}

	// ---------------------------------------------------------------- сохранение

	private static Path stateFile(MinecraftServer s) {
		return s.getWorldPath(LevelResource.ROOT).resolve("meteorite_state.properties");
	}

	private static void save(MinecraftServer s) {
		Properties p = new Properties();
		p.setProperty("active", Boolean.toString(active));
		p.setProperty("elapsed", Long.toString(elapsed));
		p.setProperty("x", Integer.toString(ix));
		p.setProperty("y", Integer.toString(iy));
		p.setProperty("z", Integer.toString(iz));
		p.setProperty("azimuth", Float.toString(azimuth));
		try (OutputStream out = Files.newOutputStream(stateFile(s))) {
			p.store(out, "meteorite");
		} catch (IOException ignored) {
		}
	}

	private static void onStarted(MinecraftServer s) {
		server = s;
		Path file = stateFile(s);
		if (Files.exists(file)) {
			Properties p = new Properties();
			try (InputStream in = Files.newInputStream(file)) {
				p.load(in);
				active = Boolean.parseBoolean(p.getProperty("active", "false"));
				elapsed = Long.parseLong(p.getProperty("elapsed", "0"));
				ix = Integer.parseInt(p.getProperty("x", "0"));
				iy = Integer.parseInt(p.getProperty("y", "0"));
				iz = Integer.parseInt(p.getProperty("z", "0"));
				azimuth = Float.parseFloat(p.getProperty("azimuth", "0"));
			} catch (IOException | NumberFormatException e) {
				active = false;
			}
		}
		entryHandled = false;
		objectSpawned = false;
		// Убираем «осиротевшие» объекты метеорита, если сервер выключали во время падения.
		run("kill @e[type=minecraft:block_display,tag=meteorite_obj]");
	}
}
