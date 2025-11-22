package me.tleung.oceanWorldGenerator;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.block.data.type.Slab;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.generator.BlockPopulator;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.*;

/**
 * OceanWorldGenerator v2.1-relief-zones (patched)
 * - Advanced seabed shaping + zone-based ecosystems.
 * - Fixes compile errors (EcoParams.clone override & missing slab constants).
 * - Y >= 62: no solid blocks placed.
 */
public final class OceanWorldGenerator extends JavaPlugin {

    static OceanConfig CONFIG;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        CONFIG = OceanConfig.load(getConfig());
        getLogger().info("[OceanWorldGenerator] v2.1-relief-zones loaded. Profile=" + CONFIG.profile);
    }

    @Override
    public ChunkGenerator getDefaultWorldGenerator(String worldName, String id) {
        return new AdvancedReliefGenerator();
    }
}

/* ===================== Configuration Holder ===================== */
class OceanConfig {
    String profile;

    int targetMin, targetMax;
    double globalStretch;

    double ridgeWeight, ridgeSharp;
    double basinWeight, basinNegMult, basinPosMult;
    double edgeWeight;
    double warpStrength;

    boolean adaptiveDetail;
    int minLocalSpread;
    double detailInjectAmount;
    double extremeBoostAmount;

    boolean enableSlabs;
    double slopeSlabThreshold;
    int shallowSlabBand;

    EcoParams globalEco;
    Map<ZoneType, EcoParams> zoneEco = new EnumMap<>(ZoneType.class);

    static OceanConfig load(org.bukkit.configuration.file.FileConfiguration cfg) {
        OceanConfig c = new OceanConfig();
        c.profile = cfg.getString("oceanworld.profile", "balanced");

        c.targetMin = cfg.getInt("oceanworld.target_min", 18);
        c.targetMax = Math.min(cfg.getInt("oceanworld.target_max", 57), 61);
        c.globalStretch = cfg.getDouble("oceanworld.global_stretch", 1.18);

        c.ridgeWeight = cfg.getDouble("oceanworld.ridge_weight", 0.50);
        c.ridgeSharp  = cfg.getDouble("oceanworld.ridge_sharp", 1.30);
        c.basinWeight = cfg.getDouble("oceanworld.basin_weight", 0.42);
        c.basinNegMult= cfg.getDouble("oceanworld.basin_neg_mult", 1.35);
        c.basinPosMult= cfg.getDouble("oceanworld.basin_pos_mult", 0.35);
        c.edgeWeight  = cfg.getDouble("oceanworld.edge_weight", 0.22);

        c.warpStrength= cfg.getDouble("oceanworld.warp_strength", 14.0);

        c.adaptiveDetail     = cfg.getBoolean("oceanworld.enable_adaptive_detail", true);
        c.minLocalSpread     = cfg.getInt("oceanworld.min_local_spread", 4);
        c.detailInjectAmount = cfg.getDouble("oceanworld.detail_inject_amount", 1.0);
        c.extremeBoostAmount = cfg.getDouble("oceanworld.extreme_boost_amount", 0.55);

        c.enableSlabs        = cfg.getBoolean("oceanworld.enable_slabs", true);
        c.slopeSlabThreshold = cfg.getDouble("oceanworld.slope_slab_threshold", 0.25);
        c.shallowSlabBand    = cfg.getInt("oceanworld.shallow_slab_band", 18);

        ConfigurationSection ecoSec = cfg.getConfigurationSection("oceanworld.eco");
        c.globalEco = EcoParams.fromSection(ecoSec, new EcoParams(
                0.045, 0.30, 0.35, 0.003, 0.06, 0.012));

        ConfigurationSection zonesSec = cfg.getConfigurationSection("oceanworld.zones");
        for (ZoneType z : ZoneType.values()) {
            EcoParams base = c.globalEco.copy();
            if (zonesSec != null && zonesSec.isConfigurationSection(z.key())) {
                EcoParams zp = EcoParams.fromSection(zonesSec.getConfigurationSection(z.key()), base);
                c.zoneEco.put(z, zp);
            } else {
                c.zoneEco.put(z, base);
            }
        }
        return c;
    }
}

