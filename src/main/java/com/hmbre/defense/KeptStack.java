package com.hmbre.defense;

import com.hmbre.guise.Guise;
import com.hmbre.guise.HeldStack;
import com.hmbre.item.FirewallItem;
import com.hmbre.item.OverrideSword;
import com.hmbre.util.RawReflect;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * FIREWALL or OVERRIDE in somebody's hands. The game asks every stack whether there is anything in it;
 * a mod that has the answer changed for an item makes it be gone everywhere, though nothing was taken
 * and nothing is to be put back. So the two lie in stacks that answer for themselves.
 */
public final class KeptStack {

    private static final MethodHandle MAKE = Guise.maker(HeldStack.class, ItemStack.class, "ItemStack$Held",
            Item.class, int.class, CompoundTag.class, CompoundTag.class, int.class)
            .asType(MethodType.methodType(ItemStack.class,
                    Item.class, int.class, CompoundTag.class, CompoundTag.class, int.class));
    private static final Class<?> TYPE = make(new ItemStack(net.minecraft.world.item.Items.STONE)).getClass();
    /** Not made public: Forge itself rewrites the uses of this field, and wants it private for that. */
    private static final MethodHandle ITEM = item();

    private KeptStack() {}

    private static MethodHandle item() {
        for (Field f : RawReflect.fields(ItemStack.class)) {
            if (f.getType() == Item.class && !Modifier.isStatic(f.getModifiers())) {
                try {
                    RawReflect.open(f);
                    return MethodHandles.lookup().unreflectGetter(f)
                            .asType(MethodType.methodType(Item.class, ItemStack.class));
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
        throw new IllegalStateException("no item in a stack");
    }

    private static ItemStack make(ItemStack from) {
        Item item = ITEM == null ? from.getItem() : raw(from);
        try {
            return (ItemStack) MAKE.invokeExact(item, from.count,
                    from.serializeCaps(), from.getTag(), from.getPopTime());
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /** What is in the stack, whatever it says itself. */
    static Item raw(ItemStack stack) {
        try {
            return (Item) ITEM.invokeExact(stack);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Whether it is one of the two, whatever the stack itself says. */
    static boolean is(ItemStack stack) {
        if (stack == null || stack.count <= 0) {
            return false;
        }
        Item item = raw(stack);
        return (item instanceof FirewallItem || item instanceof OverrideSword)
                && !com.hmbre.item.RelicLock.isLocked(stack);
    }

    /** Whether it answers for itself already. */
    public static boolean own(ItemStack stack) {
        return stack != null && stack.getClass() == TYPE;
    }

    /** The same thing as one that answers for itself; everything else comes back as it is. */
    static ItemStack of(ItemStack stack) {
        return is(stack) && !own(stack) ? make(stack) : stack;
    }
}
