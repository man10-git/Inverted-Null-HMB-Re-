package com.hmbre.nullboss.client;

import com.hmbre.HmbRe;
import com.hmbre.agent.Vault;
import com.hmbre.nullboss.InvertedNullEntity;
import com.hmbre.nullboss.NullState;
import com.hmbre.nullworld.client.NullWorldClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.List;

/**
 * Null battle music (assets/hmbre/sounds/music).
 *
 * <p>Decides one {@link Cue} per tick from what the client sees and crossfades to it:
 * EMERGE follows the 25 s encounter opening (only when its start was seen), FIGHT1 plays in
 * phases 0-2, FIGHT2 in phases 3-4; the Null world road uses the same two tracks by progress.
 * Vanilla music is held off while any cue plays. Volume follows the Music slider.
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT)
public final class NullMusic {

    public enum Cue {
        NONE(null, false),
        EMERGE("music.null_emerge", false),
        FIGHT1("music.null_fight1", true),
        FIGHT2("music.null_fight2", true);

        final SoundEvent event;
        final boolean loop;

        Cue(String id, boolean loop) {
            this.event = id == null ? null : SoundEvent.createVariableRangeEvent(new ResourceLocation(HmbRe.MODID, id));
            this.loop = loop;
        }
    }

    /** Ticks an incoming cue takes to reach full volume / an outgoing one to vanish. */
    private static final int FADE_IN = 20;
    private static final int FADE_OUT = 30;
    private static final int FADE_OUT_END = 80;

    /** In the vault: lost from here a track would play on for ever, with a second one over it. */
    private static final long TRACKS_AT = Vault.Cell.<List<Track>>lay(new ArrayList<>());
    private static final long NOW_AT = Vault.Cell.<Track>lay(null);

    private static Vault.Cell<List<Track>> TRACKS() {
        return new Vault.Cell<>(TRACKS_AT);
    }

    private static Vault.Cell<Track> NOW() {
        return new Vault.Cell<>(NOW_AT);
    }

    @com.hmbre.agent.Firm
    private static Cue cue = Cue.NONE;
    private static int emergeFor = -1;
    private static int retry;
    private static boolean worldHigh;

    private NullMusic() {}

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            stopAll();
            return;
        }
        if (mc.isPaused()) {
            return;
        }
        Cue want = decide();
        if (want != cue) {
            switchTo(mc, want);
        } else if (NOW().get() != null && !mc.getSoundManager().isActive(NOW().get().sound) && cue.loop && --retry <= 0) {
            // stopped from outside (/stopsound, sound reload): bring the loop back
            retry = 40;
            TRACKS().get().remove(NOW().get());
            NOW().set(new Track(cue, 1.0F));
            mc.getSoundManager().play(NOW().get().sound);
            TRACKS().get().add(NOW().get());
        }
        TRACKS().get().forEach(Track::tick);
        TRACKS().get().removeIf(t -> t.silent() || !mc.getSoundManager().isActive(t.sound) && t != NOW().get());
        if (cue != Cue.NONE) {
            mc.getMusicManager().stopPlaying();
        }
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        stopAll();
    }

    /** The cue the current situation calls for. */
    public static Cue decide() {
        InvertedNullEntity n = NullFx.nearestNull();
        if (n != null) {
            NullState s = n.getState();
            switch (s) {
                case EMERGE:
                    if (n.stateTime(0) < 40 || emergeFor == n.getId()) {
                        emergeFor = n.getId();
                        return Cue.EMERGE;
                    }
                    return Cue.NONE;
                case EXPAND:
                case CORRUPT:
                    return emergeFor == n.getId() ? Cue.EMERGE : Cue.NONE;
                case FIGHT:
                    emergeFor = -1;
                    return n.getPhase() >= 3 ? Cue.FIGHT2 : Cue.FIGHT1;
                default:
                    emergeFor = -1;
                    return Cue.NONE;
            }
        }
        emergeFor = -1;
        if (NullWorldClient.runActive()) {
            float p = NullWorldClient.progressPhase();
            worldHigh = worldHigh ? p > 2.7F : p >= 3.0F;
            return worldHigh ? Cue.FIGHT2 : Cue.FIGHT1;
        }
        worldHigh = false;
        return Cue.NONE;
    }

    private static void switchTo(Minecraft mc, Cue want) {
        // EMERGE runs straight into the fight: hand over fast, the drop is on the fight track
        int out = want == Cue.NONE ? FADE_OUT_END : (cue == Cue.EMERGE ? 8 : FADE_OUT);
        for (Track t : TRACKS().get()) {
            t.fadeTo(0.0F, out);
        }
        cue = want;
        NOW().set(null);
        if (want != Cue.NONE) {
            boolean hard = want == Cue.FIGHT1 && TRACKS().get().stream().anyMatch(t -> t.cue == Cue.EMERGE);
            NOW().set(new Track(want, hard ? 1.0F : 0.0F));
            NOW().get().fadeTo(1.0F, FADE_IN);
            mc.getSoundManager().play(NOW().get().sound);
            TRACKS().get().add(NOW().get());
            retry = 40;
        }
    }

    private static void stopAll() {
        Minecraft mc = Minecraft.getInstance();
        for (Track t : TRACKS().get()) {
            mc.getSoundManager().stop(t.sound);
        }
        TRACKS().get().clear();
        NOW().set(null);
        cue = Cue.NONE;
        emergeFor = -1;
        worldHigh = false;
    }

    /**
     * A non-positional music stream whose volume glides towards a target. The sound itself is a
     * plain vanilla instance and the volume is set on its channel from here: the sound engine can
     * be swept for instances of foreign classes, which would cut the music off again and again.
     */
    private static final class Track {
        final Cue cue;
        final SimpleSoundInstance sound;
        private float volume;
        private float target;
        private float step;

        Track(Cue cue, float start) {
            this.cue = cue;
            this.volume = Math.max(start, 0.001F); // 0 would never start
            this.target = this.volume;
            this.sound = new SimpleSoundInstance(cue.event.getLocation(), SoundSource.MUSIC, this.volume, 1.0F,
                    RandomSource.create(), cue.loop, 0, SoundInstance.Attenuation.NONE, 0.0D, 0.0D, 0.0D, true);
        }

        void fadeTo(float v, int ticks) {
            this.target = v;
            this.step = Math.max(Math.abs(v - this.volume) / Math.max(1, ticks), 0.001F);
        }

        boolean silent() {
            return this.target <= 0.0F && this.volume <= 0.0F;
        }

        void tick() {
            if (this.volume < this.target) {
                this.volume = Math.min(this.target, this.volume + this.step);
            } else if (this.volume > this.target) {
                this.volume = Math.max(this.target, this.volume - this.step);
            }
            Minecraft mc = Minecraft.getInstance();
            if (silent()) {
                mc.getSoundManager().stop(this.sound);
                return;
            }
            var handle = mc.getSoundManager().soundEngine.instanceToChannel.get(this.sound);
            if (handle != null) {
                float v = this.volume * mc.options.getSoundSourceVolume(SoundSource.MUSIC);
                handle.execute(channel -> channel.setVolume(v));
            }
        }
    }
}