/* Simple eco parameter container */
class EcoParams {
    double coralClusterChance;
    double kelpBaseChance;
    double seagrassExtraChance;
    double blackSmokerChance;
    double glowPatchChance;
    double shallowPitChance;

    EcoParams(double coral, double kelp, double seagrass, double smoker, double glow, double pit) {
        coralClusterChance = coral;
        kelpBaseChance = kelp;
        seagrassExtraChance = seagrass;
        blackSmokerChance = smoker;
        glowPatchChance = glow;
        shallowPitChance = pit;
    }

    static EcoParams fromSection(ConfigurationSection sec, EcoParams def) {
        if (sec == null) return def.copy();
        return new EcoParams(
                sec.getDouble("coral_cluster_chance", def.coralClusterChance),
                sec.getDouble("kelp_base_chance", def.kelpBaseChance),
                sec.getDouble("seagrass_extra_chance", def.seagrassExtraChance),
                sec.getDouble("black_smoker_chance", def.blackSmokerChance),
                sec.getDouble("glow_patch_chance", def.glowPatchChance),
                sec.getDouble("shallow_pit_chance", def.shallowPitChance)
        );
    }

    EcoParams copy() {
        return new EcoParams(coralClusterChance, kelpBaseChance, seagrassExtraChance,
                blackSmokerChance, glowPatchChance, shallowPitChance);
    }
}

/* Zones */
enum ZoneType {
    TROPICAL, TEMPERATE, COLD, VOLCANIC, ABYSSAL;
    String key() { return name().toLowerCase(); }
}

/* ===================== Generator Core (C 版擴充) ===================== */
class AdvancedReliefGenerator extends ChunkGenerator {

    private static final int SEA_LEVEL = 62;
    private static final int HARD_MIN  = 8;
    private static final int HARD_MAX  = 61;

    // Frequencies reused
    private static final double MACRO_FREQ = 0.00009;
    private static final int    MACRO_OCT  = 3;
    private static final double TERR_FREQ  = 0.00055;
    private static final int    TERR_OCT   = 4;
    private static final double DETAIL_FREQ= 0.0028;
    private static final int    DETAIL_OCT = 3;

    private static final double RIDGE_FREQ = 0.00060;
    private static final int    RIDGE_OCT  = 3;
    private static final double BASIN_FREQ = 0.00038;
    private static final int    BASIN_OCT  = 2;
    private static final double EDGE_FREQ  = 0.0019;
    private static final int    EDGE_OCT   = 2;

    private static final double WARP_FREQ  = 0.0010;
    private static final int    WARP_OCT   = 2;

    // Canyon/Trench/Seamount freq
    private static final double CANYON_FREQ = 0.00062;
    private static final double CANYON_THRESH = -0.80;
    private static final int    CANYON_MIN = 4;
    private static final int    CANYON_EXTRA = 5;

    private static final double TRENCH_FREQ = 0.00055;
    private static final double TRENCH_THRESH = -0.74;
    private static final double TRENCH_MAX_DEPTH = 6.0;

    private static final double SEAMOUNT_FREQ = 0.00055;
    private static final double SEAMOUNT_THRESH= 0.72;
    private static final double SEAMOUNT_MAX_RISE= 5.5;

    // Adaptive detail
    private static final double DETAIL_INJECT_FREQ = 0.0038;
    private static final int    DETAIL_INJECT_OCT  = 3;
    private static final double EXTREME_BOOST_FREQ = 0.0065;
    private static final int    EXTREME_BOOST_OCT  = 2;

    // Slab fractional ranges (missing previously)
    private static final double FRACTION_BOTTOM_MIN = 0.22;
    private static final double FRACTION_BOTTOM_MAX = 0.50;
    private static final double FRACTION_TOP_MIN    = 0.50;
    private static final double FRACTION_TOP_MAX    = 0.86;

    private final ThreadLocal<ProperPerlin> perlinTL = ThreadLocal.withInitial(ProperPerlin::new);

