package be.wevelgem.battleroyale.mixin;

import be.wevelgem.battleroyale.BattleRoyale;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Actual die call occurs after vanilla Totem of Undying protection. */
@Mixin(ServerPlayer.class)
public abstract class DeathMixin {
    @Inject(method="die",at=@At("HEAD"),cancellable=true)
    private void brDeath(DamageSource source, CallbackInfo ci){
        if(BattleRoyale.interceptDeath((ServerPlayer)(Object)this))ci.cancel();
    }
}
