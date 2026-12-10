package dev.meteorite;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

/** Огромный кратер с выжженной землёй. Строится постепенно (по кольцам от центра), чтобы не вешать сервер. */
public final class Crater {
	public static final int RADIUS = 30;
	public static final int DEPTH = 15;
	public static final int SCORCH = 12;
	private static final int COLUMNS_PER_TICK = 70;

	private static final BlockState AIR = Blocks.AIR.defaultBlockState();
	/** Выжженная земля: чернит (blackstone), базальт, магма, обсидиан. */
	private static final BlockState[] BURNT = {
			Blocks.BLACKSTONE.defaultBlockState(),
			Blocks.BASALT.defaultBlockState(),
			Blocks.MAGMA_BLOCK.defaultBlockState(),
			Blocks.OBSIDIAN.defaultBlockState()
	};

	private final int cx, cy, cz;
	private final List<int[]> columns = new ArrayList<>();
	private final Random rnd = new Random();
	private int index;
	private boolean rockPlaced;

	public Crater(int cx, int cy, int cz) {
		this.cx = cx;
		this.cy = cy;
		this.cz = cz;
		int max = RADIUS + SCORCH;
		for (int dx = -max; dx <= max; dx++) {
			for (int dz = -max; dz <= max; dz++) {
				if (dx * dx + dz * dz <= max * max) {
					columns.add(new int[] {dx, dz});
				}
			}
		}
		columns.sort((a, b) -> Integer.compare(a[0] * a[0] + a[1] * a[1], b[0] * b[0] + b[1] * b[1]));
	}

	/** @return true, когда кратер полностью построен */
	public boolean step(ServerLevel level) {
		int done = 0;
		while (index < columns.size() && done < COLUMNS_PER_TICK) {
			doColumn(level, columns.get(index++));
			done++;
		}
		if (!rockPlaced && index >= 130) {
			placeRock(level);
			rockPlaced = true;
		}
		return index >= columns.size();
	}

	private void doColumn(ServerLevel level, int[] c) {
		int x = cx + c[0];
		int z = cz + c[1];
		double r = Math.sqrt(c[0] * c[0] + c[1] * c[1]);
		int ground = groundY(level, x, z);
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

		if (r <= RADIUS) {
			double t = r / RADIUS;
			int depth = (int) Math.round(DEPTH * (1.0 - t * t));
			int floorY = cy - depth;
			int top = Math.max(ground, cy) + 22;
			for (int y = top; y > floorY; y--) {
				pos.set(x, y, z);
				if (!level.getBlockState(pos).isAir()) {
					level.setBlock(pos, AIR, 2);
				}
			}
			int burnY = Math.min(floorY, ground);
			burn(level, x, burnY, z);
			burn(level, x, burnY - 1, z);
		} else {
			double p = 1.0 - (r - RADIUS) / SCORCH;
			if (rnd.nextDouble() < p) {
				for (int y = ground + 1; y <= ground + 10; y++) {
					pos.set(x, y, z);
					BlockState s = level.getBlockState(pos);
					if (s.is(BlockTags.LEAVES) || s.is(BlockTags.LOGS) || s.is(BlockTags.REPLACEABLE)) {
						level.setBlock(pos, AIR, 2);
					}
				}
				burn(level, x, ground, z);
			}
		}
	}

	private void burn(ServerLevel level, int x, int y, int z) {
		level.setBlock(new BlockPos(x, y, z), BURNT[rnd.nextInt(BURNT.length)], 2);
	}

	/** Сам метеорит в центре кратера: просто камень, без лута. Меняйте палитру здесь. */
	private void placeRock(ServerLevel level) {
		int rx = cx, ry = cy - DEPTH + 2, rz = cz;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int dx = -8; dx <= 8; dx++) {
			for (int dy = -8; dy <= 8; dy++) {
				for (int dz = -8; dz <= 8; dz++) {
					double dist = Math.sqrt(dx * dx + (dy * 1.1) * (dy * 1.1) + dz * dz);
					if (dist <= 5.2 + rnd.nextDouble() * 1.3) {
						pos.set(rx + dx, ry + dy, rz + dz);
						level.setBlock(pos, rockBlock(), 2);
					}
				}
			}
		}
	}

	private BlockState rockBlock() {
		int n = rnd.nextInt(100);
		if (n < 55) return Blocks.DEEPSLATE.defaultBlockState();
		if (n < 75) return Blocks.MAGMA_BLOCK.defaultBlockState();
		if (n < 90) return Blocks.CRYING_OBSIDIAN.defaultBlockState();
		return Blocks.SMOOTH_BASALT.defaultBlockState();
	}

	/** Высота настоящей земли: пропускает воздух, воду, листву, брёвна и траву. */
	public static int groundY(ServerLevel level, int x, int z) {
		int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
		int min = level.getMinY();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		while (y > min) {
			BlockState s = level.getBlockState(pos.set(x, y, z));
			if (s.isAir() || !s.getFluidState().isEmpty() || s.is(BlockTags.LEAVES)
					|| s.is(BlockTags.LOGS) || s.is(BlockTags.REPLACEABLE)) {
				y--;
			} else {
				break;
			}
		}
		return y;
	}
}