    @Override
    public ChunkData generateChunkData(World world, Random random, int chunkX, int chunkZ, BiomeGrid biomes) {
        OceanConfig C = OceanWorldGenerator.CONFIG;
        ProperPerlin perlin = perlinTL.get();
        perlin.setSeed(world.getSeed());
        ChunkData data = createChunkData(world);

        int minY = world.getMinHeight();
        double[][] finalField = new double[16][16];
        int[][] heights = new int[16][16];

        double chunkMin = Double.POSITIVE_INFINITY;
        double chunkMax = Double.NEGATIVE_INFINITY;

        double warpBaseX = perlin.fbm(chunkX, chunkZ, 0.004, 2) * 1200;
        double warpBaseZ = perlin.fbm(chunkX + 300, chunkZ - 500, 0.004, 2) * 1200;

        // Raw field
        for (int lx=0; lx<16; lx++) {
            for (int lz=0; lz<16; lz++) {
                int wxBase = (chunkX << 4) + lx;
                int wzBase = (chunkZ << 4) + lz;

                double warpDx = perlin.fbm(wxBase, wzBase, WARP_FREQ, WARP_OCT);
                double warpDz = perlin.fbm(wxBase + 4000, wzBase - 2500, WARP_FREQ, WARP_OCT);
                double wx = wxBase + warpDx * C.warpStrength + warpBaseX * 0.01;
                double wz = wzBase + warpDz * C.warpStrength + warpBaseZ * 0.01;

                double macro  = perlin.fbm(wx, wz, MACRO_FREQ, MACRO_OCT);
                double terr   = perlin.fbm(wx + 10000, wz - 5000, TERR_FREQ, TERR_OCT);
                double detail = perlin.fbm(wx - 7777, wz + 3333, DETAIL_FREQ, DETAIL_OCT);

                double ridgeRaw = Math.abs(perlin.fbm(wx, wz, RIDGE_FREQ, RIDGE_OCT));
                double ridgeVal = Math.pow(ridgeRaw, C.ridgeSharp);

                double basinRaw = perlin.fbm(wx, wz, BASIN_FREQ, BASIN_OCT);
                double basinVal = basinRaw * basinRaw * (basinRaw < 0 ? C.basinNegMult : C.basinPosMult);

                double edge     = perlin.fbm(wx, wz, EDGE_FREQ, EDGE_OCT);

                double raw = macro * C.ridgeWeight +
                        terr  * C.basinWeight +
                        detail * 0.15 +
                        ridgeVal * C.ridgeWeight -
                        basinVal * C.basinWeight +
                        edge * C.edgeWeight;

                // Canyon
                double canyon = perlin.fbm(wx, wz, CANYON_FREQ, 1);
                if (canyon < CANYON_THRESH) {
                    double factor = (CANYON_THRESH - canyon) / (CANYON_THRESH - (-1.0));
                    raw -= factor * 0.8;
                }
                // Trench
                double trench = perlin.fbm(wx + 6000, wz - 5500, TRENCH_FREQ, 1);
                if (trench < TRENCH_THRESH) {
                    double factor = (TRENCH_THRESH - trench) / (TRENCH_THRESH - (-1.0));
                    raw -= factor * 1.0;
                }
                // Seamount
                double sm = perlin.fbm(wx, wz, SEAMOUNT_FREQ, 1);
                if (sm > SEAMOUNT_THRESH) {
                    double factor = (sm - SEAMOUNT_THRESH)/(1.0 - SEAMOUNT_THRESH);
                    raw += factor * SEAMOUNT_MAX_RISE / (C.targetMax - C.targetMin);
                }

                raw *= C.globalStretch;
                if (raw > 1) raw = 1;
                if (raw < -1) raw = -1;

                finalField[lx][lz] = raw;
                chunkMin = Math.min(chunkMin, raw);
                chunkMax = Math.max(chunkMax, raw);
            }
        }

        double spreadEstimate = (chunkMax - chunkMin) * (C.targetMax - C.targetMin)/2.0;
        boolean inject = C.adaptiveDetail && spreadEstimate < C.minLocalSpread;

        if (inject) {
            for (int lx=0; lx<16; lx++) {
                for (int lz=0; lz<16; lz++) {
                    int wx = (chunkX << 4) + lx;
                    int wz = (chunkZ << 4) + lz;
                    double d1 = perlin.fbm(wx * 1.5, wz * 1.5, DETAIL_INJECT_FREQ, DETAIL_INJECT_OCT);
                    double v = finalField[lx][lz] + d1 * C.detailInjectAmount;
                    if (C.extremeBoostAmount > 0) {
                        double d2 = perlin.fbm(wx * 2.4 + 5000, wz * 2.4 - 7000, EXTREME_BOOST_FREQ, EXTREME_BOOST_OCT);
                        v += d2 * C.extremeBoostAmount;
                    }
                    if (v > 1) v = 1;
                    if (v < -1) v = -1;
                    finalField[lx][lz] = v;
                }
            }
        }

        // Map to heights
        for (int lx=0; lx<16; lx++) {
            for (int lz=0; lz<16; lz++) {
                double v = finalField[lx][lz];
                double mapped = C.targetMin + (v + 1)*0.5*(C.targetMax - C.targetMin);
                if (mapped < HARD_MIN) mapped = HARD_MIN;
                if (mapped > HARD_MAX) mapped = HARD_MAX;
                heights[lx][lz] = (int)Math.round(mapped);
            }
        }

        // Bedrock base
        for (int lx=0; lx<16; lx++)
            for (int lz=0; lz<16; lz++)
                data.setBlock(lx, minY, lz, Material.BEDROCK);

        // Write columns
        for (int lx=0; lx<16; lx++) {
            for (int lz=0; lz<16; lz++) {
                int seabedY = heights[lx][lz];
                double exact = C.targetMin + (finalField[lx][lz] + 1)*0.5*(C.targetMax - C.targetMin);

                for (int y=minY+1; y<=Math.max(minY+1, seabedY-1); y++) {
                    data.setBlock(lx, y, lz, (y<=5)?Material.DEEPSLATE:Material.STONE);
                }

                int wx = (chunkX<<4)+lx;
                int wz = (chunkZ<<4)+lz;
                Material topMat = chooseTopMaterial(world.getSeed(), wx, wz, seabedY);

                double frac = exact - seabedY;
                double slope = localSlope(heights, lx, lz);
                int depthToSea = SEA_LEVEL - seabedY;

                boolean useSlab = C.enableSlabs &&
                        depthToSea >= 0 &&
                        depthToSea <= C.shallowSlabBand &&
                        slope < C.slopeSlabThreshold &&
                        (inBand(frac, FRACTION_BOTTOM_MIN, FRACTION_BOTTOM_MAX) ||
                                inBand(frac, FRACTION_TOP_MIN, FRACTION_TOP_MAX));

                if (useSlab) {
                    Slab.Type type = inBand(frac, FRACTION_BOTTOM_MIN, FRACTION_BOTTOM_MAX) ? Slab.Type.BOTTOM : Slab.Type.TOP;
                    BlockData bd = makeWaterloggedSlab(mapSlab(topMat), type, true);
                    if (bd != null) data.setBlock(lx, seabedY, lz, bd);
                    else data.setBlock(lx, seabedY, lz, topMat);
                } else {
                    data.setBlock(lx, seabedY, lz, topMat);
                }

                for (int y=seabedY+1; y<=SEA_LEVEL; y++)
                    data.setBlock(lx, y, lz, Material.WATER);
            }
        }

        return data;
    }

