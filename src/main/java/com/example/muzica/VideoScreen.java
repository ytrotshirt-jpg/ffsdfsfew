package com.example.muzica;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Ecran video deasupra blocului, sincronizat dupa sunet. */
public class VideoScreen {
    private static final int WIDTH = 1080;
    private static final int HEIGHT = 720;
    private static final int FPS = 20;
    private static final float HALF_W = 1.5f;
    private static final float HALF_H = 1.0f;
    private static final int FULL_BRIGHT = 0xF000F0;
    private static int counter;

    private final String url;
    private final AudioPlayer audio;
    private final Identifier textureId = Identifier.fromNamespaceAndPath("muzica", "video/" + (counter++));
    private final AtomicReference<byte[]> nextFrame = new AtomicReference<>();
    private DynamicTexture texture;
    private volatile boolean stopped;
    private volatile boolean finished;
    private volatile List<Process> processes = List.of();

    public VideoScreen(String url, AudioPlayer audio) {
        this.url = url;
        this.audio = audio;
    }

    public void start() {
        Thread thread = new Thread(this::decode, "muzica-video");
        thread.setDaemon(true);
        thread.start();
    }

    /** Se apeleaza doar de pe firul de randare. */
    public void close() {
        stopped = true;
        processes.forEach(Process::destroy);
        if (texture != null) {
            Minecraft.getInstance().getTextureManager().release(textureId);
            texture = null;
        }
    }

    private void decode() {
        try {
            String size = WIDTH + ":" + HEIGHT;
            processes = ProcessBuilder.startPipeline(List.of(
                    new ProcessBuilder("yt-dlp", "--ignore-config", "--no-playlist", "--quiet",
                            "-f", "bv*[height<=720]/b", "-o", "-", "--", url)
                            .redirectError(ProcessBuilder.Redirect.DISCARD),
                    new ProcessBuilder("ffmpeg", "-loglevel", "error", "-i", "pipe:0", "-an",
                            "-vf", "fps=" + FPS + ",scale=" + size + ":force_original_aspect_ratio=decrease,"
                                    + "pad=" + size + ":(ow-iw)/2:(oh-ih)/2",
                            "-f", "rawvideo", "-pix_fmt", "rgba", "pipe:1")
                            .redirectError(ProcessBuilder.Redirect.DISCARD)));
            if (stopped) return;

            try (InputStream in = processes.get(processes.size() - 1).getInputStream()) {
                long index = 0;
                while (!stopped) {
                    byte[] frame = in.readNBytes(WIDTH * HEIGHT * 4);
                    if (frame.length < WIDTH * HEIGHT * 4) break;
                    long due = index++ * 1_000_000L / FPS;
                    while (!stopped && !audio.done && audio.positionMicros() < due) {
                        Thread.sleep(5);
                    }
                    // Daca video-ul e in urma sunetului, sarim peste cadre.
                    if (audio.positionMicros() - due < 200_000) nextFrame.set(frame);
                }
            }
        } catch (Exception e) {
            // fara video ramane doar sunetul
        } finally {
            finished = true;
            processes.forEach(Process::destroy);
        }
    }

    public void render(PoseStack poseStack, net.minecraft.client.renderer.SubmitNodeCollector collector,
                       double cameraX, double cameraY, double cameraZ) {
        if (stopped || (finished && audio.done)) return;

        byte[] frame = nextFrame.getAndSet(null);
        if (frame != null) {
            if (texture == null) {
                texture = new DynamicTexture(() -> "muzica video", new NativeImage(WIDTH, HEIGHT, false));
                Minecraft.getInstance().getTextureManager().register(textureId, texture);
            }
            NativeImage image = texture.getPixels();
            ByteBuffer pixels = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);
            for (int y = 0; y < HEIGHT; y++) {
                for (int x = 0; x < WIDTH; x++) {
                    image.setPixelABGR(x, y, pixels.getInt());
                }
            }
            texture.upload();
        }
        if (texture == null) return;

        double centerX = audio.pos.getX() + 0.5 - cameraX;
        double centerY = audio.pos.getY() + 2.3 + HALF_H - cameraY;
        double centerZ = audio.pos.getZ() + 0.5 - cameraZ;
        // Ecranul se intoarce mereu spre jucator.
        double yaw = Math.atan2(-centerX, -centerZ);
        float rx = (float) Math.cos(yaw) * HALF_W;
        float rz = (float) -Math.sin(yaw) * HALF_W;

        poseStack.pushPose();
        poseStack.translate(centerX, centerY, centerZ);
        collector.submitCustomGeometry(poseStack, RenderTypes.text(textureId), (pose, buffer) -> {
            vertex(buffer, pose, -rx, HALF_H, -rz, 0, 0);
            vertex(buffer, pose, -rx, -HALF_H, -rz, 0, 1);
            vertex(buffer, pose, rx, -HALF_H, rz, 1, 1);
            vertex(buffer, pose, rx, HALF_H, rz, 1, 0);
        });
        poseStack.popPose();
    }

    private static void vertex(VertexConsumer buffer, PoseStack.Pose pose,
                               float x, float y, float z, float u, float v) {
        buffer.addVertex(pose, x, y, z).setColor(-1).setUv(u, v).setLight(FULL_BRIGHT);
    }
}
