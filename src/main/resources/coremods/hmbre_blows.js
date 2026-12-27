// A protected player is invulnerable, so the game drops a blow before any event tells of it.
// The first thing ServerPlayer.hurt does is to mention the blow. Nothing else is changed by this.
var ASMAPI = Java.type('net.minecraftforge.coremod.api.ASMAPI');
var Opcodes = Java.type('org.objectweb.asm.Opcodes');
var InsnList = Java.type('org.objectweb.asm.tree.InsnList');
var VarInsnNode = Java.type('org.objectweb.asm.tree.VarInsnNode');

function initializeCoreMod() {
    return {
        'hmbre_blows': {
            'target': {
                'type': 'METHOD',
                'class': 'net.minecraft.server.level.ServerPlayer',
                'methodName': 'm_6469_',
                'methodDesc': '(Lnet/minecraft/world/damagesource/DamageSource;F)Z'
            },
            'transformer': function (method) {
                var list = new InsnList();
                list.add(new VarInsnNode(Opcodes.ALOAD, 0));
                list.add(new VarInsnNode(Opcodes.ALOAD, 1));
                list.add(new VarInsnNode(Opcodes.FLOAD, 2));
                list.add(ASMAPI.buildMethodCall('com/hmbre/defense/FirewallReport', 'blow',
                    '(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/damagesource/DamageSource;F)V',
                    ASMAPI.MethodType.STATIC));
                method.instructions.insert(list);
                return method;
            }
        }
    };
}
