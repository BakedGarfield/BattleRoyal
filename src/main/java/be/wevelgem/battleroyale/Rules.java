package be.wevelgem.battleroyale;

import java.util.*;

/** Pure Java rules: same grouping for inventory and nested containers. */
public final class Rules {
    private Rules() {}
    public static final class Config {
        public String arenaDimension = "wevelgembattle:arena";
        public double centerX = 0, centerZ = 0;
        public int radius = 48, finalRadius = 12, shrinkAfterSeconds = 90, shrinkSeconds = 180;
        public int spawnHeight = 115, minPlayers = 2, maxPlayers = 16, countdownSeconds = 90;
        public int maxDropSeconds = 45;
        public String joinDimension = "minecraft:overworld";
        public Integer joinX = null, joinY = null, joinZ = null;
        public Set<String> forbidden = new LinkedHashSet<>(List.of("minecraft:ender_chest", "minecraft:elytra", "minecraft:breeze_rod"));
        public Map<String,Integer> limits = new LinkedHashMap<>();
        public Config() {
            limits.put("golden_apples", 2); limits.put("diamond_apples", 64);
            limits.put("shulker_boxes", 2); limits.put("minecraft:wind_charge", 64);
            limits.put("minecraft:experience_bottle", 64); limits.put("minecraft:totem_of_undying", 1);
            limits.put("minecraft:cobweb", 64);
        }
        public Set<String> diamondAppleIds = new LinkedHashSet<>(List.of("*:diamond_apple"));
        // Destructive and persistent actions are restricted in the arena, not at entry.
        public Set<String> arenaBlockedUse = new LinkedHashSet<>(List.of("minecraft:flint_and_steel", "minecraft:fire_charge", "minecraft:water_bucket", "minecraft:lava_bucket", "minecraft:powder_snow_bucket", "minecraft:bucket", "minecraft:end_crystal", "minecraft:tnt", "minecraft:respawn_anchor", "minecraft:chorus_fruit", "minecraft:ender_eye"));
        public void validate() {
            if (arenaDimension == null || arenaDimension.equals("minecraft:overworld") || arenaDimension.equals("minecraft:the_nether") || arenaDimension.equals("minecraft:the_end")) throw new IllegalArgumentException("Use a separate arena dimension");
            if (!Double.isFinite(centerX) || !Double.isFinite(centerZ) || Math.abs(centerX)>29000000 || Math.abs(centerZ)>29000000 || radius<16 || radius>96 || finalRadius<4 || finalRadius>radius || minPlayers<2 || maxPlayers<minPlayers || maxPlayers>64 || countdownSeconds<3 || countdownSeconds>300 || maxDropSeconds<10 || maxDropSeconds>180 || shrinkAfterSeconds<0 || shrinkSeconds<1) throw new IllegalArgumentException("Invalid arena/countdown configuration");
            if (forbidden==null || limits==null || diamondAppleIds==null || arenaBlockedUse==null || limits.values().stream().anyMatch(x->x==null||x<0)) throw new IllegalArgumentException("Invalid item rules");
        }
    }
    public static boolean matches(String id, String pattern) {
        return id.equals(pattern) || (pattern.startsWith("*:") && id.endsWith(pattern.substring(1)));
    }
    public static boolean shulker(String id) { return id.equals("minecraft:shulker_box") || (id.startsWith("minecraft:") && id.endsWith("_shulker_box")); }
    public static String group(String id, Config c) {
        if (c.diamondAppleIds.stream().anyMatch(x->matches(id,x))) return "diamond_apples";
        if (id.equals("minecraft:golden_apple") || id.equals("minecraft:enchanted_golden_apple")) return "golden_apples";
        if (shulker(id)) return "shulker_boxes";
        return id;
    }
    public static final class Totals {
        final Map<String,Long> groups = new LinkedHashMap<>();
        final Map<String,Long> banned = new LinkedHashMap<>();
        public void add(String id,long count,Config c) {
            groups.merge(group(id,c),count,Math::addExact);
            if(c.forbidden.stream().anyMatch(x->matches(id,x))) banned.merge(id,count,Math::addExact);
        }
        public List<String> violations(Config c) {
            List<String> out=new ArrayList<>();
            banned.forEach((id,n)->out.add(id+": verboden ("+n+" aanwezig)"));
            c.limits.forEach((id,max)-> { long n=groups.getOrDefault(id,0L); if(n>max) out.add(id+": "+n+" / "+max+" ("+(n-max)+" te veel)"); });
            return out;
        }
    }
}