    @Override
    public List<BlockPopulator> getDefaultPopulators(World world) {
        return Collections.singletonList(new ZoneUnderwaterPopulator(SEA_LEVEL));
    }

    @Override public boolean shouldGenerateNoise(){return false;}
    @Override public boolean shouldGenerateSurface(){return false;}
    @Override public boolean shouldGenerateBedrock(){return false;}
    @Override public boolean shouldGenerateCaves(){return false;}
    @Override public boolean shouldGenerateDecorations(){return true;}
    @Override public boolean shouldGenerateMobs(){return true;}
    @Override public boolean shouldGenerateStructures(){return false;}

    @Override
    public Location getFixedSpawnLocation(World world, Random random) {
        return new Location(world, 0.5, SEA_LEVEL+1, 0.5);
    }

    private double localSlope(int[][] ih,int x,int z){
        int center=ih[x][z];
        double sum=0; int n=0;
        for(int dx=-1;dx<=1;dx++)
            for(int dz=-1;dz<=1;dz++){
                if(dx==0&&dz==0)continue;
                int nx=x+dx,nz=z+dz;
                if(nx<0||nx>=16||nz<0||nz>=16)continue;
                sum+=Math.abs(ih[nx][nz]-center); n++;
            }
        return n==0?0:(sum/n)/3.0;
    }

