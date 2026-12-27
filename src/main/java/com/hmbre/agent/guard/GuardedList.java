package com.hmbre.agent.guard;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Predicate;

/**
 * v9 §2.1: 保護要素の除去を「成功を装って」無視する {@link ArrayList}。
 * 対象が保護実体でなければ完全に素通し（ゼロコスト）。
 */
public class GuardedList<E> extends ArrayList<E> {

    private static final long serialVersionUID = 1L;

    public GuardedList() {
        super();
    }

    public GuardedList(Collection<? extends E> c) {
        super(c);
    }

    public GuardedList(int initialCapacity) {
        super(initialCapacity);
    }

    @Override
    public boolean remove(Object o) {
        try {
            if (Guards.block(o, "GuardedList")) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return super.remove(o);
    }

    @Override
    public E remove(int index) {
        try {
            E cur = index >= 0 && index < size() ? get(index) : null;
            if (cur != null && Guards.block(cur, "GuardedList")) {
                return cur; // pretend removed, keep it
            }
        } catch (Throwable ignored) {
        }
        return super.remove(index);
    }

    @Override
    public boolean removeAll(Collection<?> c) {
        try {
            if (!Prot.active) {
                return super.removeAll(c);
            }
            boolean changed = false;
            for (Object o : new ArrayList<>(c)) {
                if (!Guards.block(o, "GuardedList")) {
                    changed |= super.remove(o);
                } else {
                    changed = true; // pretend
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
            // Protected elements must never be dropped by a foreign retainAll.
            List<E> keepProtected = new ArrayList<>();
            for (E e : this) {
                if (Guards.block(e, "GuardedList")) {
                    keepProtected.add(e);
                }
            }
            boolean changed = super.retainAll(c);
            for (E e : keepProtected) {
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
                if (Guards.block(e, "GuardedList") && filter.test(e)) {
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
            if (!Prot.active || Guards.blockedCount() < 0) {
                super.clear();
                return;
            }
            List<E> keep = new ArrayList<>();
            for (E e : this) {
                if (Guards.block(e, "GuardedList.clear")) {
                    keep.add(e);
                }
            }
            super.clear();
            super.addAll(keep);
        } catch (Throwable ignored) {
            super.clear();
        }
    }
}
