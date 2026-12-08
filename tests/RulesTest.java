package be.wevelgem.battleroyale;

public final class RulesTest {
    public static void main(String[] args) {
        Rules.Config c=new Rules.Config();c.validate();
        if(c.countdownSeconds!=90)throw new AssertionError("Expected 90-second countdown");
        Rules.Totals ok=new Rules.Totals();
        ok.add("minecraft:golden_apple",1,c);ok.add("minecraft:enchanted_golden_apple",1,c);
        ok.add("minecraft:shulker_box",1,c);ok.add("minecraft:blue_shulker_box",1,c);
        ok.add("minecraft:wind_charge",32,c);ok.add("minecraft:wind_charge",32,c);
        ok.add("my_mod:diamond_apple",64,c);ok.add("minecraft:experience_bottle",64,c);
        ok.add("minecraft:totem_of_undying",1,c);ok.add("minecraft:cobweb",64,c);
        if(!ok.violations(c).isEmpty())throw new AssertionError(ok.violations(c));
        Rules.Totals bad=new Rules.Totals();
        bad.add("minecraft:golden_apple",2,c);bad.add("minecraft:enchanted_golden_apple",1,c);
        bad.add("minecraft:red_shulker_box",2,c);bad.add("minecraft:blue_shulker_box",1,c);
        bad.add("minecraft:wind_charge",40,c);bad.add("minecraft:wind_charge",30,c);
        bad.add("minecraft:elytra",1,c);bad.add("minecraft:ender_chest",1,c);bad.add("minecraft:breeze_rod",3,c);
        bad.add("my_mod:diamond_apple",65,c);bad.add("minecraft:totem_of_undying",2,c);
        bad.add("minecraft:experience_bottle",65,c);bad.add("minecraft:cobweb",65,c);
        var v=bad.violations(c);if(v.size()!=10)throw new AssertionError(v);
        if(v.stream().noneMatch(s->s.contains("70 / 64 (6 te veel)")))throw new AssertionError(v);
        System.out.println("PASS: all entry limits, forbidden items, shared shulker/apple counts and custom diamond apple pattern");
    }
}