    private boolean inBand(double v,double a,double b){ return v>=a && v<b; }

    private Material chooseTopMaterial(long seed,int wx,int wz,int topY){
        if (topY >= 22) {
            double surf = simpleNoise(seed, wx, wz, 0.05);
            return (surf > 0.18)?Material.GRAVEL:Material.SAND;
        } else {
            double clay = simpleNoise(seed+12345, wx, topY, 0.017);
            if (clay < -0.38) return Material.CLAY;
            return Material.STONE;
        }
    }

    private Material mapSlab(Material top){
        return switch (top) {
            case SAND -> Material.SANDSTONE_SLAB;
            case GRAVEL, STONE -> Material.STONE_SLAB;
            case CLAY -> Material.SMOOTH_STONE_SLAB;
            case DEEPSLATE -> Material.POLISHED_DEEPSLATE_SLAB;
            default -> Material.SMOOTH_STONE_SLAB;
        };
    }

    private BlockData makeWaterloggedSlab(Material slabMat, Slab.Type type, boolean water){
        try {
            BlockData bd = slabMat.createBlockData();
            if (bd instanceof Slab s) s.setType(type);
            if (bd instanceof Waterlogged w) w.setWaterlogged(water);
            return bd;
        } catch(Throwable t){ return null; }
    }

    private double simpleNoise(long seed,int x,int zOrY,double freq){
        long h = seed ^ (x*0x9E3779B97F4A7C15L) ^ (zOrY*0xC2B2AE3D27D4EB4FL);
        h ^= (h>>>33); h*=0xFF51AFD7ED558CCDL; h^=(h>>>29);
        Random r=new Random(h);
        double a=r.nextDouble()*2-1;
        double trig=Math.sin(x*freq*Math.PI*2)*Math.cos(zOrY*freq*Math.PI*2);
        return a*0.6 + trig*0.4;
    }
}

/* ===================== Zone-based Underwater Populator ===================== */
class ZoneUnderwaterPopulator extends BlockPopulator {
    private final int seaLevel;

    ZoneUnderwaterPopulator(int seaLevel){ this.seaLevel = seaLevel; }

    private static final double TEMP_FREQ     = 0.00018;
    private static final int    TEMP_OCT      = 3;
    private static final double TECTONIC_FREQ = 0.00042;
    private static final int    TECTONIC_OCT  = 3;
    private static final double VOLCANIC_THRESHOLD = 0.55;
    private static final int    ABYSSAL_DEPTH = 26; // seabed below this => abyssal

    private final ThreadLocal<ProperPerlin> perlinTL = ThreadLocal.withInitial(ProperPerlin::new);

