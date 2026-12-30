package com.example.muzica;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

public class MuzicaMod implements ModInitializer {
    private static final Identifier ID = Identifier.fromNamespaceAndPath("muzica", "music_block");
    private static final Map<Key, Object> ACTIVE = new HashMap<>();
    private static Block musicBlock;

    private record Key(ServerLevel level, BlockPos pos) {}

    @Override
    public void onInitialize() {
        ResourceKey<Block> blockKey = ResourceKey.create(Registries.BLOCK, ID);
        ResourceKey<Item> itemKey = ResourceKey.create(Registries.ITEM, ID);

        musicBlock = Registry.register(BuiltInRegistries.BLOCK, blockKey,
                new Block(BlockBehaviour.Properties.of().strength(1.5f).setId(blockKey)));
        Registry.register(BuiltInRegistries.ITEM, itemKey,
                new BlockItem(musicBlock, new Item.Properties().useBlockDescriptionPrefix().setId(itemKey)));

        PayloadTypeRegistry.clientboundPlay().register(MusicPayload.TYPE, MusicPayload.CODEC);

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                dispatcher.register(Commands.literal("muzica")
                        .then(Commands.literal("stop").executes(MuzicaMod::stopCommand))
                        .then(Commands.literal("play")
                                .then(Commands.argument("link", StringArgumentType.greedyString())
                                        .executes(MuzicaMod::playCommand)))));

        // Click dreapta cu un disc pe Music Block: canta piesa de pe disc.
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (!world.getBlockState(hit.getBlockPos()).is(musicBlock)) return InteractionResult.PASS;
            CustomData data = player.getItemInHand(hand).get(DataComponents.CUSTOM_DATA);
            String url = data == null ? "" : data.copyTag().getStringOr("muzica_url", "");
            if (!YouTube.isValid(url)) return InteractionResult.PASS;
            if (world instanceof ServerLevel level) {
                play(level.getServer(), new Key(level, hit.getBlockPos().immutable()), url, null);
            }
            return InteractionResult.SUCCESS;
        });

        // Daca blocul e spart, muzica si holograma dispar.
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            for (Key key : new ArrayList<>(ACTIVE.keySet())) {
                if (key.level().isLoaded(key.pos()) && !key.level().getBlockState(key.pos()).is(musicBlock)) {
                    stop(server, key);
                }
            }
            // Note muzicale colorate deasupra blocurilor care canta.
            if (server.getTickCount() % 10 == 0) {
                for (Key key : ACTIVE.keySet()) {
                    BlockPos p = key.pos();
                    run(server, key.level(), "particle minecraft:note " + (p.getX() + 0.5) + " "
                            + (p.getY() + 1.15) + " " + (p.getZ() + 0.5) + " 0.45 0.1 0.45 1 1");
                }
            }
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            for (Key key : new ArrayList<>(ACTIVE.keySet())) {
                stop(server, key);
            }
        });
    }

    private static Key lookedAt(CommandSourceStack source) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        HitResult hit = player.pick(5.0, 0.0f, false);
        if (hit instanceof BlockHitResult blockHit
                && source.getLevel().getBlockState(blockHit.getBlockPos()).is(musicBlock)) {
            return new Key(source.getLevel(), blockHit.getBlockPos().immutable());
        }
        source.sendFailure(Component.literal("Uita-te la un Music Block (maxim 5 blocuri)."));
        return null;
    }

    private static int playCommand(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        Key key = lookedAt(source);
        if (key == null) return 0;

        String url = StringArgumentType.getString(ctx, "link").trim();
        if (!YouTube.isValid(url)) {
            source.sendFailure(Component.literal("Pune un link https de YouTube."));
            return 0;
        }

        play(source.getServer(), key, url, source.getPlayerOrException().getScoreboardName());
        return 1;
    }

    /** discFor = numele jucatorului care primeste discul, sau null daca piesa vine deja de pe disc. */
    private static void play(MinecraftServer server, Key key, String url, String discFor) {
        stop(server, key);
        Object token = new Object();
        ACTIVE.put(key, token);
        broadcast(server, key, url);
        showHologram(server, key, "Se incarca...");

        Thread thread = new Thread(() -> {
            String title = fetchTitle(url);
            server.execute(() -> {
                if (ACTIVE.get(key) == token) {
                    removeHologram(server, key);
                    showHologram(server, key, title);
                    if (discFor != null) giveDisc(server, key.level(), discFor, url, title);
                }
            });
        }, "muzica-title");
        thread.setDaemon(true);
        thread.start();
    }

    private static void giveDisc(MinecraftServer server, ServerLevel level, String player, String url, String title) {
        run(server, level, "give " + player + " minecraft:music_disc_pigstep["
                + "!minecraft:jukebox_playable,"
                + "minecraft:custom_name={text:\"" + escape(title) + "\",color:\"#1ed760\",italic:false},"
                + "minecraft:custom_data={muzica_url:\"" + escape(url) + "\"}]");
    }

    private static String escape(String text) {
        return text.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static int stopCommand(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        Key key = lookedAt(ctx.getSource());
        if (key == null) return 0;
        stop(ctx.getSource().getServer(), key);
        return 1;
    }

    private static void stop(MinecraftServer server, Key key) {
        if (ACTIVE.remove(key) == null) return;
        broadcast(server, key, "");
        removeHologram(server, key);
    }

    private static void broadcast(MinecraftServer server, Key key, String url) {
        MusicPayload payload = new MusicPayload(key.pos(), key.level().dimension().toString(), url);
        for (ServerPlayer player : PlayerLookup.all(server)) {
            ServerPlayNetworking.send(player, payload);
        }
    }

    private static String tag(BlockPos pos) {
        return "muzica_" + pos.getX() + "_" + pos.getY() + "_" + pos.getZ();
    }

    private static void showHologram(MinecraftServer server, Key key, String title) {
        BlockPos p = key.pos();
        String safe = escape(title);
        run(server, key.level(), "summon minecraft:text_display "
                + (p.getX() + 0.5) + " " + (p.getY() + 1.5) + " " + (p.getZ() + 0.5)
                + " {billboard:\"center\",Tags:[\"" + tag(p) + "\"],line_width:160,background:-1442840576,"
                + "brightness:{sky:15,block:15},"
                + "transformation:{translation:[0f,0f,0f],left_rotation:[0f,0f,0f,1f],"
                + "right_rotation:[0f,0f,0f,1f],scale:[0.85f,0.85f,0.85f]},"
                + "text:[{text:\"\u266B ACUM CÂNTĂ \u266B\\n\",color:\"#1ed760\",bold:true},"
                + "{text:\"" + safe + "\",color:\"white\",bold:false}]}");
    }

    private static void removeHologram(MinecraftServer server, Key key) {
        run(server, key.level(), "kill @e[type=minecraft:text_display,tag=" + tag(key.pos()) + "]");
    }

    private static void run(MinecraftServer server, ServerLevel level, String command) {
        server.getCommands().performPrefixedCommand(
                server.createCommandSourceStack().withLevel(level).withSuppressedOutput(), command);
    }

    private static String fetchTitle(String url) {
        try {
            Process process = new ProcessBuilder("yt-dlp", "--ignore-config", "--no-playlist", "--no-warnings",
                    "--encoding", "utf-8", "--print", "title", "--", url)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String title = reader.readLine();
                return title == null || title.isBlank() ? "YouTube" : title;
            }
        } catch (Exception e) {
            return "YouTube";
        }
    }
}
