package me.tleung.oceanWorldGenerator;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.World.Environment;
import org.bukkit.generator.BlockPopulator;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;
import org.bukkit.Location;
import org.bukkit.Chunk;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 改寫自 acidisland 的 ChunkGeneratorWorld：
 *  - 主世界：填充水到 SEA_LEVEL，海床採可控簡單深度 (floorDepth)，不生成海面以上方塊
 *  - Nether：可選簡化天花板生成（Bedrock + Netherrack + Glowstone blob）
 *
 * 支援 Paper/Spigot 1.21.x
 */
public class AcidStyleChunkGeneratorWorld extends ChunkGenerator {

    // ======= 可調參數 =======
    private static final int SEA_LEVEL = 62;
    private static final int FLOOR_MIN = 8;          // 最低海床
    private static final int FLOOR_MAX = 40;         // 最高海床（嚴禁超過 SEA_LEVEL - 1）
    private static final boolean ENABLE_NETHER_ROOF = true;
    private static final int NETHER_ROOF_START = 123; // 以高度 0~255 來看，頂層起始（一般世界高度 256）
    private static final int NETHER_THICKNESS = 4;    // Bedrock + Netherrack 過渡層數
    private static final long DECOR_RANDOM_SALT = 9876543212345L;

    // 主世界海床噪音強度控制
    private static final double BASE_FREQ = 0.0009;
    private static final int BASE_OCTAVES = 3;

    // ======= 噪音生成器（簡化） =======
    private final ThreadLocal<SimpleNoise> noiseTL =
            ThreadLocal.withInitial(SimpleNoise::new);

    @Override
    public void generateNoise(WorldInfo worldInfo, Random random, int chunkX, int chunkZ, ChunkData chunkData) {
        if (worldInfo.getEnvironment() == Environment.NETHER) {
            generateNether(worldInfo, random, chunkX, chunkZ, chunkData);
        } else {
            generateOverworldOcean(worldInfo, random, chunkX, chunkZ, chunkData);
        }
    }

    private void generateOverworldOcean(WorldInfo info, Random rnd, int chunkX, int chunkZ, ChunkData data) {
        SimpleNoise noise = noiseTL.get();
        noise.setSeed(info.getSeed());

        for (int lx = 0; lx < 16; lx++) {
            for (int lz = 0; lz < 16; lz++) {
                int worldX = chunkX * 16 + lx;
                int worldZ = chunkZ * 16 + lz;

                // 海床高度（使用簡單 fBm 控制）
                double n = 0;
                double freq = BASE_FREQ;
                double amp = 12;
                double totalAmp = 0;
                for (int o = 0; o < BASE_OCTAVES; o++) {
                    double val = noise.perlin(worldX * freq, worldZ * freq);
                    n += val * amp;
                    totalAmp += amp;
                    freq *= 2.1;
                    amp *= 0.55;
                }
                n /= (totalAmp == 0 ? 1 : totalAmp);

                // 映射到海床高度範圍
                double floor = lerp(FLOOR_MIN, FLOOR_MAX, (n + 1) / 2.0);
                int seabedY = (int)Math.round(floor);
                if (seabedY >= SEA_LEVEL) seabedY = SEA_LEVEL - 1;
                if (seabedY < FLOOR_MIN) seabedY = FLOOR_MIN;

                // 填海床（材質簡化：下層 DEEPSLATE，中層 STONE，頂層 SAND/GRAVEL）
                for (int y = info.getMinHeight(); y <= seabedY; y++) {
                    Material mat;
                    if (y <= 5) {
                        mat = Material.DEEPSLATE;
                    } else if (y >= seabedY - 1) {
                        // 頂層隨機砂/礫
                        mat = (noise.hash(worldX, y, worldZ) % 7 == 0) ? Material.GRAVEL : Material.SAND;
                    } else {
                        mat = Material.STONE;
                    }
                    data.setBlock(lx, y, lz, mat);
                }

                // 填水到海面
                for (int y = seabedY + 1; y <= SEA_LEVEL; y++) {
                    data.setBlock(lx, y, lz, Material.WATER);
                }
                // y > SEA_LEVEL 不生成任何方塊
            }
        }
    }