    @Override
    public void populate(World world, Random random, Chunk chunk) {
        ProperPerlin perlin = perlinTL.get();
        perlin.setSeed(world.getSeed());
        OceanConfig C = OceanWorldGenerator.CONFIG;

        int[][] seabed = new int[16][16];
        for(int x=0;x<16;x++)
            for(int z=0;z<16;z++)
                seabed[x][z] = findSeabed(chunk,x,z);

        ZoneType[][] zones = new ZoneType[16][16];
        for(int x=0;x<16;x++){
            for(int z=0;z<16;z++){
                int y = seabed[x][z];
                if (y < 0) {
                    zones[x][z] = ZoneType.TEMPERATE;
                    continue;
                }
                int wx = chunk.getX()*16 + x;
                int wz = chunk.getZ()*16 + z;
                double tempNoise = perlin.fbm(wx, wz, TEMP_FREQ, TEMP_OCT);
                double tectonicNoise = perlin.fbm(wx + 8000, wz - 4000, TECTONIC_FREQ, TECTONIC_OCT);

                ZoneType zone;
                if (tectonicNoise > VOLCANIC_THRESHOLD) {
                    zone = ZoneType.VOLCANIC;
                } else if (y < ABYSSAL_DEPTH) {
                    zone = ZoneType.ABYSSAL;
                } else if (tempNoise > 0.35) {
                    zone = ZoneType.TROPICAL;
                } else if (tempNoise > -0.15) {
                    zone = ZoneType.TEMPERATE;
                } else {
                    zone = ZoneType.COLD;
                }
                zones[x][z] = zone;
            }
        }

        for(int x=0;x<16;x++){
            for(int z=0;z<16;z++){
                int y = seabed[x][z];
                if(y < 0 || y >= seaLevel) continue;

                ZoneType zone = zones[x][z];
                EcoParams eco = C.zoneEco.getOrDefault(zone, C.globalEco);

                Block top = chunk.getBlock(x,y,z);
                Block waterAbove = (y+1 <= seaLevel)?chunk.getBlock(x,y+1,z):null;
                if (waterAbove == null || waterAbove.getType() != Material.WATER) continue;

                if (top.getType()==Material.SAND || top.getType()==Material.GRAVEL || top.getType()==Material.STONE) {
                    double mask = maskNoise(world.getSeed(), chunk.getX(), chunk.getZ(), x, z);
                    double kelpFactor = eco.kelpBaseChance;
                    if (zone == ZoneType.COLD) kelpFactor *= 1.3;
                    if (zone == ZoneType.ABYSSAL) kelpFactor *= 0.5;
                    if (mask > 0.65 && random.nextDouble() < kelpFactor) {
                        growKelp(chunk, random, x, y+1, z, zone);
                    } else if (mask > 0.35 && random.nextDouble() < eco.seagrassExtraChance) {
                        waterAbove.setType(Material.SEAGRASS,false);
                    }
                }

                if (top.getType()==Material.SAND &&
                        waterAbove.getType()==Material.WATER &&
                        zone != ZoneType.COLD &&
                        zone != ZoneType.ABYSSAL &&
                        random.nextDouble() < eco.coralClusterChance &&
                        isLocalFlat(seabed,x,z,y,2)) {
                    spawnCoralCluster(chunk, random, x, y+1, z, zone);
                }

                if (zone == ZoneType.VOLCANIC && random.nextDouble() < (eco.blackSmokerChance * 0.5)) {
                    spawnBasaltSpire(chunk, random, x, y, z);
                }

                double smokerChance = eco.blackSmokerChance *
                        (zone == ZoneType.VOLCANIC ? 1.8 : zone == ZoneType.ABYSSAL ? 1.4 : 1.0);
                if (y < 30 && random.nextDouble() < smokerChance) {
                    spawnBlackSmoker(chunk, random, x, y, z, zone);
                }

                double glowChance = eco.glowPatchChance *
                        (zone == ZoneType.ABYSSAL ? 1.6 : zone == ZoneType.VOLCANIC ? 1.2 : 1.0);
                if (y < 30 && random.nextDouble() < glowChance) {
                    top.setType(Material.GLOW_LICHEN,false);
                    if (random.nextDouble()<0.5) {
                        waterAbove.setType(Material.SEA_PICKLE,false);
                    }
                }

                if (zone == ZoneType.ABYSSAL && random.nextDouble() < 0.02 && top.getType().isSolid()) {
                    Block w = chunk.getBlock(x, y+1, z);
                    if (w.getType()==Material.WATER) {
                        Material[] deadBlocks = {
                                Material.DEAD_BRAIN_CORAL_BLOCK, Material.DEAD_BUBBLE_CORAL_BLOCK,
                                Material.DEAD_HORN_CORAL_BLOCK, Material.DEAD_TUBE_CORAL_BLOCK
                        };
                        w.setType(deadBlocks[random.nextInt(deadBlocks.length)], false);
                    }
                }

                double pitChance = eco.shallowPitChance *
                        (zone == ZoneType.ABYSSAL ? 1.3 : zone == ZoneType.VOLCANIC ? 1.2 : 1.0);
                if (y >=25 && y <=45 && random.nextDouble() < pitChance) {
                    carveShallowPit(chunk, random, x, y, z);
                }
            }
        }
    }

