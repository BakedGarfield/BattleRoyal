package be.wevelgem.battleroyale;

import com.google.gson.reflect.TypeToken;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.player.*;
import net.minecraft.commands.Commands;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.nio.file.*;
import java.util.*;

public final class BattleRoyale implements ModInitializer {
    private static final Logger LOG=LoggerFactory.getLogger("WevelgemBattleRoyale");
    private static BattleRoyale instance;
    private MinecraftServer server;
    private Rules.Config config;
    private Path configFile, data, dirty;
    private final Set<UUID> queue=new LinkedHashSet<>(), alive=new LinkedHashSet<>(), matchMembers=new LinkedHashSet<>(), dropping=new HashSet<>(), recover=new HashSet<>();
    private final Map<UUID,String> eliminated=new LinkedHashMap<>();
    private final Set<Long> placed=new HashSet<>();
    private final Map<UUID,Long> recoveryRetry=new HashMap<>();
    private long tick, startAt=-1, matchStart, fightStart=-1, cleanupAt=-1;
    private boolean running,ready,cleanupPending,dirtyFromCrash;
    private static final String PREFIX="§6[Battle Royale] §r";
    @Override public void onInitialize(){
        instance=this;
        configFile=FabricLoader.getInstance().getConfigDir().resolve("wevelgem-battle-royale.json");
        ServerLifecycleEvents.SERVER_STARTED.register(this::init);
        ServerLifecycleEvents.SERVER_STOPPING.register(s->{ if(ready) {stop("Server stopt.");} });
        ServerTickEvents.END_SERVER_TICK.register(this::tick);
        ServerPlayConnectionEvents.JOIN.register((handler,sender,s)-> { if(ready && Files.exists(file(handler.getPlayer().getUUID()))) recover.add(handler.getPlayer().getUUID()); });
        ServerPlayConnectionEvents.DISCONNECT.register((handler,s)-> {
            UUID id=handler.getPlayer().getUUID(); queue.remove(id);
            if(alive.remove(id)){dropping.remove(id); announce("§c"+handler.getPlayer().getName().getString()+" heeft de arena verlaten.");}
            // Active snapshot stays on disk until the player next connects.
        });
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity,source,amount)->{
            if(!(entity instanceof ServerPlayer p)||!ready)return true;
            UUID id=p.getUUID();
            if(recover.contains(id)||eliminated.containsKey(id))return false;
            if(alive.contains(id))return fightStart>=0;
            return true;
        });
        UseBlockCallback.EVENT.register((player,world,hand,hit)->{
            if(!(player instanceof ServerPlayer p)||!ready)return InteractionResult.PASS;
            if(hand==InteractionHand.MAIN_HAND && joinBlock(p,hit.getBlockPos())){join(p);return InteractionResult.SUCCESS;}
            if(!inArena(p))return InteractionResult.PASS;
            if(!alive.contains(p.getUUID()))return isBuilder(p)&&!running&&!dirtyFromCrash?InteractionResult.PASS:InteractionResult.FAIL;
            if(fightStart<0)return InteractionResult.FAIL;
            BlockPos clicked=hit.getBlockPos();
            if(outside(clicked.getX()+0.5,clicked.getZ()+0.5,config.radius))return InteractionResult.FAIL;
            var stack=p.getItemInHand(hand); String id=InventoryGuard.id(stack);
            if(blockedUse(id))return denyUse(p);
            boolean trackedShulker=world.getBlockState(clicked).getBlock() instanceof ShulkerBoxBlock && placed.contains(clicked.asLong());
            if(trackedShulker&&!p.isShiftKeyDown()&&!(stack.getItem() instanceof BlockItem))return InteractionResult.PASS;
            if(stack.getItem() instanceof BlockItem){
                // Only temporary blocks; the arena cannot become a persistent item store.
                if(!Rules.shulker(id)&&!id.equals("minecraft:cobweb"))return denyUse(p);
                BlockPos pos=clicked.relative(hit.getDirection());
                // Only allow placement onto air, never replacement of map blocks.
                if(!world.getBlockState(pos).isAir() || world.getBlockState(clicked).canBeReplaced() || outside(pos.getX()+.5,pos.getZ()+.5,config.radius))return InteractionResult.FAIL;
                if(!placed.contains(pos.asLong())){
                    placed.add(pos.asLong());
                    try{Snapshot.write(data.resolve("placed.json"),placed);}catch(Exception e){placed.remove(pos.asLong());LOG.error("Cannot journal block",e);return denyUse(p);}
                }
                return InteractionResult.PASS;
            }
            // No buttons, beds, chests, hoppers, or other persistent map interactions.
            if(world.getBlockEntity(clicked)!=null)return denyUse(p);
            return InteractionResult.PASS;
        });
        UseItemCallback.EVENT.register((player,world,hand)->{
            if(player instanceof ServerPlayer p&&ready&&inArena(p)){
                if(!alive.contains(p.getUUID()))return isBuilder(p)&&!running&&!dirtyFromCrash?InteractionResult.PASS:InteractionResult.FAIL;
                String id=InventoryGuard.id(p.getItemInHand(hand));
                if(fightStart<0||blockedUse(id))return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });
        UseEntityCallback.EVENT.register((player,world,hand,entity,hit)->{
            if(player instanceof ServerPlayer p&&ready&&inArena(p)&&!(isBuilder(p)&&!running&&!dirtyFromCrash))return InteractionResult.FAIL;
            return InteractionResult.PASS;
        });
        AttackEntityCallback.EVENT.register((player,world,hand,entity,hit)->{
            if(player instanceof ServerPlayer p&&ready&&inArena(p)&&!(isBuilder(p)&&!running&&!dirtyFromCrash)&&(!alive.contains(p.getUUID())||fightStart<0))return InteractionResult.FAIL;
            return InteractionResult.PASS;
        });
        PlayerBlockBreakEvents.BEFORE.register((world,player,pos,state,blockEntity)->{
            if(!(player instanceof ServerPlayer p)||!ready||!inArena(p))return true;
            if(isBuilder(p)&&!running&&!dirtyFromCrash)return true;
            return alive.contains(p.getUUID())&&fightStart>=0&&placed.contains(pos.asLong())&&(state.is(Blocks.COBWEB)||state.getBlock() instanceof ShulkerBoxBlock);
        });
        CommandRegistrationCallback.EVENT.register((dispatcher,registry,environment)->dispatcher.register(Commands.literal("br")
            .executes(c->{c.getSource().sendSuccess(()->Component.literal("/br join | leave | status"),false);return 1;})
            .then(Commands.literal("join").executes(c->{join(c.getSource().getPlayerOrException());return 1;}))
            .then(Commands.literal("leave").executes(c->{leave(c.getSource().getPlayerOrException());return 1;}))
            .then(Commands.literal("status").executes(c->{c.getSource().sendSuccess(()->Component.literal("Wachtrij: "+queue.size()+" | Arena: "+alive.size()+" | "+(running?"bezig":"wachten")),false);return 1;}))
            .then(Commands.literal("start").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS)).executes(c->{if(!ready||running||queue.size()<config.minPlayers){c.getSource().sendFailure(Component.literal("Niet genoeg spelers of arena niet beschikbaar."));return 0;}startAt=tick;return 1;}))
            .then(Commands.literal("stop").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS)).executes(c->{stop("Ronde gestopt door beheerder.");return 1;}))
            .then(Commands.literal("setjoin").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
              .then(Commands.argument("x",IntegerArgumentType.integer()).then(Commands.argument("y",IntegerArgumentType.integer()).then(Commands.argument("z",IntegerArgumentType.integer()).executes(c->{
                 ServerPlayer p=c.getSource().getPlayerOrException(); if(!ready||running||inArena(p))return 0;
                 config.joinDimension=p.level().dimension().identifier().toString(); config.joinX=IntegerArgumentType.getInteger(c,"x"); config.joinY=IntegerArgumentType.getInteger(c,"y"); config.joinZ=IntegerArgumentType.getInteger(c,"z");
                 try{Snapshot.write(configFile,config);}catch(Exception e){c.getSource().sendFailure(Component.literal("Config kon niet worden opgeslagen."));return 0;}
                 msg(p,"Joinblok ingesteld: "+config.joinDimension+" "+config.joinX+" "+config.joinY+" "+config.joinZ);return 1;
              })))))
            .then(Commands.literal("cleanup").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS)).executes(c->{
                 if(!ready||running||arena()==null)return 0; cleanupPending=true; cleanupAt=-1; c.getSource().sendSuccess(()->Component.literal("Arena-opruiming ingepland."),false); return 1;
            }))));
    }
    private void init(MinecraftServer s){
        server=s; ready=false; running=false; dirtyFromCrash=false; cleanupPending=false; cleanupAt=-1; tick=0; startAt=-1; fightStart=-1; queue.clear(); alive.clear(); matchMembers.clear(); dropping.clear(); recover.clear(); eliminated.clear(); recoveryRetry.clear(); placed.clear();
        try{
            if(Files.exists(configFile))config=Snapshot.GSON.fromJson(Files.readString(configFile),Rules.Config.class); else {config=new Rules.Config();Snapshot.write(configFile,config);}
            config.validate();
            data=s.getWorldPath(LevelResource.ROOT).resolve("wevelgem-battle-royale"); Files.createDirectories(data.resolve("active")); Files.createDirectories(data.resolve("archive")); dirty=data.resolve("dirty.json");
            if(Files.exists(data.resolve("placed.json"))){Set<Long> list=Snapshot.GSON.fromJson(Files.readString(data.resolve("placed.json")),new TypeToken<Set<Long>>(){}.getType());if(list!=null)placed.addAll(list);}
            dirtyFromCrash=Files.exists(dirty); ready=true;
            if(dirtyFromCrash){LOG.warn("Unfinished arena detected. Recover players and run /br cleanup before new matches.");}
            if(arena()==null)LOG.warn("Arena dimension {} missing. Install the included dimension datapack or configure Worlds.",config.arenaDimension);
        }catch(Exception e){LOG.error("Battle Royale disabled: configuration or data error",e);}
    }
    private Path file(UUID id){return data.resolve("active").resolve(id+".json");}
    private ServerLevel world(String id){for(ServerLevel level:server.getAllLevels())if(level.dimension().identifier().toString().equals(id))return level;return null;}
    private ServerLevel arena(){return world(config.arenaDimension);}
    private boolean inArena(ServerPlayer p){return config.arenaDimension.equals(p.level().dimension().identifier().toString());}
    private boolean active(ServerPlayer p){return alive.contains(p.getUUID())||recover.contains(p.getUUID())||eliminated.containsKey(p.getUUID());}
    private boolean isBuilder(ServerPlayer p){return p.gameMode()==GameType.CREATIVE&&server.getPlayerList().isOp(p.nameAndId());}
    private boolean joinBlock(ServerPlayer p,BlockPos pos){return config.joinX!=null&&config.joinY!=null&&config.joinZ!=null&&config.joinDimension.equals(p.level().dimension().identifier().toString())&&pos.getX()==config.joinX&&pos.getY()==config.joinY&&pos.getZ()==config.joinZ;}
    private void msg(ServerPlayer p,String text){p.sendSystemMessage(Component.literal(PREFIX+text));}
    private void overlay(ServerPlayer p,String text){p.sendOverlayMessage(Component.literal(text));}
    private InteractionResult denyUse(ServerPlayer p){overlay(p,"§cDeze actie is niet toegestaan in de arena.");return InteractionResult.FAIL;}
    private boolean blockedUse(String id){return config.forbidden.stream().anyMatch(x->Rules.matches(id,x))||config.arenaBlockedUse.stream().anyMatch(x->Rules.matches(id,x))||id.endsWith("_bucket")||id.endsWith("_spawn_egg")||id.endsWith("_boat")||id.endsWith("_raft")||id.endsWith("minecart")||id.endsWith("_bed")||id.endsWith("_chest_boat")||id.endsWith("_chest_raft");}
    private ServerPlayer player(UUID id){return server.getPlayerList().getPlayer(id);}
    private void announce(String text){for(UUID id:new ArrayList<>(matchMembers)){ServerPlayer p=player(id);if(p!=null)msg(p,text);}}
    private void queueMessage(String text){for(UUID id:new ArrayList<>(queue)){ServerPlayer p=player(id);if(p!=null)overlay(p,text);}}
    private boolean validate(ServerPlayer p){
        if(p.gameMode()!=GameType.SURVIVAL||inArena(p)){msg(p,"§cJe moet buiten de arena in Survival zijn.");return false;}
        if(p.isPassenger()||p.isSleeping()||p.isDeadOrDying()){msg(p,"§cStap af en sluit je menu voordat je deelneemt.");return false;}
        if(p.containerMenu!=p.inventoryMenu||!p.containerMenu.getCarried().isEmpty()){msg(p,"§cSluit je inventaris/menu en maak je cursor leeg.");return false;}
        for(int i=1;i<=4;i++)if(!p.inventoryMenu.getSlot(i).getItem().isEmpty()){msg(p,"§cMaak je craftingvakken leeg.");return false;}
        List<String> problems=InventoryGuard.check(p,config);
        if(!problems.isEmpty()){overlay(p,"§cJe mag niet deelnemen: controleer je inventaris!");msg(p,"§cJe kan niet joinen. Pas dit aan (ook in shulkerboxen):");for(String line:problems)msg(p,"§e• "+line);return false;}
        return true;
    }
    private void join(ServerPlayer p){
        if(!ready){msg(p,"§cMod niet beschikbaar; verwittig een beheerder.");return;}
        if(Files.exists(file(p.getUUID()))){recover.add(p.getUUID());msg(p,"§cEr is nog een inventarisback-up. Herstel eerst.");return;}
        if(running||cleanupPending||dirtyFromCrash||arena()==null){msg(p,"§cArena is nog niet beschikbaar.");return;}
        if(queue.contains(p.getUUID())){msg(p,"Je staat al in de wachtrij. /br leave om te verlaten.");return;}
        if(queue.size()>=config.maxPlayers){msg(p,"§cDe wachtrij is vol.");return;}
        if(!validate(p))return;
        queue.add(p.getUUID());msg(p,"§aJe staat in de wachtrij ("+queue.size()+"/"+config.maxPlayers+"). Je inventaris wordt bij de start opnieuw gecontroleerd.");
        if(queue.size()>=config.minPlayers&&startAt<0)startAt=tick+config.countdownSeconds*20L;
    }
    private void leave(ServerPlayer p){
        UUID id=p.getUUID();if(queue.remove(id)){msg(p,"Je hebt de wachtrij verlaten.");return;}
        if(alive.contains(id)){eliminated.put(id,"Je hebt de arena verlaten.");return;}
        if(ready&&Files.exists(file(id))){recover.add(id);return;}msg(p,"Je zit niet in een ronde.");
    }
    private boolean teleport(ServerPlayer p,ServerLevel world,double x,double y,double z,float yaw,float pitch){
        p.stopRiding(); boolean ok=p.teleportTo(world,x,y,z,Set.of(),yaw,pitch,true); p.setDeltaMovement(Vec3.ZERO);p.resetFallDistance();return ok;
    }
    private void start(){
        startAt=-1; ServerLevel arena=arena(); if(arena==null||dirtyFromCrash||cleanupPending)return;
        // Recheck because inventory may have changed during countdown.
        for(UUID id:new ArrayList<>(queue)){ServerPlayer p=player(id);if(p==null||!validate(p)||Files.exists(file(id)))queue.remove(id);}
        if(queue.size()<config.minPlayers){queueMessage("§cTe weinig geldige spelers. De ronde is uitgesteld.");return;}
        if(!arena.players().isEmpty()){queueMessage("§cArena bezet door een beheerder. Probeer opnieuw.");return;}
        try{
            Snapshot.write(dirty,Map.of("dimension",config.arenaDimension,"centerX",config.centerX,"centerZ",config.centerZ,"radius",config.radius));
            prepareChunks(arena,true); placed.clear(); Snapshot.write(data.resolve("placed.json"),placed); purgeEntities(arena);
        }catch(Exception e){dirtyFromCrash=true;LOG.error("Arena preparation failed",e);queueMessage("§cArena niet beschikbaar.");return;}
        running=true; matchStart=tick; fightStart=-1; matchMembers.clear(); alive.clear(); dropping.clear();
        List<UUID> ids=new ArrayList<>(queue);queue.clear();Collections.shuffle(ids);
        for(int i=0;i<ids.size();i++){
            UUID id=ids.get(i);ServerPlayer p=player(id); if(p==null)continue;
            double angle=2*Math.PI*i/ids.size(); double distance=config.radius*0.52;
            double x=config.centerX+Math.cos(angle)*distance,z=config.centerZ+Math.sin(angle)*distance;
            try{
                int surface=arena.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,(int)Math.floor(x),(int)Math.floor(z));
                double y=Math.max(config.spawnHeight,surface+15); if(y>arena.getMaxY()-3)throw new IllegalStateException("Spawn height outside world");
                Snapshot snap=Snapshot.capture(p,server);Snapshot.write(file(id),snap);
                alive.add(id);matchMembers.add(id);dropping.add(id);
                if(!teleport(p,arena,x,y,z,(float)(angle*180/Math.PI+90),0))throw new IllegalStateException("Teleport failed");
                // Reapply after synchronous world inventory-switch handlers.
                snap.apply(p,server,false);p.setGameMode(GameType.SURVIVAL);p.removeAllEffects();p.setHealth(p.getMaxHealth());p.setAbsorptionAmount(0);p.getFoodData().setFoodLevel(20);p.getFoodData().setSaturation(5);
                p.addEffect(new MobEffectInstance(MobEffects.SLOW_FALLING,config.maxDropSeconds*20+100,0,false,false));
                msg(p,"§aJe bent in de arena! Wacht tot iedereen geland is.");
            }catch(Exception e){LOG.error("Failed to enter arena for "+id,e);alive.remove(id);dropping.remove(id);if(Files.exists(file(id)))recover.add(id);msg(p,"§cStart mislukt. Je back-up blijft bewaard.");}
        }
        if(alive.size()<config.minPlayers)stop("Te weinig spelers konden starten.");else announce("§aBattle Royale gestart met "+alive.size()+" spelers!");
    }
    private boolean outside(double x,double z,double radius){return Math.abs(x-config.centerX)>radius||Math.abs(z-config.centerZ)>radius;}
    private double currentRadius(){if(fightStart<0)return config.radius;double t=(tick-fightStart)/20.0-config.shrinkAfterSeconds;return config.radius+(config.finalRadius-config.radius)*Math.max(0,Math.min(1,t/config.shrinkSeconds));}
    private void tick(MinecraftServer s){
        if(!ready)return; tick++;
        // Recover logged-out/crashed players before admitting any new match.
        for(UUID id:new ArrayList<>(recover)){ServerPlayer p=player(id);if(p!=null&&tick>=recoveryRetry.getOrDefault(id,0L)){if(restore(p,"Je oorspronkelijke inventaris is hersteld.")){recover.remove(id);recoveryRetry.remove(id);}else recoveryRetry.put(id,tick+100);}}
        for(var entry:new ArrayList<>(eliminated.entrySet())){UUID id=entry.getKey();alive.remove(id);dropping.remove(id);eliminated.remove(id);ServerPlayer p=player(id);if(p!=null){if(!restore(p,"§c"+entry.getValue()))recover.add(id);announce("§c"+p.getName().getString()+" is uitgeschakeld. Nog "+alive.size()+" speler(s).");}}
        // Do not allow non-participants access to temporary inventories.
        ServerLevel a=arena();
        if(a!=null)for(ServerPlayer p:new ArrayList<>(a.players()))if(!alive.contains(p.getUUID())&&!recover.contains(p.getUUID())&&!(isBuilder(p)&&!running&&!dirtyFromCrash&&!cleanupPending)){
            if(Files.exists(file(p.getUUID())))recover.add(p.getUUID());else eject(p);
        }
        if(cleanupPending&&!running){if(a!=null&&a.players().isEmpty()){if(cleanupAt<0){prepareChunks(a,true);cleanupAt=tick+60;}else if(tick>=cleanupAt){if(cleanup(a)){cleanupPending=false;cleanupAt=-1;}else cleanupAt=tick+200;}}return;}
        if(!running){
            if(queue.size()<config.minPlayers){startAt=-1;return;}
            if(dirtyFromCrash)return;
            if(startAt<0)startAt=tick+config.countdownSeconds*20L;
            if(tick>=startAt){start();return;}
            if(tick%20==0)queueMessage("§eStart over "+((startAt-tick+19)/20)+" s | "+queue.size()+" spelers");return;
        }
        for(UUID id:new ArrayList<>(alive)){
            ServerPlayer p=player(id);if(p==null){alive.remove(id);dropping.remove(id);continue;}
            if(!inArena(p)){eliminated.put(id,"Je hebt de arenawereld verlaten.");continue;}
            if(outside(p.getX(),p.getZ(),config.radius+2)||p.getY()<p.level().getMinY()+1){eliminated.put(id,"Je hebt de arena verlaten.");continue;}
            if(fightStart<0){
                if(dropping.contains(id)&&p.onGround()) {dropping.remove(id);p.removeEffect(MobEffects.SLOW_FALLING);}
                if(tick-matchStart>=config.maxDropSeconds*20L&&dropping.contains(id)){
                    int ground=a.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,(int)Math.floor(p.getX()),(int)Math.floor(p.getZ()));teleport(p,a,p.getX(),ground+0.1,p.getZ(),p.getYRot(),0);p.removeEffect(MobEffects.SLOW_FALLING);dropping.remove(id);
                }
            }else if(tick%20==0){
                if(outside(p.getX(),p.getZ(),currentRadius())){overlay(p,"§cBuiten de veilige zone! Ga naar het midden.");p.setHealth(Math.max(1,p.getHealth()-2));if(p.getHealth()<=1)eliminated.put(id,"Je stierf buiten de veilige zone.");}
                else overlay(p,"§aNog "+alive.size()+" spelers | Zone: "+(int)currentRadius()+" blokken");
            }
        }
        if(!eliminated.isEmpty())return;
        if(alive.size()<=1){
            if(alive.size()==1){ServerPlayer winner=player(alive.iterator().next());if(winner!=null){announce("§6🏆 "+winner.getName().getString()+" wint de Battle Royale!");msg(winner,"§aJe hebt gewonnen!");}}
            else announce("§eGeen winnaar.");stop("Ronde afgelopen.");return;
        }
        if(fightStart<0&&dropping.isEmpty()){fightStart=tick;announce("§cVECHTEN! Laatste overlevende wint.");}
    }
    private void stop(String reason){
        if(!ready)return;
        for(UUID id:new ArrayList<>(queue)){ServerPlayer p=player(id);if(p!=null)msg(p,reason);}queue.clear();startAt=-1;
        if(!running)return;
        for(UUID id:new ArrayList<>(alive)){ServerPlayer p=player(id);if(p!=null&&!restore(p,reason))recover.add(id);}
        alive.clear();dropping.clear();eliminated.clear();matchMembers.clear();running=false;fightStart=-1;cleanupPending=true;
        cleanupAt=-1; // wait for entity chunks to load before cleanup; dirty journal remains on shutdown
    }
    private boolean restore(ServerPlayer p,String reason){
        UUID id=p.getUUID(); Path path=file(id); if(!Files.exists(path))return true;
        try{
            Snapshot snap=Snapshot.read(path); ServerLevel original=world(snap.dimension); if(original==null)throw new IllegalStateException("Original world is not loaded: "+snap.dimension);
            p.closeContainer();
            // Discard cursor/crafting and round items BEFORE leaving the arena, including items in open shulkers.
            if(inArena(p)){p.inventoryMenu.setCarried(ItemStack.EMPTY);for(int i=1;i<=4;i++)p.inventoryMenu.getSlot(i).set(ItemStack.EMPTY);p.getInventory().clearContent();}
            if(!teleport(p,original,snap.x,snap.y,snap.z,snap.yaw,snap.pitch))throw new IllegalStateException("Return teleport failed");
            snap.apply(p,server,true); server.getPlayerList().saveAll();
            // Keep a historical copy even after successful restoration.
            Path archive=data.resolve("archive").resolve(id+"-"+System.currentTimeMillis()+".json");Files.move(path,archive,StandardCopyOption.REPLACE_EXISTING);
            msg(p,reason+" §aJe oorspronkelijke inventaris is teruggezet.");return true;
        }catch(Exception e){LOG.error("Inventory restoration failed for "+id+"; backup retained",e);msg(p,"§cHerstel mislukt. Je back-up blijft bewaard; verwittig een beheerder.");return false;}
    }
    private void eject(ServerPlayer p){ServerLevel w=server.overworld();int y=w.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,0,0);teleport(p,w,.5,y+0.1,.5,0,0);msg(p,"§cDeze arena is alleen toegankelijk via Battle Royale.");}
    private void prepareChunks(ServerLevel a,boolean force){
        int x0=Math.floorDiv((int)Math.floor(config.centerX-config.radius),16)-1,x1=Math.floorDiv((int)Math.floor(config.centerX+config.radius),16)+1;
        int z0=Math.floorDiv((int)Math.floor(config.centerZ-config.radius),16)-1,z1=Math.floorDiv((int)Math.floor(config.centerZ+config.radius),16)+1;
        for(int x=x0;x<=x1;x++)for(int z=z0;z<=z1;z++){a.setChunkForced(x,z,force);if(force)a.getChunk(x,z);}
    }
    private void purgeEntities(ServerLevel a){var remove=new ArrayList<net.minecraft.world.entity.Entity>();for(var e:a.getAllEntities())if(!(e instanceof ServerPlayer))remove.add(e);remove.forEach(net.minecraft.world.entity.Entity::discard);}
    private boolean cleanup(ServerLevel a){
        try{
            if(Files.exists(dirty)){
                var d=Snapshot.GSON.fromJson(Files.readString(dirty),com.google.gson.JsonObject.class);
                if(!d.get("dimension").getAsString().equals(config.arenaDimension)||d.get("centerX").getAsDouble()!=config.centerX||d.get("centerZ").getAsDouble()!=config.centerZ||d.get("radius").getAsInt()!=config.radius)throw new IllegalStateException("Arena settings changed while dirty; restore previous settings before cleanup");
            }
            prepareChunks(a,true);
            for(long key:placed){BlockPos pos=BlockPos.of(key);var state=a.getBlockState(pos);if(state.is(Blocks.COBWEB)||state.getBlock() instanceof ShulkerBoxBlock)a.setBlockAndUpdate(pos,Blocks.AIR.defaultBlockState());}
            purgeEntities(a); if(!server.saveEverything(true,true,true))throw new IllegalStateException("World save failed"); prepareChunks(a,false);placed.clear();Snapshot.write(data.resolve("placed.json"),placed);Files.deleteIfExists(dirty);dirtyFromCrash=false;return true;
        }catch(Exception e){LOG.error("Arena cleanup failed; refusing new rounds",e);dirtyFromCrash=true;return false;}
    }
    public static boolean interceptDeath(ServerPlayer p){
        BattleRoyale b=instance; if(b==null||!b.ready||!b.active(p))return false;
        p.setHealth(1);b.eliminated.putIfAbsent(p.getUUID(),"Je bent uitgeschakeld!");return true;
    }
    public static boolean blockCommand(ServerPlayer player,String command){
        BattleRoyale b=instance;if(b==null||!b.ready||!b.active(player))return false;
        String c=command.strip().replaceFirst("^/","");if(c.equals("br leave")||c.equals("br status"))return false;
        b.msg(player,"§cCommands zijn uitgeschakeld tijdens de Battle Royale (behalve /br leave en /br status).");return true;
    }
}
