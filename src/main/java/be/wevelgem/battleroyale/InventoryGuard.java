package be.wevelgem.battleroyale;

import java.util.*;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

final class InventoryGuard {
    static String id(ItemStack stack) { return stack.isEmpty()?"minecraft:air":BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(); }
    static List<String> check(ServerPlayer player, Rules.Config config) {
        Rules.Totals totals = new Rules.Totals();
        int[] budget = {10000};
        try {
            var inv=player.getInventory();
            for(int i=0;i<inv.getContainerSize();i++) scan(inv.getItem(i),1,0,budget,totals,config);
            return totals.violations(config);
        } catch(RuntimeException e) { return List.of("Inventaris kan niet veilig gecontroleerd worden: "+e.getMessage()); }
    }
    // Container items can have a count > 1 in modded data. Multiply their contents as well.
    private static void scan(ItemStack stack,long parent,int depth,int[] budget,Rules.Totals totals,Rules.Config config) {
        if(stack.isEmpty()) return;
        if(depth>32 || --budget[0]<0) throw new IllegalArgumentException("te veel geneste items");
        long n=Math.multiplyExact(parent,stack.getCount());
        totals.add(id(stack),n,config);
        var container=stack.get(DataComponents.CONTAINER);
        if(container!=null) container.itemCopies().forEach(x->scan(x,n,depth+1,budget,totals,config));
        var bundle=stack.get(DataComponents.BUNDLE_CONTENTS);
        if(bundle!=null) bundle.itemCopies().forEach(x->scan(x,n,depth+1,budget,totals,config));
        var charged=stack.get(DataComponents.CHARGED_PROJECTILES);
        if(charged!=null) charged.itemCopies().forEach(x->scan(x,n,depth+1,budget,totals,config));
    }
}
