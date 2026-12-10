package dev.meteorite;

import net.minecraft.world.phys.Vec3;

/** Общая для сервера и клиента «шкала времени» метеорита. Всё считается в тиках (20 тиков = 1 секунда). */
public final class MeteorTimeline {
	private MeteorTimeline() {}

	/** 3 игровых суток: метеорит просто оранжевая звезда. */
	public static final long STAR_TICKS = 72000L;
	/** Последние сутки: звезда приближается и растёт. */
	public static final long APPROACH_TICKS = 24000L;
	/** Падение от входа в атмосферу до удара (20 секунд). */
	public static final long FALL_TICKS = 400L;

	public static final long ENTRY_TICK = STAR_TICKS + APPROACH_TICKS;
	public static final long IMPACT_TICK = ENTRY_TICK + FALL_TICKS;

	public static final double STAR_DIST = 30000.0;
	public static final double ENTRY_DIST = 1200.0;
	/** С этого расстояния сервер создаёт настоящий объект (его видно вблизи). */
	public static final double OBJECT_DIST = 260.0;
	/** До этого расстояния в небе рисуется «звезда»-частицы, ближе её заменяет объект. */
	public static final double SKY_UNTIL = 150.0;
	public static final double METEOR_RADIUS = 6.0;

	/** Метеорит висит и падает под этим углом к горизонту (в стороне azimuth от места удара). */
	public static final double ELEVATION = Math.toRadians(70.0);

	/** Расстояние от метеорита до точки удара в тик t. */
	public static double distance(long t) {
		if (t < STAR_TICKS) {
			return STAR_DIST;
		}
		if (t < ENTRY_TICK) {
			double f = (t - STAR_TICKS) / (double) APPROACH_TICKS;
			return STAR_DIST * Math.pow(ENTRY_DIST / STAR_DIST, f);
		}
		if (t < IMPACT_TICK) {
			double s = (t - ENTRY_TICK) / (double) FALL_TICKS;
			return ENTRY_DIST * (1.0 - s);
		}
		return 0.0;
	}

	/** Единичный вектор от точки удара к метеориту. */
	public static Vec3 direction(float azimuth) {
		double c = Math.cos(ELEVATION);
		return new Vec3(c * Math.cos(azimuth), Math.sin(ELEVATION), c * Math.sin(azimuth));
	}
}
