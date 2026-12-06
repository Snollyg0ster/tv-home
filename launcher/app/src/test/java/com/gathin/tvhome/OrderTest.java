package com.gathin.tvhome;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Plain JVM tests for the saved tile order: file format, dock_apps reset and the sort step. */
public class OrderTest {

    private static final List<String> DOCK = Arrays.asList("com.plexapp.android", "com.netflix.ninja");

    @Test
    public void roundTrips() {
        Order o = new Order(Order.dockKey(DOCK), Arrays.asList("b/.B", "a/.A", "c/.C"));
        Order back = Order.decode(Order.encode(o));
        assertEquals(o.dock, back.dock);
        assertEquals(o.keys, back.keys);
    }

    @Test
    public void migratesLegacyPartialFavoritesWithoutChangingTileRanks() {
        Order restored = Order.decode("tvhome-order 2\ndock x\nfavorites 1\nb/.B\na/.A\nc/.C\n");
        assertEquals(Arrays.asList("b/.B", "a/.A", "c/.C"), restored.keys);
        assertEquals("tvhome-order 1\ndock x\nb/.B\na/.A\nc/.C\n", Order.encode(restored));
    }

    @Test
    public void removingFromFavoritesPromotesTheFirstGridApp() {
        List<String> keys = new ArrayList<>(Arrays.asList("a/.A", "b/.B", "c/.C", "d/.D", "e/.E"));
        assertTrue(Order.moveOutOfTopRow(keys, "b/.B", 3));
        assertEquals(Arrays.asList("a/.A", "c/.C", "d/.D", "b/.B", "e/.E"), keys);
    }

    @Test
    public void leavesOrderIntactWhenThereIsNoGridAppOrTheTileIsAlreadyBelow() {
        List<String> row = new ArrayList<>(Arrays.asList("a/.A", "b/.B"));
        assertFalse(Order.moveOutOfTopRow(row, "a/.A", 2));
        assertFalse(Order.moveOutOfTopRow(row, "b/.B", 1));
        assertFalse(Order.moveOutOfTopRow(row, "gone/.Lost", 1));
        assertEquals(Arrays.asList("a/.A", "b/.B"), row);
    }

    @Test
    public void emptyOrderRoundTrips() {
        Order back = Order.decode(Order.encode(new Order("", Collections.emptyList())));
        assertEquals("", back.dock);
        assertTrue(back.keys.isEmpty());
    }

    @Test
    public void rejectsWhatIsNotAnOrder() {
        assertNull(Order.decode(null));
        assertNull(Order.decode(""));
        assertNull(Order.decode("{\"version\":2}"));
        assertNull(Order.decode("tvhome-order 2\ndock x\na/.A\n"));
        assertNull(Order.decode("tvhome-order 1\na/.A\n"));                 // no dock line
        assertNull(Order.decode("tvhome-order 1\ndock x\na/.A\n\nb/.B\n"));  // blank key in the middle
        assertNull(Order.decode("tvhome-order 1\ndock x\na/.A\na/.A\n"));    // duplicate key
    }

    @Test
    public void ranksFollowTheSavedOrder() {
        Order o = new Order(Order.dockKey(DOCK), Arrays.asList("b/.B", "a/.A"));
        Map<String, Integer> r = Order.ranks(o);
        assertEquals(Integer.valueOf(0), r.get("b/.B"));
        assertEquals(Integer.valueOf(1), r.get("a/.A"));
    }

    @Test
    public void legacyDockMetadataDoesNotInvalidateSavedRanks() {
        Order o = new Order(Order.dockKey(DOCK), Arrays.asList("b/.B", "a/.A"));
        Order restored = Order.decode(Order.encode(o));
        assertEquals(Integer.valueOf(0), Order.ranks(restored).get("b/.B"));
        assertTrue(Order.ranks(null).isEmpty());
    }

    @Test
    public void savedTilesComeFirstAndNewOnesKeepTheirOrderAfter() {
        Order o = new Order(Order.dockKey(DOCK), Arrays.asList("c/.C", "a/.A", "gone/.Gone"));
        Map<String, Integer> r = Order.ranks(o);
        // "n" and "m" are new installs: unranked, so the usual rule (here: list order) decides between them.
        List<String> tiles = new ArrayList<>(Arrays.asList("m/.M", "a/.A", "n/.N", "c/.C"));
        List<String> usual = new ArrayList<>(tiles);
        tiles.sort((x, y) -> {
            int c = Order.compare(r, x, y);
            return c != 0 ? c : Integer.compare(usual.indexOf(x), usual.indexOf(y));
        });
        assertEquals(Arrays.asList("c/.C", "a/.A", "m/.M", "n/.N"), tiles);
    }
}
