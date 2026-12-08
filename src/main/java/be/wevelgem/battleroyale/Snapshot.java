package be.wevelgem.battleroyale;

import com.google.gson.*;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.TagParser;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.level.GameType;
import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;

final class Snapshot {
    static final Gson GSON=new GsonBuilder().setPrettyPrinting().create();
    String dimension, mode;
    double x,y,z;
    float yaw,pitch,health,absorption,saturation,progress;
    int food,level,totalXp,selected;
    List<String> items=new ArrayList<>(), effects=new ArrayList<>();
    static Snapshot capture(ServerPlayer p,MinecraftServer server) {
        var ops=RegistryOps.create(NbtOps.INSTANCE,server.registryAccess());
        Snapshot s=new Snapshot();
        s.dimension=p.level().dimension().identifier().toString(); s.mode=p.gameMode().getName();
        s.x=p.getX(); s.y=p.getY(); s.z=p.getZ(); s.yaw=p.getYRot(); s.pitch=p.getXRot();
        s.health=p.getHealth(); s.absorption=p.getAbsorptionAmount(); s.food=p.getFoodData().getFoodLevel(); s.saturation=p.getFoodData().getSaturationLevel();
        s.level=p.experienceLevel; s.totalXp=p.totalExperience; s.progress=p.experienceProgress;
        var inv=p.getInventory(); s.selected=inv.getSelectedSlot();
        for(int i=0;i<inv.getContainerSize();i++) s.items.add(inv.getItem(i).isEmpty()?"":ItemStack.CODEC.encodeStart(ops,inv.getItem(i)).getOrThrow().toString());
        for(var effect:p.getActiveEffects()) s.effects.add(MobEffectInstance.CODEC.encodeStart(ops,effect).getOrThrow().toString());
        return s;
    }
    void apply(ServerPlayer p,MinecraftServer server, boolean restoreStats) throws CommandSyntaxException {
        var ops=RegistryOps.create(NbtOps.INSTANCE,server.registryAccess());
        var inv=p.getInventory();
        if(inv.getContainerSize()!=items.size()) throw new IllegalStateException("Inventory slot count changed; snapshot kept");
        // Decode the entire snapshot BEFORE replacing any inventory.
        List<ItemStack> decoded=new ArrayList<>();
        for(var item:items) decoded.add(item.isEmpty()?ItemStack.EMPTY:ItemStack.CODEC.parse(ops,TagParser.parseCompoundFully(item)).getOrThrow());
        List<MobEffectInstance> decodedEffects=new ArrayList<>();
        if(restoreStats) for(var effect:effects) decodedEffects.add(MobEffectInstance.CODEC.parse(ops,TagParser.parseCompoundFully(effect)).getOrThrow());
        for(int i=0;i<decoded.size();i++) inv.setItem(i,decoded.get(i));
        inv.setSelectedSlot(selected); inv.setChanged();
        if(restoreStats) {
            p.setGameMode(GameType.byName(mode,GameType.SURVIVAL));
            p.removeAllEffects(); for(var effect:decodedEffects) p.addEffect(effect);
            p.setHealth(Math.max(1,Math.min(p.getMaxHealth(),health))); p.setAbsorptionAmount(absorption);
            p.getFoodData().setFoodLevel(food); p.getFoodData().setSaturation(saturation);
            p.experienceLevel=level; p.totalExperience=totalXp; p.experienceProgress=progress;
            p.resetFallDistance();
        }
        p.inventoryMenu.broadcastChanges();
    }
    static void write(Path path,Object value) throws IOException {
        Files.createDirectories(path.getParent()); Path tmp=path.resolveSibling(path.getFileName()+".tmp");
        Files.writeString(tmp,GSON.toJson(value),StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING);
        try(FileChannel channel=FileChannel.open(tmp,StandardOpenOption.WRITE)){channel.force(true);}
        try { Files.move(tmp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
        catch(AtomicMoveNotSupportedException e){ Files.move(tmp,path,StandardCopyOption.REPLACE_EXISTING); }
    }
    static Snapshot read(Path path) throws IOException {
        Snapshot s=GSON.fromJson(Files.readString(path),Snapshot.class);
        if(s==null||s.items==null||s.effects==null||s.dimension==null) throw new IOException("Invalid snapshot: "+path);
        return s;
    }
}
