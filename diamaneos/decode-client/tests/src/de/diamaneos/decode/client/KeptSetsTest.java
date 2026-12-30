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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

import java.lang.ref.Reference;
import java.util.Arrays;
import java.util.Collections;

/** Which finished sets of images keep their pixels for a later show. */
@RunWith(JUnit4.class)
public class KeptSetsTest {
    private final Object mA = new Object();
    private final Object mB = new Object();
    private final Object mC = new Object();

    @Test
    public void pastTheLimit_theOnesShownLongestAgoLetGo() {
        final KeptSets<Object> kept = new KeptSets<>(100);
        assertTrue(kept.keep(mA, 40).isEmpty());
        assertTrue(kept.keep(mB, 60).isEmpty());
        assertEquals(100, kept.pixels());
        assertEquals(Collections.singletonList(mA), kept.keep(mC, 10));
        assertEquals(70, kept.pixels());
        assertEquals(Arrays.asList(mB, mC), kept.keep(mA, 100));
        assertEquals(100, kept.pixels());
    }

    @Test
    public void aSetShownAgain_letsGoAfterTheOthers() {
        final KeptSets<Object> kept = new KeptSets<>(100);
        kept.keep(mA, 50);
        kept.keep(mB, 50);
        kept.shown(mA);
        assertEquals(Collections.singletonList(mB), kept.keep(mC, 50));
        // One that keeps nothing is not added by a show.
        kept.shown(mB);
        assertEquals(100, kept.pixels());
    }

    @Test
    public void aSetOverTheLimit_letsGoItself() {
        final KeptSets<Object> kept = new KeptSets<>(100);
        assertEquals(Collections.singletonList(mA), kept.keep(mA, 101));
        assertEquals(0, kept.pixels());
    }

    @Test
    public void theSameSetAgain_countsOnce_andNoPixelsAreNotKept() {
        final KeptSets<Object> kept = new KeptSets<>(100);
        kept.keep(mA, 60);
        assertTrue(kept.keep(mA, 70).isEmpty());
        assertEquals(70, kept.pixels());
        assertTrue(kept.keep(mA, 0).isEmpty());
        assertEquals(0, kept.pixels());
        kept.keep(mB, 30);
        kept.remove(mB);
        assertEquals(0, kept.pixels());
    }

    @Test
    public void aSetNobodyHolds_countsNoMore() throws Exception {
        final KeptSets<Object> kept = new KeptSets<>(100);
        kept.keep(mA, 40);
        kept.keep(new Object(), 60);
        for (int i = 0; i < 50 && kept.pixels() > 40; i++) {
            System.gc();
            Thread.sleep(20);
        }
        assertEquals(40, kept.pixels());
        assertTrue(kept.keep(mB, 60).isEmpty());
        Reference.reachabilityFence(mA);
    }
}
