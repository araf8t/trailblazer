package tb;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;

import java.util.*;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

public class Trailblazer implements ClientModInitializer {
    private static final Map<String, String[]> STYLES = Map.of(
        "country", new String[]{"dirt_path", "dirt_path", "coarse_dirt", "gravel"},
        "stone", new String[]{"stone_bricks", "cobblestone", "andesite", "mossy_stone_bricks"},
        "wood", new String[]{"oak_planks", "spruce_planks", "stripped_oak_wood"});

    private BlockPos start, end, curve;
    private String style = "country";
    private int width = 3;
    private boolean lanterns;
    private final Deque<String> queue = new ArrayDeque<>();
    private List<String> undo = new ArrayList<>();

    @Override
    public void onInitializeClient() {
        ClientCommandRegistrationCallback.EVENT.register((d, access) -> d.register(literal("tb")
            .then(literal("start").executes(c -> { start = feet(c.getSource()); curve = null; return say(c.getSource(), "Start set"); }))
            .then(literal("curve").executes(c -> { curve = feet(c.getSource()); return say(c.getSource(), "Path will bend towards here"); }))
            .then(literal("end").executes(c -> { end = feet(c.getSource()); return say(c.getSource(), "End set. Use /tb build"); }))
            .then(literal("style").then(argument("name", StringArgumentType.word()).executes(c -> {
                String s = StringArgumentType.getString(c, "name");
                if (!STYLES.containsKey(s)) return say(c.getSource(), "Styles: country, stone, wood");
                style = s;
                return say(c.getSource(), "Style: " + s);
            })))
            .then(literal("width").then(argument("n", IntegerArgumentType.integer(1, 7)).executes(c -> {
                width = IntegerArgumentType.getInteger(c, "n");
                return say(c.getSource(), "Width: " + width);
            })))
            .then(literal("lanterns").executes(c -> { lanterns = !lanterns; return say(c.getSource(), "Lanterns: " + lanterns); }))
            .then(literal("build").executes(c -> build(c.getSource())))
            .then(literal("undo").executes(c -> {
                if (!queue.isEmpty()) return say(c.getSource(), "Wait until building finishes");
                if (undo.isEmpty()) return say(c.getSource(), "Nothing to undo");
                queue.addAll(undo);
                undo = new ArrayList<>();
                return say(c.getSource(), "Undoing");
            }))));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            for (int i = 0; i < 5 && client.player != null && !queue.isEmpty(); i++)
                client.player.connection.sendCommand(queue.poll());
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            queue.clear();
            undo.clear();
            start = end = curve = null;
        });
    }

    private static BlockPos feet(FabricClientCommandSource s) {
        return s.getPlayer().blockPosition().below();
    }

    private static int say(FabricClientCommandSource s, String text) {
        s.sendFeedback(Component.literal(text));
        return 1;
    }

    private int build(FabricClientCommandSource src) {
        if (!queue.isEmpty()) return say(src, "Still busy");
        if (start == null || end == null) return say(src, "Set /tb start and /tb end first");
        double length = Math.sqrt(start.distSqr(end));
        if (length > 150) return say(src, "Keep paths under 150 blocks");

        ClientLevel level = (ClientLevel) src.getPlayer().level();
        BlockPos mid = curve != null ? curve
            : new BlockPos((start.getX() + end.getX()) / 2, (start.getY() + end.getY()) / 2, (start.getZ() + end.getZ()) / 2);
        Set<Long> done = new HashSet<>();
        Random random = new Random();
        List<String> restoreLamps = new ArrayList<>(), restoreGround = new ArrayList<>(), lamps = new ArrayList<>();
        int steps = (int) (length * 4) + 8;
        double half = (width - 1) / 2.0;

        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps, u = 1 - t;
            double x = u * u * start.getX() + 2 * u * t * mid.getX() + t * t * end.getX();
            double y = u * u * start.getY() + 2 * u * t * mid.getY() + t * t * end.getY();
            double z = u * u * start.getZ() + 2 * u * t * mid.getZ() + t * t * end.getZ();
            double dx = u * (mid.getX() - start.getX()) + t * (end.getX() - mid.getX());
            double dz = u * (mid.getZ() - start.getZ()) + t * (end.getZ() - mid.getZ());
            double len = Math.max(Math.hypot(dx, dz), 0.001);
            double nx = -dz / len, nz = dx / len;

            for (double o = -half; o <= half; o += 0.5) {
                BlockPos p = surface(level, (int) Math.round(x + nx * o), (int) Math.round(y), (int) Math.round(z + nz * o));
                if (p == null || !done.add(BlockPos.asLong(p.getX(), 0, p.getZ()))) continue;
                BlockState old = level.getBlockState(p);
                if (old.hasBlockEntity()) continue;
                String[] mix = STYLES.get(style);
                String block = old.getFluidState().isEmpty() ? mix[random.nextInt(mix.length)] : "oak_planks";
                restoreGround.add(set(p, BlockStateParser.serialize(old)));
                queue.add(set(p, "minecraft:" + block));
                BlockState above = level.getBlockState(p.above());
                if (above.canBeReplaced() && !above.isAir() && above.getFluidState().isEmpty()) {
                    restoreLamps.add(set(p.above(), BlockStateParser.serialize(above)));
                    queue.add(set(p.above(), "minecraft:air"));
                }
            }

            if (lanterns && i % 32 == 16) {
                BlockPos p = surface(level, (int) Math.round(x + nx * (half + 1.5)), (int) Math.round(y), (int) Math.round(z + nz * (half + 1.5)));
                if (p != null && level.getBlockState(p.above()).isAir() && level.getBlockState(p.above(2)).isAir()
                        && level.getBlockState(p).getFluidState().isEmpty()) {
                    lamps.add(set(p.above(), "minecraft:oak_fence"));
                    lamps.add(set(p.above(2), "minecraft:lantern"));
                    restoreLamps.add(set(p.above(2), "minecraft:air"));
                    restoreLamps.add(set(p.above(), "minecraft:air"));
                }
            }
        }
        queue.addAll(lamps);
        // Undo: lamps come off first, then the ground returns, then the plants.
        undo = new ArrayList<>(restoreLamps.stream().filter(s -> s.endsWith("minecraft:air")).toList());
        undo.addAll(restoreGround);
        undo.addAll(restoreLamps.stream().filter(s -> !s.endsWith("minecraft:air")).toList());
        return say(src, "Building " + done.size() + " columns");
    }

    private static BlockPos surface(ClientLevel level, int x, int y, int z) {
        if (!level.hasChunkAt(new BlockPos(x, y, z))) return null;
        for (int dy = 4; dy >= -4; dy--) {
            BlockPos p = new BlockPos(x, y + dy, z);
            BlockState s = level.getBlockState(p);
            if (s.is(BlockTags.LEAVES) || s.is(BlockTags.LOGS)) continue;
            if (!s.getFluidState().isEmpty() || !s.canBeReplaced()) return p;
        }
        return null;
    }

    private static String set(BlockPos p, String block) {
        return "setblock " + p.getX() + " " + p.getY() + " " + p.getZ() + " " + block;
    }
}