    private void generateNether(WorldInfo info, Random rnd, int chunkX, int chunkZ, ChunkData data) {
        if (!ENABLE_NETHER_ROOF) return;

        int maxY = info.getMaxHeight() - 1;
        int roofBase = Math.min(NETHER_ROOF_START, maxY - 5);

        // 頂層：Bedrock
        for (int lx = 0; lx < 16; lx++) {
            for (int lz = 0; lz < 16; lz++) {
                data.setBlock(lx, maxY, lz, Material.BEDROCK);
                // 下幾層混合
                for (int layer = 1; layer <= NETHER_THICKNESS; layer++) {
                    int y = maxY - layer;
                    double r = rnd.nextDouble();
                    if (r < 0.45) {
                        data.setBlock(lx, y, lz, Material.BEDROCK);
                    } else {
                        data.setBlock(lx, y, lz, Material.NETHERRACK);
                    }
                }
                // Glowstone blob 機率
                int glowY = roofBase;
                if (rnd.nextDouble() < 0.08) {
                    int blob = 1 + rnd.nextInt(3);
                    for (int i = 0; i < blob; i++) {
                        int gx = lx + rnd.nextInt(2);
                        int gz = lz + rnd.nextInt(2);
                        if (gx < 16 && gz < 16) {
                            data.setBlock(gx, glowY - i, gz, Material.GLOWSTONE);
                        }
                    }
                } else {
                    data.setBlock(lx, glowY, lz, Material.AIR);
                }
            }
        }
    }

    @Override
    public boolean canSpawn(World world, int x, int z) {
        // 主世界任何地方都允許出生 (出生點控制放在插件邏輯)
        return true;
    }

    @Override
    public Location getFixedSpawnLocation(World world, Random random) {
        // 主世界出生：直接水面上
        if (world.getEnvironment() == Environment.NORMAL) {
            return new Location(world, 0.5, SEA_LEVEL + 1, 0.5);
        } else if (world.getEnvironment() == Environment.NETHER) {
            // Nether：避免頂層 void，放中間略低
            int y = Math.min(world.getMaxHeight() - 20, NETHER_ROOF_START - 10);
            return new Location(world, 0.5, y, 0.5);
        }
        return null;
    }

    @Override
    public List<BlockPopulator> getDefaultPopulators(World world) {
        // 可以在此加裝飾 populator，目前返回空
        return new ArrayList<>();
    }

    // ====== 工具方法 ======
    private double lerp(double a, double b, double t) { return a + (b - a) * t; }

    // ====== 簡單噪音類（替代 PerlinOctaveGenerator 避免 deprecated） ======
    private static class SimpleNoise {
        private long seed;
        void setSeed(long s){ this.seed = s; }

        double perlin(double x, double z) {
            // 極簡梯度噪音 2D
            int x0 = fastFloor(x);
            int z0 = fastFloor(z);
            int x1 = x0 + 1;
            int z1 = z0 + 1;

            double sx = x - x0;
            double sz = z - z0;

            double u = fade(sx);
            double v = fade(sz);

            double g00 = grad(x0, z0);
            double g10 = grad(x1, z0);
            double g01 = grad(x0, z1);
            double g11 = grad(x1, z1);

            double n00 = dot(g00, sx, sz);
            double n10 = dot(g10, sx - 1, sz);
            double n01 = dot(g01, sx, sz - 1);
            double n11 = dot(g11, sx - 1, sz - 1);

            double ix0 = lerp(n00, n10, u);
            double ix1 = lerp(n01, n11, u);
            return lerp(ix0, ix1, v); // 約在 [-1,1]
        }

        long hash(int x, int y, int z) {
            long h = seed;
            h ^= x * 0x9E3779B97F4A7C15L;
            h ^= y * 0xC2B2AE3D27D4EB4FL;
            h ^= z * 0x165667B19E3779F9L;
            h ^= (h >>> 27);
            h *= 0x94D049BB133111EBL;
            h ^= (h >>> 31);
            return h;
        }

        private double grad(int gx, int gz) {
            Random r = new Random(hash(gx, 0, gz));
            // 用 2D 向量模擬梯度，簡化只用一維
            return r.nextDouble() * 2 - 1;
        }

        private double dot(double g, double dx, double dz) {
            return g * (dx + dz); // 簡化
        }

        private int fastFloor(double d){ return d >= 0 ? (int)d : (int)d - 1; }
        private double fade(double t){ return t * t * t * (t * (t * 6 - 15) + 10); }
        private double lerp(double a,double b,double t){ return a + (b - a)*t; }
    }
}