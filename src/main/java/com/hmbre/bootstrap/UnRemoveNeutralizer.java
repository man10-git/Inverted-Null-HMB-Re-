package com.hmbre.bootstrap;

import com.hmbre.agent.UnRemoveAgentTransformer;
import com.hmbre.transform.UnRemoveRule;
import cpw.mods.modlauncher.api.NamedPath;
import cpw.mods.modlauncher.serviceapi.ILaunchPluginService;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;

import java.util.EnumSet;

/**
 * Phase 2b: ModLauncher-layer un-remove neutralizer.
 *
 * <p>Matches the shared {@link UnRemoveRule} against classes going through the ModLauncher
 * transformation pipeline (BEFORE/AFTER). See that class for the invariant and reasoning.
 *
 * <p><b>Coverage limit:</b> a launch plugin only sees classes that pass through the ModLauncher
 * pipeline. Classes defined directly by a mod's own classloader (e.g. through a
 * {@code defineClass} call) never appear here. Those are handled by the JVM agent
 * ({@code com.hmbre.agent.HmbAgent}), which sees every {@code defineClass} across all loaders.
 * This plugin is kept for the modlauncher-managed population and as a no-agent fallback.
 *
 * <p>This class runs in the service layer and must not depend on Minecraft/Forge classes.
 */
public class UnRemoveNeutralizer implements ILaunchPluginService {

    public static final String NAME = "hmbre_unremove";

    @Override
    public String name() {
        return NAME;
    }

    /**
     * Scans every class in both BEFORE and AFTER phases.
     * BEFORE: neutralize revive code statically present in a mod's class file.
     * AFTER: also catch revive code injected by another transformer.
     */
    @Override
    public EnumSet<Phase> handlesClass(Type classType, boolean isEmpty) {
        return EnumSet.of(Phase.BEFORE, Phase.AFTER);
    }

    @Override
    public void initializeLaunch(ITransformerLoader transformerLoader, NamedPath[] additionalPaths) {
        // Observable marker so tests/diagnostics can tell the agent-free path is live.
        System.setProperty("hmbre.launchplugin", "true");
    }

    @Override
    public int processClassWithFlags(Phase phase, ClassNode classNode, Type classType, String reason) {
        UnRemoveRule.Result result = UnRemoveRule.neutralize(classNode, null);
        int patched = result.patched;

        // Agent-free guard injection (see the class comment on why this is needed). Detected by
        // class + descriptor + method-name shape, never by mod names, and idempotent so running
        // the real JVM agent in addition is harmless.
        int guardSites = 0;
        try {
            guardSites = UnRemoveAgentTransformer.patchForLaunchPlugin(classNode);
        } catch (Throwable t) {
        }
        patched += guardSites;

        if (patched > 0) {
            return ComputeFlags.SIMPLE_REWRITE;
        }
        return ComputeFlags.NO_REWRITE;
    }

}
