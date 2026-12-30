package com.whitemode.server;

import com.whitemode.Config;
import com.whitemode.Net;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/** Server side of the sliding slash and the lunging stab. The client moves the body; this cuts. */
final class Strikes {
    // half widths: what is drawn is exactly what is destroyed and what gets hurt
    private static final double BLADE_REACH = 10, THICK = 1.25, LUNGE_RADIUS = 4;

    static void slideStart(ServerPlayer p, Session s, Vec3 way) {
        if (s.rHeld || s.dashing || way.lengthSqr() < .5 || way.lengthSqr() > 1.5) return;
        s.slashed.clear();
        Vec3 at = p.position().add(0, 1, 0);
        // one long blade on the sword, swung once around while the body slides
        Skills.fx(p, Net.FX_BLADE, at, List.of(way.normalize()), (float) BLADE_REACH);
        Skills.sound(p.serverLevel(), at, SoundEvents.PLAYER_ATTACK_SWEEP, 3f, .5f);
        Skills.sound(p.serverLevel(), at, SoundEvents.LIGHTNING_BOLT_THUNDER, 1.6f, 1.6f);
    }

    static void slide(ServerPlayer p, Session s, Vec3 v) {
        if (s.rHeld || s.dashing || v.lengthSqr() > 5.5 * 5.5 || v.lengthSqr() < 1e-4) return;
        p.setDeltaMovement(v); // lets the vanilla speed check accept it
        p.fallDistance = 0;
        Vec3 from = p.position().add(0, 1, 0), to = from.add(v);
        if (Config.DESTROY_BLOCKS.get()) {
            BlockBreaker.capsule(p.serverLevel(), from, from.add(v.scale(2)), 1.8);
            BlockBreaker.blade(p.serverLevel(), from, to, BLADE_REACH, THICK);
        }
        cut(p, s, from, to, BLADE_REACH);
    }

    /** 300 damage to everything the flat of the blade passes; the same creature at most twice a second. */
    private static void cut(ServerPlayer p, Session s, Vec3 a, Vec3 b, double half) {
        long now = p.serverLevel().getGameTime();
        for (LivingEntity e : targets(p, a, b, half + 2)) {
            Vec3 rel = e.getBoundingBox().getCenter().subtract(nearest(a, b, e.getBoundingBox().getCenter()));
            if (Math.abs(rel.y) > THICK + e.getBbHeight() / 2
                    || rel.horizontalDistance() > half + e.getBbWidth() / 2) continue;
            Long last = s.slashed.get(e.getId());
            if (last != null && now - last < 10) continue;
            s.slashed.put(e.getId(), now);
            Skills.hit(p, e, 300);
        }
    }

    static void lungeMove(ServerPlayer p, Vec3 v) {
        if (v.lengthSqr() > 13 * 13) return;
        p.setDeltaMovement(v);
        p.fallDistance = 0;
        Vec3 from = p.position().add(0, 1, 0);
        if (Config.DESTROY_BLOCKS.get()) BlockBreaker.capsule(p.serverLevel(), from, from.add(v), 1.8);
    }

    static void dodgeStart(ServerPlayer p, Session s) {
        s.dodgeOrigin = p.position();
        s.followWay = null;
        Skills.sound(p.serverLevel(), p.position(), SoundEvents.ENDER_DRAGON_FLAP, 2f, 1.8f);
    }

    /** Remembers which way the return blow will throw. */
    static void follow(ServerPlayer p, Session s, Vec3 way) {
        s.followWay = null;
        if (s.dodgeOrigin == null || way.lengthSqr() < .5 || way.lengthSqr() > 1.5) return;
        s.followWay = way.normalize();
        s.followTime = p.serverLevel().getGameTime();
    }

    /** The body has arrived: 300 damage, and the creature flies the chosen way from right there. */
    static void followHit(ServerPlayer p, Session s, int id) {
        Vec3 way = s.followWay, start = s.dodgeOrigin;
        s.followWay = null;
        s.dodgeOrigin = null;
        if (way == null || start == null || s.rHeld || p.serverLevel().getGameTime() - s.followTime > 60
                || !(p.serverLevel().getEntity(id) instanceof LivingEntity target) || target == p || !target.isAlive()
                || target.position().distanceTo(start) > 36 || target.distanceTo(p) > 8 + target.getBbWidth()) return;
        Vec3 c = target.getBoundingBox().getCenter(), at = p.position().add(0, 1, 0);
        Vec3 toward = c.subtract(at);
        toward = toward.lengthSqr() < 1e-4 ? p.getLookAngle() : toward.normalize();
        Skills.fx(p, Net.FX_CHOP, at, List.of(toward, way), 9);
        Skills.hit(p, target, 300);
        if (way.y < -.5) Waves.slam(p, target, way, 30); // stops where it meets the ground
        else Waves.hurl(p, target, way, 30);
        Skills.sound(p.serverLevel(), c, SoundEvents.PLAYER_ATTACK_SWEEP, 3f, .6f);
        Skills.sound(p.serverLevel(), c, SoundEvents.LIGHTNING_BOLT_IMPACT, 3f, 1f);
    }

    static void lunge(ServerPlayer p, Session s, Vec3 dir) {
        if (s.rHeld || s.dashing || s.lungeCd > 0 || dir.lengthSqr() < .5 || dir.lengthSqr() > 1.5) return;
        s.lungeCd = 9; // the client waits 10, one tick is slack for the network
        dir = dir.normalize();
        Vec3 o = p.getEyePosition(), end = o.add(dir.scale(50));
        // straight through whatever is in the way
        BlockBreaker.capsule(p.serverLevel(), o, end, LUNGE_RADIUS);
        for (LivingEntity e : targets(p, o, end, LUNGE_RADIUS + 2)) {
            Vec3 c = e.getBoundingBox().getCenter();
            if (c.distanceTo(nearest(o, end, c)) > LUNGE_RADIUS + e.getBbWidth() / 2) continue;
            Skills.hit(p, e, 700);
            Waves.blast(p, e, dir, 50, 4); // bursts 0.2 s later, then flies
        }
        Zones.attack(p, o, dir, 50);
        Skills.fx(p, Net.FX_LUNGE, o, List.of(dir), (float) LUNGE_RADIUS);
        Skills.sound(p.serverLevel(), o, SoundEvents.LIGHTNING_BOLT_IMPACT, 3f, .8f);
        Skills.sound(p.serverLevel(), o, SoundEvents.ENDER_DRAGON_FLAP, 3f, 1.4f);
    }

    private static List<LivingEntity> targets(ServerPlayer p, Vec3 a, Vec3 b, double grow) {
        return p.level().getEntitiesOfClass(LivingEntity.class, new AABB(a, b).inflate(grow),
                e -> e != p && e.isAlive() && !e.isSpectator()
                        && !(e instanceof net.minecraft.world.entity.decoration.ArmorStand));
    }

    private static Vec3 nearest(Vec3 a, Vec3 b, Vec3 c) {
        Vec3 ab = b.subtract(a);
        if (ab.lengthSqr() < 1e-6) return a;
        return a.add(ab.scale(Math.max(0, Math.min(1, c.subtract(a).dot(ab) / ab.lengthSqr()))));
    }
}
