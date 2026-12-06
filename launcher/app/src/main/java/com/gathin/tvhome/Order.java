package com.gathin.tvhome;

import android.content.Context;
import android.util.AtomicFile;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The owner's own tile order, set with the reorder button and kept in the launcher's private files (order.txt).
 *
 * Saved tiles come first in this order; apps not in it (new installs) follow by the usual rule (dock_apps, cards,
 * alphabetical) and uninstalled ones simply drop out. The dock field is retained for existing files.
 *
 * Format, UTF-8 text: {@code tvhome-order 1}, then {@code dock <comma-separated dock_apps>}, then one tile key
 * (component, flattened short) per line. Older version 2 files also had a favorites count.
 * Both formats keep the same ranks; the first row now fills from those ranks.
 */
final class Order {

    private static final String TAG = "TvHome.Order";
    static final String FILE_NAME = "order.txt";
    private static final String MAGIC = "tvhome-order 1";
    private static final String MAGIC_FAVORITES = "tvhome-order 2";
    private static final String DOCK = "dock ";
    private static final String FAVORITES = "favorites ";

    /** dock_apps the order was saved under, comma-joined (package names cannot contain commas). */
    final String dock;
    final List<String> keys;

    Order(String dock, List<String> keys) {
        this.dock = dock;
        this.keys = Collections.unmodifiableList(new ArrayList<>(keys));
    }

    static String dockKey(List<String> dockApps) {
        return String.join(",", dockApps);
    }

    static String encode(Order order) {
        StringBuilder sb = new StringBuilder(MAGIC).append('\n').append(DOCK).append(order.dock).append('\n');
        for (String k : order.keys) sb.append(k).append('\n');
        return sb.toString();
    }

    /** The order in this text, or null when it is not one (wrong header, a blank or duplicate key). */
    static Order decode(String text) {
        if (text == null) return null;
        String[] lines = text.split("\n", -1);
        if (lines.length < 2 || !lines[1].startsWith(DOCK)) return null;
        int firstKey = 2;
        int favoriteCount = -1;
        if (lines[0].equals(MAGIC_FAVORITES)) {
            if (lines.length < 3 || !lines[2].startsWith(FAVORITES)) return null;
            try {
                favoriteCount = Integer.parseInt(lines[2].substring(FAVORITES.length()));
            } catch (NumberFormatException invalid) {
                return null;
            }
            if (favoriteCount < 0) return null;
            firstKey = 3;
        } else if (!lines[0].equals(MAGIC)) return null;
        List<String> keys = new ArrayList<>();
        for (int i = firstKey; i < lines.length; i++) {
            String k = lines[i];
            if (k.isEmpty()) {
                if (i == lines.length - 1) break;   // the trailing newline
                return null;
            }
            if (keys.contains(k)) return null;
            keys.add(k);
        }
        if (favoriteCount > keys.size()) return null;
        return new Order(lines[1].substring(DOCK.length()), keys);
    }

    /**
     * Rank of each saved key (0 = first), independent of the current default dock.
     * Tiles without a rank sort after every ranked one.
     */
    static Map<String, Integer> ranks(Order order) {
        Map<String, Integer> r = new HashMap<>();
        if (order == null) return r;
        for (int i = 0; i < order.keys.size(); i++) r.put(order.keys.get(i), i);
        return r;
    }

    /** Moves a top-row app below the first row, promoting the next app without reordering the others. */
    static boolean moveOutOfTopRow(List<String> keys, String key, int columns) {
        int from = keys.indexOf(key);
        if (from < 0 || from >= columns || keys.size() <= columns) return false;
        keys.add(columns, keys.remove(from));
        return true;
    }

    /** Sort step for two tiles: saved ones first in saved order, then 0 to fall through to the usual rule. */
    static int compare(Map<String, Integer> ranks, String keyA, String keyB) {
        Integer a = ranks.get(keyA), b = ranks.get(keyB);
        if (a == null && b == null) return 0;
        if (a == null) return 1;
        if (b == null) return -1;
        return Integer.compare(a, b);
    }

    // ---- file ------------------------------------------------------------------------------------

    static File file(Context ctx) {
        return new File(ctx.getFilesDir(), FILE_NAME);
    }

    /** The saved order, or null when there is none or it does not decode (then it is ignored, not deleted). */
    static Order load(File file) {
        if (!file.exists()) return null;
        try {
            Order o = decode(new String(new AtomicFile(file).readFully(), StandardCharsets.UTF_8));
            if (o == null) Log.w(TAG, file.getName() + " is not valid; ignored");
            return o;
        } catch (IOException e) {
            Log.w(TAG, "cannot read " + file.getName() + ": " + e);
            return null;
        }
    }

    /** Writes the order atomically. False (and a log line) when the write failed. */
    static boolean save(File file, Order order) {
        AtomicFile af = new AtomicFile(file);
        FileOutputStream out = null;
        try {
            out = af.startWrite();
            out.write(encode(order).getBytes(StandardCharsets.UTF_8));
            af.finishWrite(out);
            return true;
        } catch (IOException e) {
            Log.w(TAG, "cannot write " + file.getName() + ": " + e);
            if (out != null) af.failWrite(out);
            return false;
        }
    }
}
