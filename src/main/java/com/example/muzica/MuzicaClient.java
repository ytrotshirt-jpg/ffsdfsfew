package com.example.muzica;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.world.phys.Vec3;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundSource;

import java.util.HashMap;
import java.util.Map;

public class MuzicaClient implements ClientModInitializer {
    private static final double RANGE = 32.0;
    private final Map<String, AudioPlayer> players = new HashMap<>();
    private final Map<String, VideoScreen> screens = new HashMap<>();
    private final Map<String, String> dimensions = new HashMap<>();

    @Override
    public void onInitializeClient() {
        ClientPlayNetworking.registerGlobalReceiver(MusicPayload.TYPE, (payload, context) ->
                context.client().execute(() -> handle(payload)));

        ClientTickEvents.END_CLIENT_TICK.register(this::updateVolume);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> {
            players.values().forEach(AudioPlayer::stop);
            players.clear();
            screens.values().forEach(VideoScreen::close);
            screens.clear();
        }));

        LevelRenderEvents.COLLECT_SUBMITS.register(context -> {
            Minecraft client = Minecraft.getInstance();
            if (client.level == null) return;
            String here = client.level.dimension().toString();
            Vec3 camera = context.levelState().cameraRenderState.pos;
            screens.forEach((key, screen) -> {
                if (here.equals(dimensions.get(key))) {
                    screen.render(context.poseStack(), context.submitNodeCollector(), camera.x, camera.y, camera.z);
                }
            });
        });
    }

    private void handle(MusicPayload payload) {
        String key = payload.dimension() + "|" + payload.pos().asLong();
        AudioPlayer old = players.remove(key);
        if (old != null) old.stop();
        VideoScreen oldScreen = screens.remove(key);
        if (oldScreen != null) oldScreen.close();
        if (payload.url().isEmpty() || !YouTube.isValid(payload.url())) return;

        AudioPlayer player = new AudioPlayer(payload.url(), payload.pos(), payload.dimension(), error -> {
            Minecraft client = Minecraft.getInstance();
            client.execute(() -> {
                if (client.player != null) client.player.sendSystemMessage(Component.literal(error));
            });
        });
        players.put(key, player);
        updateVolume(Minecraft.getInstance());
        player.start();

        VideoScreen screen = new VideoScreen(payload.url(), player);
        dimensions.put(key, payload.dimension());
        screens.put(key, screen);
        screen.start();
    }

    /** Volumul scade cu distanta; respecta si slider-ul "Jukebox/Note Blocks". */
    private void updateVolume(Minecraft client) {
        if (client.player == null || client.level == null) return;
        float master = client.options.getFinalSoundSourceVolume(SoundSource.RECORDS);
        for (AudioPlayer audio : players.values()) {
            BlockPos p = audio.pos;
            double distance = Math.sqrt(client.player.distanceToSqr(p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5));
            boolean same = client.level.dimension().toString().equals(audio.dimension);
            audio.volume = same ? (float) Math.max(0.0, 1.0 - distance / RANGE) * master : 0.0f;
        }
    }
}
