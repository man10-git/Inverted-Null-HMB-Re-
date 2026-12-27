package com.hmbre.agent.guard;

import java.util.Iterator;

/**
 * v9 §2.1 / §2.3: 呼び出し元の信頼判定（deny-by-default、クラス単位でキャッシュ）。
 *
 * <p>バニラ・Forge・ModLauncher・JDK・HMB 自身だけを信頼する。それ以外（他 MOD、独自ローダを
 * 含む）は不信。{@code ClassValue} でクラス単位に結果をキャッシュするので、実コストは
 * スタックの走査だけ。
 *
 * <p>「保護対象への破壊」にだけ使う。保護対象が居ない（{@link Prot#active} が偽）なら
 * 呼ばれない前提なので、コストは問題にならない。
 */
public final class Trust {

    private Trust() {}

    private static final StackWalker WALKER =
            StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private static final ClassLoader SELF = Trust.class.getClassLoader();
    private static volatile ClassLoader GAME;
    /** 1 フレームでも不信なら拒否（v9 §2.3）。 */
    private static final ClassValue<Boolean> TRUSTED = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> c) {
            String n = c.getName();
            ClassLoader l = c.getClassLoader();
            if (l == null || l == SELF) {
                return Boolean.TRUE; // bootstrap / JDK / agent
            }
            if (n.startsWith("com.hmbre.")) {
                return Boolean.TRUE; // our own code
            }
            ClassLoader game = GAME;
            if (game != null && l == game && n.startsWith("net.minecraft.")) {
                return Boolean.TRUE; // genuine vanilla
            }
            return Boolean.valueOf(
                    n.startsWith("net.minecraftforge.")
                            || n.startsWith("cpw.mods.")
                            || n.startsWith("org.spongepowered.")
                            || n.startsWith("com.mojang.")
                            || n.startsWith("org.lwjgl.")
                            || n.startsWith("org.slf4j.")
                            || n.startsWith("org.apache.")
                            || n.startsWith("org.jetbrains.")
                            || n.startsWith("org.joml.")
                            || n.startsWith("it.unimi.")
                            || n.startsWith("com.google.")
                            || n.startsWith("java.")
                            || n.startsWith("javax.")
                            || n.startsWith("jdk.")
                            || n.startsWith("sun.")
                            || n.startsWith("io.netty.")
                            || n.startsWith("kotlin.")
                            || n.startsWith("scala."));
        }
    };

    /** Game classloader を登録（バニラ判定用）。起動時に1回。 */
    public static void setGameLoader(ClassLoader loader) {
        if (loader != null) {
            GAME = loader;
        }
    }

    /** 現在のスレッドのスタックがすべて信頼できるか（HMB 自身のフレームを除いて判定）。 */
    public static boolean callerTrusted() {
        try {
            Boolean ok = WALKER.walk(frames -> {
                Iterator<StackWalker.StackFrame> it = frames.iterator();
                if (!it.hasNext()) {
                    return Boolean.TRUE;
                }
                it.next(); // Guard*/Guarded* 自身
                while (it.hasNext()) {
                    StackWalker.StackFrame f = it.next();
                    Class<?> c = f.getDeclaringClass();
                    String n = c.getName();
                    if (n.startsWith("com.hmbre.agent.")) {
                        continue; // our guard frames
                    }
                    if (!TRUSTED.get(c).booleanValue()) {
                        return Boolean.FALSE;
                    }
                    if (n.startsWith("net.minecraft.") || n.startsWith("com.hmbre.")) {
                        // genuine game or our mod: the rest of the stack may be a mod calling
                        // through vanilla, so keep walking until the outermost frame.
                    }
                }
                return Boolean.TRUE;
            });
            return Boolean.TRUE.equals(ok);
        } catch (Throwable t) {
            return true; // fail-open (v9 §2.1-5)
        }
    }

}
