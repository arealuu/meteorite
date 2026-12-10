package dev.meteorite;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Пакет сервер -> клиент. Координаты нигде не показываются игроку, клиент использует их только для рисования неба. */
public record MeteorPayload(int kind, long elapsed, double x, double y, double z, float azimuth) implements CustomPacketPayload {
	public static final int SYNC = 0;
	public static final int ENTRY = 1;
	public static final int IMPACT = 2;
	public static final int CLEAR = 3;

	public static final CustomPacketPayload.Type<MeteorPayload> TYPE =
			new CustomPacketPayload.Type<>(Identifier.fromNamespaceAndPath("meteorite", "state"));

	public static final StreamCodec<RegistryFriendlyByteBuf, MeteorPayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.VAR_INT, MeteorPayload::kind,
			ByteBufCodecs.VAR_LONG, MeteorPayload::elapsed,
			ByteBufCodecs.DOUBLE, MeteorPayload::x,
			ByteBufCodecs.DOUBLE, MeteorPayload::y,
			ByteBufCodecs.DOUBLE, MeteorPayload::z,
			ByteBufCodecs.FLOAT, MeteorPayload::azimuth,
			MeteorPayload::new
	);

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
