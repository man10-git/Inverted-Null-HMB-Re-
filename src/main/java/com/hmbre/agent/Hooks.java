package com.hmbre.agent;

/**
 * What the patched code of the game calls. It passes the question on to {@link BodyGuard}; when that
 * fails because its tables were taken from it, they are put back and it is asked once more. The game
 * itself never gets to see an exception from here.
 */
public final class Hooks {

    /** The drawer of the {@link Vault} with the {@link Runnable} that puts everything back. */
    public static final long MENDER = -2L;

    private Hooks() {}

    private static void mend() {
        try {
            if (Vault.get(MENDER) instanceof Runnable all) {
                all.run();
            }
        } catch (RuntimeException | LinkageError ignored) {
            // the answer below does without it
        }
    }

    public static boolean allow(Object entity) {
        try {
            return BodyGuard.allow(entity);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.allow(entity);
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }

    public static boolean allowActuallyHurt(Object entity, Object source, float amount) {
        try {
            return BodyGuard.allowActuallyHurt(entity, source, amount);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.allowActuallyHurt(entity, source, amount);
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }

    public static boolean allowBroadcast(Object entity, Object packet) {
        try {
            return BodyGuard.allowBroadcast(entity, packet);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.allowBroadcast(entity, packet);
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }

    public static boolean allowClientRemove(Object level, int id, Object reason) {
        try {
            return BodyGuard.allowClientRemove(level, id, reason);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.allowClientRemove(level, id, reason);
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }

    public static boolean allowData(Object data, Object accessor, Object value) {
        try {
            return BodyGuard.allowData(data, accessor, value);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.allowData(data, accessor, value);
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }

    public static boolean allowDisconnect(Object entity) {
        try {
            return BodyGuard.allowDisconnect(entity);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.allowDisconnect(entity);
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }

    public static boolean allowDriver(Object entity) {
        try {
            return BodyGuard.allowDriver(entity);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.allowDriver(entity);
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }

    public static boolean allowEntityAdd(Object manager, Object entityAccess) {
        try {
            return BodyGuard.allowEntityAdd(manager, entityAccess);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.allowEntityAdd(manager, entityAccess);
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }

    public static boolean allowHealth(Object entity, float value) {
        try {
            return BodyGuard.allowHealth(entity, value);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.allowHealth(entity, value);
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }

    public static boolean allowKnockback(Object entity, double strength, double dx, double dz) {
        try {
            return BodyGuard.allowKnockback(entity, strength, dx, dz);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.allowKnockback(entity, strength, dx, dz);
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }

    public static boolean allowPos(Object entity, double x, double y, double z) {
        try {
            return BodyGuard.allowPos(entity, x, y, z);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.allowPos(entity, x, y, z);
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }

    public static boolean allowRemove(Object entity, Object reason) {
        try {
            return BodyGuard.allowRemove(entity, reason);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.allowRemove(entity, reason);
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }

    public static boolean allowScreen(Object owner, Object screen) {
        try {
            return BodyGuard.allowScreen(owner, screen);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.allowScreen(owner, screen);
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }

    public static boolean allowStructuralRemove(Object entity) {
        try {
            return BodyGuard.allowStructuralRemove(entity);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.allowStructuralRemove(entity);
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }

    public static boolean allowVelocity(Object entity, double dx, double dy, double dz) {
        try {
            return BodyGuard.allowVelocity(entity, dx, dy, dz);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.allowVelocity(entity, dx, dy, dz);
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }

    public static boolean blockDeath(Object entity) {
        try {
            return BodyGuard.blockDeath(entity);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.blockDeath(entity);
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    public static boolean blockEntityHelper(Object entity) {
        try {
            return BodyGuard.blockEntityHelper(entity);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.blockEntityHelper(entity);
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    public static boolean blockKillPacket(Object listener) {
        try {
            return BodyGuard.blockKillPacket(listener);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.blockKillPacket(listener);
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    public static double canonicalX(Object entity, double raw) {
        try {
            return BodyGuard.canonicalX(entity, raw);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.canonicalX(entity, raw);
        } catch (RuntimeException | LinkageError e) {
            return raw;
        }
    }

    public static double canonicalY(Object entity, double raw) {
        try {
            return BodyGuard.canonicalY(entity, raw);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.canonicalY(entity, raw);
        } catch (RuntimeException | LinkageError e) {
            return raw;
        }
    }

    public static double canonicalZ(Object entity, double raw) {
        try {
            return BodyGuard.canonicalZ(entity, raw);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.canonicalZ(entity, raw);
        } catch (RuntimeException | LinkageError e) {
            return raw;
        }
    }

    public static void captureWorldMatrices(Object view, Object proj) {
        try {
            BodyGuard.captureWorldMatrices(view, proj);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
    }

    public static Iterable<?> filterEnumeration(Object source, Iterable<?> iterable) {
        try {
            return BodyGuard.filterEnumeration(source, iterable);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.filterEnumeration(source, iterable);
        } catch (RuntimeException | LinkageError e) {
            return iterable;
        }
    }

    public static boolean forceClientAlive(Object entity) {
        try {
            return BodyGuard.forceClientAlive(entity);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.forceClientAlive(entity);
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    public static float forcedHealth(Object entity) {
        try {
            return BodyGuard.forcedHealth(entity);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.forcedHealth(entity);
        } catch (RuntimeException | LinkageError e) {
            return 1.0F;
        }
    }

    public static Object revivedReason(Object entity, Object reason) {
        try {
            return BodyGuard.revivedReason(entity, reason);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.revivedReason(entity, reason);
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    public static void runEntityPositionFix(Object entity) {
        try {
            BodyGuard.runEntityPositionFix(entity);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
    }

    public static void runLevelTickHead(Object level) {
        hmbguard.Guardian.flush();
        try {
            BodyGuard.runLevelTickHead(level);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
    }

    public static void runLevelTickTail(Object level) {
        hmbguard.Guardian.flush();
        try {
            BodyGuard.runLevelTickTail(level);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
    }

    public static void runVisualComposite() {
        hmbguard.Guardian.flush();
        try {
            BodyGuard.runVisualComposite();
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
    }

    public static boolean skipRenderCancel(Object entity) {
        try {
            return BodyGuard.skipRenderCancel(entity);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.skipRenderCancel(entity);
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    public static boolean walkAllowed(ClassLoader game, String ownerName) {
        try {
            return BodyGuard.walkAllowed(game, ownerName);
        } catch (RuntimeException | LinkageError e) {
            mend();
        }
        try {
            return BodyGuard.walkAllowed(game, ownerName);
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }
}
