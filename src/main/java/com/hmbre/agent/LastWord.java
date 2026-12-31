package com.hmbre.agent;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

/**
 * Of several agents that change a class, the one that came last has the last word: another mod's could
 * write into the classes of this mod after they were put right. So this mod attaches a second time
 * once all others are there, and looks at its own classes again.
 */
final class LastWord implements ClassFileTransformer {

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> loaded,
                            ProtectionDomain domain, byte[] code) {
        return OwnCode.is(className) ? UnRemoveAgentTransformer.own(loader, className, loaded, code) : null;
    }
}