    private int findSeabed(Chunk chunk,int x,int z){
        for(int y=seaLevel-1;y>=5;y--){
            Material m=chunk.getBlock(x,y,z).getType();
            if(m.isSolid() && m!=Material.BEDROCK) return y;
        }
        return -1;
    }

    private boolean isLocalFlat(int[][] h,int x,int z,int centerY,int radius){
        int diff=0,c=0;
        for(int dx=-radius;dx<=radius;dx++)
            for(int dz=-radius;dz<=radius;dz++){
                if(dx==0&&dz==0) continue;
                int nx=x+dx,nz=z+dz;
                if(nx<0||nx>=16||nz<0||nz>=16) continue;
                int ny=h[nx][nz];
                if(ny<0) continue;
                diff+=Math.abs(ny-centerY); c++;
            }
        return c!=0 && (diff/(double)c) <= 2.4;
    }

    private void spawnCoralCluster(Chunk chunk, Random r,int x,int y,int z, ZoneType zone){
        Material[] coralBlocks = {
                Material.BRAIN_CORAL_BLOCK,Material.BUBBLE_CORAL_BLOCK,
                Material.HORN_CORAL_BLOCK,Material.TUBE_CORAL_BLOCK,Material.FIRE_CORAL_BLOCK
        };
        Material[] corals = {
                Material.BRAIN_CORAL,Material.BUBBLE_CORAL,
                Material.HORN_CORAL,Material.TUBE_CORAL,Material.FIRE_CORAL
        };
        int radius = zone == ZoneType.TROPICAL ? 3 + r.nextInt(2) : 2 + r.nextInt(2);
        for(int dx=-radius;dx<=radius;dx++)
            for(int dz=-radius;dz<=radius;dz++){
                int xx=x+dx, zz=z+dz;
                if(xx<0||xx>15||zz<0||zz>15) continue;
                if(Math.sqrt(dx*dx+dz*dz) <= radius+0.25){
                    Block base=chunk.getBlock(xx,y-1,zz);
                    Block water=chunk.getBlock(xx,y,zz);
                    if(base.getType()==Material.SAND && water.getType()==Material.WATER){
                        if(r.nextDouble()<0.65){
                            water.setType(coralBlocks[r.nextInt(coralBlocks.length)],false);
                            if(r.nextDouble()<0.4 && y+1<=seaLevel){
                                Block above=chunk.getBlock(xx,y+1,zz);
                                if(above.getType()==Material.WATER)
                                    above.setType(corals[r.nextInt(corals.length)],false);
                            }
                        } else if(r.nextDouble()<0.20){
                            water.setType(Material.SEA_PICKLE,false);
                        }
                        if(zone==ZoneType.TROPICAL && r.nextDouble()<0.08 && y+1<=seaLevel){
                            Block above=chunk.getBlock(xx,y+1,zz);
                            if(above.getType()==Material.WATER)
                                above.setType(Material.SEA_LANTERN,false);
                        }
                    }
                }
            }
    }

    private void growKelp(Chunk chunk, Random r,int x,int y,int z, ZoneType zone){
        int h = 4 + r.nextInt(zone == ZoneType.COLD ? 10 : 7);
        for(int i=0;i<h;i++){
            int ty=y+i;
            if(ty > seaLevel-1) break;
            Block b=chunk.getBlock(x,ty,z);
            if(b.getType()==Material.WATER)
                b.setType(i==h-1?Material.KELP:Material.KELP_PLANT,false);
            else break;
        }
    }

    private void spawnBasaltSpire(Chunk chunk, Random r,int x,int y,int z){
        int height=2 + r.nextInt(4);
        for(int i=0;i<height;i++){
            Block b = chunk.getBlock(x, y+i, z);
            if(b.getType()==Material.WATER || b.getType()==Material.STONE || b.getType()==Material.DEEPSLATE)
                b.setType(i==0 ? Material.BASALT : (r.nextDouble()<0.25 ? Material.MAGMA_BLOCK : Material.BASALT), false);
        }
    }

