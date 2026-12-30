/*
 * Copyright (C) 2026 DiamaneOS
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package de.diamaneos.decode.client;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * Which finished sets of images keep their pixels for a later show: the ones shown last, up to a number of pixels for
 * all sets together. The sets are held weakly: one nobody can show again does not count any more. Plain Java, tested
 * on the host. Thread-safe.
 */
final class KeptSets<T> {
    private static final class Kept<T> extends WeakReference<T> {
        final long mPixels;

        Kept(T set, long pixels) {
            super(set);
            mPixels = pixels;
        }
    }

    private final long mMaxPixels;
    private final List<Kept<T>> mKept = new ArrayList<>(); // the one shown last is last, guarded by this

    KeptSets(long maxPixels) {
        mMaxPixels = maxPixels;
    }

    /** {@code set} keeps {@code pixels} from now on. The sets that must let go of theirs for it, maybe itself. */
    synchronized List<T> keep(T set, long pixels) {
        take(set);
        if (pixels > 0) {
            mKept.add(new Kept<>(set, pixels));
        }
        final List<T> letGo = new ArrayList<>();
        for (long total = pixels(); total > mMaxPixels; ) {
            final Kept<T> oldest = mKept.remove(0);
            total -= oldest.mPixels;
            final T old = oldest.get();
            if (old != null) {
                letGo.add(old);
            }
        }
        return letGo;
    }

    /** {@code set} is shown again: the others let go before it. */
    synchronized void shown(T set) {
        final Kept<T> kept = take(set);
        if (kept != null) {
            mKept.add(kept);
        }
    }

    /** {@code set} keeps nothing any more. */
    synchronized void remove(T set) {
        take(set);
    }

    /** The pixels all sets keep. */
    synchronized long pixels() {
        mKept.removeIf(k -> k.get() == null);
        long total = 0;
        for (Kept<T> k : mKept) {
            total += k.mPixels;
        }
        return total;
    }

    private Kept<T> take(T set) {
        for (int i = 0; i < mKept.size(); i++) {
            if (mKept.get(i).get() == set) {
                return mKept.remove(i);
            }
        }
        return null;
    }
}
