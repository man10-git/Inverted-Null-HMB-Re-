package com.hmbre.bootstrap;

import cpw.mods.modlauncher.api.IEnvironment;
import cpw.mods.modlauncher.api.ITransformationService;
import cpw.mods.modlauncher.api.ITransformer;
import cpw.mods.modlauncher.api.IncompatibleEnvironmentException;

import java.util.List;
import java.util.Set;

/**
 * ModLauncher サービス層への「乗車券」。
 *
 * <p>FML の ModDirTransformerDiscoverer は mods フォルダ内の jar を
 * transformer レイヤーに載せる条件として
 * {@code META-INF/services/cpw.mods.modlauncher.api.ITransformationService}
 * の存在を要求する（他の mod でも使われる経路）。
 * このサービスが発見されると本 mod の jar 全体がサービス層に参加し、
 * 同梱の {@link UnRemoveNeutralizer}（ILaunchPluginService）が
 * ServiceLoader 経由で LaunchPluginHandler に拾われる。
 *
 * <p>トランスフォーム自体は行わないため {@link #transformers()} は空リストを返す。
 * このクラスも Minecraft/Forge クラスに依存してはならない。
 */
public class HmbBootstrapService implements ITransformationService {

    public static final String NAME = "hmbre_bootstrap";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public void initialize(IEnvironment environment) {
    }

    @Override
    public void onLoad(IEnvironment environment, Set<String> otherServices) throws IncompatibleEnvironmentException {
        // 特に競合チェックは不要。何もしない。
    }

    @Override
    public List<ITransformer> transformers() {
        return List.of();
    }
}