    private void spawnBlackSmoker(Chunk chunk, Random r,int x,int y,int z, ZoneType zone){
        int height = 2 + r.nextInt(zone == ZoneType.VOLCANIC ? 3 : 2);
        for(int i=0;i<height;i++){
            chunk.getBlock(x,y+i,z).setType(i==0?Material.MAGMA_BLOCK:Material.BASALT,false);
        }
        int topY = y+height;
        if(topY<=seaLevel && chunk.getBlock(x,topY,z).getType()==Material.WATER)
            chunk.getBlock(x,topY,z).setType(Material.BUBBLE_COLUMN,false);
    }

    private void carveShallowPit(Chunk chunk, Random r,int x,int y,int z){
        int radius=1+r.nextInt(2);
        for(int dx=-radius;dx<=radius;dx++)
            for(int dz=-radius;dz<=radius;dz++){
                int xx=x+dx, zz=z+dz;
                if(xx<0||xx>15||zz<0||zz>15) continue;
                if(dx*dx+dz*dz <= radius*radius){
                    Block top=chunk.getBlock(xx,y,zz);
                    if(top.getType().isSolid()){
                        top.setType(Material.WATER,false);
                        Block under=chunk.getBlock(xx,y-1,zz);
                        if(under.getType().isSolid() && r.nextDouble()<0.20)
                            under.setType(Material.CLAY,false);
                    }
                }
            }
    }

    private double maskNoise(long seed,int chunkX,int chunkZ,int x,int z){
        int wx = chunkX*16 + x;
        int wz = chunkZ*16 + z;
        long h=seed ^ (wx*341873128712L) ^ (wz*132897987541L);
        h ^= (h>>>29);
        Random rr=new Random(h);
        double a=rr.nextDouble();
        double trig=Math.sin((wx+a)*0.15)*Math.cos((wz-a)*0.17);
        return (trig*0.5+0.5)*0.6 + a*0.4;
    }
}

/* Proper 2D Perlin */
class ProperPerlin {
    private long seed;
    void setSeed(long s){ this.seed = s; }

    double fbm(double x,double z,double freq,int oct){
        double total=0,amp=1,maxAmp=0,f=freq;
        for(int i=0;i<oct;i++){
            total += perlin(x*f, z*f, seed + i*424243L)*amp;
            maxAmp+=amp;
            amp *= 0.55;
            f *= 2.05;
        }
        return total/maxAmp;
    }

    double perlin(double x,double z,long permSeed){
        int X=fastFloor(x), Z=fastFloor(z);
        double xf=x-X, zf=z-Z;
        int X1=X+1, Z1=Z+1;
        double u=fade(xf), v=fade(zf);
        int aa=hash(X,Z,permSeed);
        int ab=hash(X,Z1,permSeed);
        int ba=hash(X1,Z,permSeed);
        int bb=hash(X1,Z1,permSeed);
        double[] gAA=gradient(aa);
        double[] gAB=gradient(ab);
        double[] gBA=gradient(ba);
        double[] gBB=gradient(bb);
        double x1=dot(gAA, xf, zf);
        double x2=dot(gBA, xf-1, zf);
        double y1=lerp(x1,x2,u);
        double x3=dot(gAB, xf, zf-1);
        double x4=dot(gBB, xf-1, zf-1);
        double y2=lerp(x3,x4,u);
        return lerp(y1,y2,v);
    }

    private int fastFloor(double d){ return d>=0?(int)d:(int)d-1; }
    private double fade(double t){ return t*t*t*(t*(t*6-15)+10); }
    private int hash(int x,int z,long seed){
        long h=seed;
        h ^= x*0x9E3779B97F4A7C15L;
        h ^= z*0xC2B2AE3D27D4EB4FL;
        h ^= (h>>>33);
        h *= 0xFF51AFD7ED558CCDL;
        h ^= (h>>>29);
        return (int)(h & 0xFFFF);
    }
    private double[] gradient(int h){
        return switch (h & 7){
            case 0 -> new double[]{1,0};
            case 1 -> new double[]{-1,0};
            case 2 -> new double[]{0,1};
            case 3 -> new double[]{0,-1};
            case 4 -> new double[]{1,1};
            case 5 -> new double[]{-1,1};
            case 6 -> new double[]{1,-1};
            default -> new double[]{-1,-1};
        };
    }
    private double dot(double[] g,double x,double z){ return g[0]*x + g[1]*z; }
    private double lerp(double a,double b,double t){ return a + (b - a)*t; }
}