package com.example.muzica;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Server -> client. Un url gol inseamna "opreste". */
public record MusicPayload(BlockPos pos, String dimension, String url) implements CustomPacketPayload {
    public static final Type<MusicPayload> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath("muzica", "play"));

    public static final StreamCodec<RegistryFriendlyByteBuf, MusicPayload> CODEC = StreamCodec.composite(
            BlockPos.STREAM_CODEC, MusicPayload::pos,
            ByteBufCodecs.STRING_UTF8, MusicPayload::dimension,
            ByteBufCodecs.STRING_UTF8, MusicPayload::url,
            MusicPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
