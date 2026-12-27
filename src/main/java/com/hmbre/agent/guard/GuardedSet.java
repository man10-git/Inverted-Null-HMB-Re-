package com.hmbre.agent.guard;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.function.Predicate;

/**
 * v9 §2.1: 保護要素の除去を「成功を装って」無視する {@link HashSet}。
 * 非保護は完全に素通し。
 */
public class GuardedSet<E> extends HashSet<E> {

    private static final long serialVersionUID = 1L;

    public GuardedSet() {
        super();
    }

    public GuardedSet(Collection<? extends E> c) {
        super(c);
    }

    @Override
    public boolean remove(Object o) {
        try {
            if (Guards.block(o, "GuardedSet")) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return super.remove(o);
    }

    @Override
    public boolean removeAll(Collection<?> c) {
        try {
            if (!Prot.active) {
                return super.removeAll(c);
            }
            boolean changed = false;
            for (Object o : new ArrayList<>(c)) {
                if (Guards.block(o, "GuardedSet")) {
                    changed = true; // pretend
                } else {
                    changed |= super.remove(o);
                }
            }
            return changed;
        } catch (Throwable t) {
            return super.removeAll(c);
        }
    }

    @Override
    public boolean retainAll(Collection<?> c) {
        try {
            if (!Prot.active) {
                return super.retainAll(c);
            }
            List<E> keep = new ArrayList<>();
            for (E e : this) {
                if (Guards.block(e, "GuardedSet")) {
                    keep.add(e);
                }
            }
            boolean changed = super.retainAll(c);
            for (E e : keep) {
                if (!super.contains(e)) {
                    super.add(e);
                    changed = true;
                }
            }
            return changed;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public boolean removeIf(Predicate<? super E> filter) {
        try {
            if (!Prot.active) {
                return super.removeIf(filter);
            }
            List<E> keep = new ArrayList<>();
            for (E e : this) {
                if (Guards.block(e, "GuardedSet") && filter.test(e)) {
                    keep.add(e);
                }
            }
            boolean changed = super.removeIf(filter);
            for (E e : keep) {
                if (!super.contains(e)) {
                    super.add(e);
                    changed = true;
                }
            }
            return changed;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public void clear() {
        try {
            if (!Prot.active) {
                super.clear();
                return;
            }
            List<E> keep = new ArrayList<>();
            for (E e : this) {
                if (Guards.block(e, "GuardedSet.clear")) {
                    keep.add(e);
                }
            }
            if (keep.isEmpty()) {
                super.clear();
                return;
            }
            super.clear();
            super.addAll(keep);
        } catch (Throwable ignored) {
            super.clear();
        }
    }
}
