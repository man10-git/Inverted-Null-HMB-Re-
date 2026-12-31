package com.hmbre.guise;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** A stack that says itself what is in it, see {@link com.hmbre.defense.KeptStack}. A pattern: {@link Guise}. */
public final class HeldStack extends ItemStack {

    private final Item own;

    public HeldStack(Item item, int count, CompoundTag caps, CompoundTag tag, int popTime) {
        super(item, count, caps);
        this.own = item;
        if (tag != null) {
            this.setTag(tag.copy());
        }
        this.setPopTime(popTime);
    }

    @Override
    public boolean isEmpty() {
        return this.count <= 0;
    }

    @Override
    public Item getItem() {
        // asked before this object is complete as well: the game's own answer is right then
        return this.count <= 0 ? Items.AIR : this.own != null ? this.own : super.getItem();
    }

    @Override
    public int getCount() {
        return Math.max(0, this.count);
    }

    @Override
    public ItemStack copy() {
        return this.copyWithCount(this.count);
    }

    @Override
    public ItemStack copyWithCount(int count) {
        return this.count <= 0 ? EMPTY
                : new HeldStack(this.own, count, this.serializeCaps(), this.getTag(), this.getPopTime());
    }

    @Override
    public ItemStack copyAndClear() {
        ItemStack copy = this.copy();
        this.count = 0;
        return copy;
    }

    @Override
    public ItemStack split(int count) {
        int n = Math.min(count, this.getCount());
        ItemStack part = this.copyWithCount(n);
        this.count -= n;
        return part;
    }
}
