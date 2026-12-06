package com.gathin.tvhome;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.LruCache;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;

/**
 * App tiles. The top row is the first {@link MainActivity#COLUMNS} apps in the same contiguous order
 * as the rest of the grid. An explicit saved order takes precedence over theme defaults.
 */
public class AppAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    interface TileListener {
        void onTileFocused(int position, View card);
        void onTileArtworkChanged(int position);
        boolean onTileLongPressed(int position, View card);

        /** Called for a D-pad direction key on a tile. Return true when handled (focus stays put). */
        boolean onTileVerticalKey(int position, int keyCode);

        void onLibraryRequested();
        void onLibraryFocused();
        void onLibraryUp();
        void onWatchNextRequested(WatchNext.Entry entry);
    }

    static final class Entry {
        static final int APP = 0, HOME_SETTINGS = 1, CARD = 2;

        final int kind;
        final String label;
        final ComponentName component;
        final String pkg;
        final ResolveInfo info;
        /** Text under the tile when it is focused in the grid: the label, plus the caption for a card. */
        final String name;
        final int accent;

        Entry(int kind, String label, ComponentName component, ResolveInfo info, String caption, int accent) {
            this.kind = kind;
            this.label = label;
            this.component = component;
            this.pkg = component.getPackageName();
            this.info = info;
            this.name = caption == null ? label : label + " \u00B7 " + caption;
            this.accent = accent;
        }
    }

    private static final class Artwork {
        final Drawable banner;
        final Drawable icon;
        final int ambient;

        Artwork(Drawable banner, Drawable icon, int ambient) {
            this.banner = banner;
            this.icon = icon;
            this.ambient = ambient;
        }
    }

    private static final int ARTWORK_CACHE_BYTES = 2 * 1024 * 1024;
    private static final int FALLBACK_AMBIENT = 0xFF444444;

    static final float FOCUS_SCALE = 1.10f;
    private static final DecelerateInterpolator FOCUS_EASE = new DecelerateInterpolator();
    /** Design size of a tile (dp); tiles shrink from here when the columns don't fit, see tileWidthPx. */
    static final float DESIGN_W_DP = 180f, DESIGN_H_DP = 101f;

    /**
     * Tile width for a grid of this inner width: the cell minus room for the focus zoom and the glass
     * highlight, capped at the design size so 4 columns on a 1080p TV look exactly as before.
     */
    static int tileWidthPx(int innerWidthPx, int columns, float density) {
        int design = Math.round(DESIGN_W_DP * density);
        if (innerWidthPx <= 0 || columns <= 0) return design;
        int cell = innerWidthPx / columns;
        int fit = (int) ((cell - 12 * density) / FOCUS_SCALE);
        return Math.max(Math.round(80 * density), Math.min(design, fit));
    }

    static int tileHeightPx(int tileWidthPx) {
        return Math.round(tileWidthPx * DESIGN_H_DP / DESIGN_W_DP);
    }

    /** Height of one grid item: the tile, the name label under it and the item's own padding. */
    static int itemHeightPx(int tileHeightPx, float density) {
        return itemHeightPx(tileHeightPx, true, density);
    }

    /** The same for either layout: the plain grid (dock_row false) uses the compact spacing. */
    static int itemHeightPx(int tileHeightPx, boolean dockRow, float density) {
        return tileHeightPx + Math.round((dockRow ? ITEM_EXTRA_DP : COMPACT_ITEM_EXTRA_DP) * density);
    }

    /**
     * dock_row false: 4dp padding above and below, a 4dp gap and a 20dp name label, and 16dp kept under the last
     * row. The plain grid fits more rows on the screen, and with item_app.xml's roomier spacing the tiles came
     * out small with wide gaps between them.
     */
    static final float COMPACT_ITEM_EXTRA_DP = 4 + 4 + 4 + 20;
    static final float COMPACT_BOTTOM_ROOM_DP = 16;

    /** item_app.xml: 8dp padding above and below, a 7dp gap and the 22dp name label under the tile. */
    static final float ITEM_EXTRA_DP = 45;
    /** DockDecoration's offsets above and below the dock row. */
    static final float DOCK_EXTRA_DP = 6 + 12;
    /** Room kept under the last row rows_below_dock asks for (MainActivity places the dock with the same). */
    static final float BOTTOM_ROOM_DP = 30;
    /** Room kept above the dock for the dock title (48sp hero name plus its 40dp gap) when dock_title is on. */
    static final float TITLE_ROOM_DP = 104;
    /** dock_row false: room above the first row for its zoom and glass (MainActivity places the grid with it). */
    static final float TOP_ROOM_DP = 12;

    /**
     * Tile width that fits the columns across and, with rows_below_dock > 0, the dock (with its title above it,
     * if shown) plus that many rows down the grid's height; the smaller wins. With rows_below_dock = 0, or before
     * the grid has a height, only the width counts, as before. Without this, 2 or 3 rows below the dock did not
     * fit: the dock was pushed to the top and its title drew over the clock. With dock_row false there is no band
     * or title to make room for: the first row plus rows_below_dock rows fit under a small top margin.
     */
    static int tileWidthPx(int innerWidthPx, int gridHeightPx, int columns, int rowsBelowDock, boolean dockTitle,
                           boolean dockRow, float density) {
        int w = tileWidthPx(innerWidthPx, columns, density);
        if (gridHeightPx <= 0 || rowsBelowDock <= 0) return w;
        float reserved = (dockRow ? DOCK_EXTRA_DP + BOTTOM_ROOM_DP + (dockTitle ? TITLE_ROOM_DP : 0)
                : TOP_ROOM_DP + COMPACT_BOTTOM_ROOM_DP) * density;
        float perItem = (gridHeightPx - reserved) / (rowsBelowDock + 1);
        float tileH = perItem - (dockRow ? ITEM_EXTRA_DP : COMPACT_ITEM_EXTRA_DP) * density;
        int byHeight = Math.round(tileH * DESIGN_W_DP / DESIGN_H_DP);
        // Shrink at most to MIN_HEIGHT_FIT of the width-only size. Below that the tiles look lost in their wide
        // columns (2 rows under a titled dock came out at 80dp); the rows that still don't fit run off the bottom
        // and scroll, and MainActivity keeps the title's room above the dock.
        return Math.max(Math.max(Math.round(80 * density), Math.round(w * MIN_HEIGHT_FIT)), Math.min(w, byHeight));
    }

    /** The smallest share of the width-only tile size that fitting rows_below_dock into the height may go to. */
    static final float MIN_HEIGHT_FIT = 0.85f;

    private final Context ctx;
    private final int rowsBelowDock;
    private final boolean dockTitle;
    /** The owner's saved order (reorder button, Order): key -> rank. Empty when there is none or it no longer applies. */
    private Map<String, Integer> savedRanks = Collections.emptyMap();
    private final TileListener listener;
    private List<WatchNext.Entry> watchNext = Collections.emptyList();
    private final int dockSize;
    /** config dock_row: false shows a single plain grid with names. */
    private final boolean dockRow;
    /** cinematic_home: only then does a launch record the last-opened app the shelf uses. */
    private final boolean cinematic;
    /** Dock order (config.xml dock_apps, or a theme's config.json). */
    private final List<String> favourites;
    /** Never shown as tiles (res/values/config.xml, hidden_apps). */
    private final Set<String> hidden;
    private final boolean animations;
    private final boolean advancedEffects;
    private final boolean showLibrary;
    /** Packages with a leanback entry at the last reload(): their tiles launch with the leanback category. */
    private Set<String> leanbackPackages = new HashSet<>();
    private final boolean showHomeSettings;
    /** Calmer motion for weak GPUs (config.xml, reduced_motion): no overshoot, shorter fades. */
    private final boolean reducedMotion;
    /** Package to the action its tile sends instead of the start screen (config.xml, launch_actions). */
    private final Map<String, String> launchActions;
    /** Tile names and bundled banners that replace the app's own (config.xml, app_labels and app_banners). */
    private final Map<String, String> appLabels, appBanners;
    private final List<Entry> items = new ArrayList<>();
    private final ExecutorService tileArtworkExecutor;
    private final Handler artworkHandler = new Handler(Looper.getMainLooper());
    private final Runnable loadArtwork = this::loadNextArtwork;
    private final Set<Holder> attachedTiles = new LinkedHashSet<>();
    private Set<Entry> artworkEntries = Collections.emptySet();
    private Catalog artworkCatalog;
    private boolean artworkLoading;
    private boolean artworkScheduled;
    private boolean artworkVisible;
    private boolean artworkScrolling;
    private boolean artworkClosed;
    private final LruCache<Entry, Artwork> artworkCache = new LruCache<Entry, Artwork>(ARTWORK_CACHE_BYTES) {
        @Override protected int sizeOf(Entry key, Artwork art) {
            return Math.max(4096, drawableBytes(art.banner) + drawableBytes(art.icon));
        }
    };

    AppAdapter(Context ctx, TileListener listener, int dockSize, Config cfg, ExecutorService tileArtworkExecutor) {
        this.ctx = ctx;
        this.listener = listener;
        this.dockSize = dockSize;
        this.tileArtworkExecutor = tileArtworkExecutor;
        this.favourites = cfg.dockApps;
        this.hidden = new HashSet<>(cfg.hiddenApps);
        this.animations = cfg.animations;
        this.advancedEffects = cfg.animations && cfg.advancedEffects;
        this.showHomeSettings = cfg.showHomeSettingsShortcut;
        this.showLibrary = cfg.appLibrary;
        this.reducedMotion = cfg.reducedMotion;
        this.rowsBelowDock = cfg.rowsBelowDock;
        this.dockTitle = cfg.dockTitle;
        this.dockRow = cfg.dockRow;
        this.cinematic = cfg.cinematicHome;
        this.launchActions = cfg.launchActions;
        this.appLabels = cfg.appLabels;
        this.appBanners = cfg.appBanners;
        // Tiles keep their identity across reload(), so a focused tile stays on its app instead of
        // its view being rebound to whatever app now sits in that slot.
        setHasStableIds(true);
    }

    /**
     * Rebuilds the tiles. A shown module card stands in for every tile of its package (same component,
     * so focus follows it); hidden_apps wins over a card, and a card's package in dock_apps takes that slot.
     */
    static final class Catalog {
        final List<Entry> entries;
        final Set<String> leanbackPackages;

        Catalog(List<Entry> entries, Set<String> leanbackPackages) {
            this.entries = entries;
            this.leanbackPackages = leanbackPackages;
        }
    }

    Catalog scan(List<Cards.Card> cards, Catalog previous, Set<String> changedPackages) {
        PackageManager pm = ctx.getPackageManager();
        Map<ComponentName, Entry> existing = new HashMap<>();
        if (previous != null) {
            for (Entry entry : previous.entries) {
                if (!changedPackages.contains(entry.pkg)) existing.put(entry.component, entry);
            }
        }
        Intent probe = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        List<ResolveInfo> found = new ArrayList<>(pm.queryIntentActivities(probe, 0));
        Set<String> tvPackages = new HashSet<>();
        for (ResolveInfo ri : found) if (ri.activityInfo != null) tvPackages.add(ri.activityInfo.packageName);

        LibraryApps.Choices choices = showLibrary ? LibraryApps.loadChoices(ctx) : null;
        Set<String> added = choices != null ? choices.added : Collections.emptySet();
        Set<String> removed = choices != null ? choices.removed : Collections.emptySet();
        if (!showLibrary || !added.isEmpty()) {
            Set<String> seen = new HashSet<>(tvPackages);
            for (ResolveInfo ri : pm.queryIntentActivities(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
                if (ri.activityInfo == null || ri.activityInfo.applicationInfo == null) continue;
                String name = ri.activityInfo.packageName;
                if ((!showLibrary || added.contains(name)) && seen.add(name)) {
                    found.add(ri);
                }
            }
        }
        Map<String, Cards.Card> cardByPkg = new HashMap<>();
        for (Cards.Card c : cards) cardByPkg.put(c.pkg, c);
        List<Entry> fresh = new ArrayList<>();
        // Some system apps declare two leanback entry points under one name (Sony's Timers & Clock on the
        // BRAVIA VU31), which would show as two identical tiles: keep the first per package and label.
        Set<String> seen = new HashSet<>();
        for (ResolveInfo ri : found) {
            if (ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(ctx.getPackageName()) || !ri.activityInfo.exported) continue;
            if (showLibrary && !LibraryApps.visible(tvPackages.contains(pkg), hidden.contains(pkg),
                    added.contains(pkg), removed.contains(pkg))) continue;
            ComponentName component = new ComponentName(pkg, ri.activityInfo.name);
            Cards.Card card = cardByPkg.get(pkg);
            if (card != null && !card.component.equals(component)) continue;   // the card stands in for this tile
            // Same cleaner as the card prompt: an app label with a bidi override or line separator must not
            // redraw the tile name as something else (#117).
            String label = card != null ? card.label : Cards.cleanLabel(
                    appLabels.containsKey(pkg) ? appLabels.get(pkg) : String.valueOf(ri.loadLabel(pm)), pkg);
            if (!seen.add(pkg + '\n' + label)) continue;
            Entry old = existing.get(component);
            if (old != null && old.kind == Entry.APP && card == null && old.label.equals(label)) {
                fresh.add(old);
                continue;
            }
            if (card != null) {
                fresh.add(new Entry(Entry.CARD, label, component, ri, card.caption, card.accent));
            } else {
                fresh.add(new Entry(Entry.APP, label, component, ri, null, 0));
            }
        }
        if (showHomeSettings && pm.resolveActivity(new Intent(Settings.ACTION_HOME_SETTINGS), 0) != null) {
            fresh.add(new Entry(Entry.HOME_SETTINGS, ctx.getString(R.string.home_settings),
                    new ComponentName(ctx, HomeSettingsActivity.class), null, null, 0));
        }
        return new Catalog(fresh, tvPackages);
    }

    void applyCatalog(Catalog catalog) {
        if (catalog == null) return;
        if (artworkCatalog != catalog) {
            artworkCatalog = catalog;
            artworkEntries = new HashSet<>(catalog.entries);
            for (Entry entry : artworkCache.snapshot().keySet()) {
                if (!artworkEntries.contains(entry)) artworkCache.remove(entry);
            }
        }
        leanbackPackages = catalog.leanbackPackages;
        List<Entry> fresh = new ArrayList<>(catalog.entries);
        Collections.sort(fresh, (a, b) -> {
            if (a.kind == Entry.HOME_SETTINGS || b.kind == Entry.HOME_SETTINGS) {
                return Boolean.compare(a.kind == Entry.HOME_SETTINGS, b.kind == Entry.HOME_SETTINGS);
            }
            // The owner's own order first; tiles it does not know (new installs) follow by the rule below.
            int saved = Order.compare(savedRanks, a.component.flattenToShortString(), b.component.flattenToShortString());
            if (saved != 0) return saved;
            int fa = favourites.indexOf(a.pkg), fb = favourites.indexOf(b.pkg);
            if (fa >= 0 || fb >= 0) {
                if (fa < 0) return 1;
                if (fb < 0) return -1;
                return Integer.compare(fa, fb);
            }
            // Cards come right after the configured dock apps, before the alphabetical grid.
            boolean ca = a.kind == Entry.CARD, cb = b.kind == Entry.CARD;
            if (ca != cb) return ca ? -1 : 1;
            return a.label.compareToIgnoreCase(b.label);
        });

        androidx.recyclerview.widget.DiffUtil.DiffResult changes =
                androidx.recyclerview.widget.DiffUtil.calculateDiff(new androidx.recyclerview.widget.DiffUtil.Callback() {
                    @Override public int getOldListSize() { return items.size(); }
                    @Override public int getNewListSize() { return fresh.size(); }
                    @Override public boolean areItemsTheSame(int oldPos, int newPos) {
                        return items.get(oldPos).component.equals(fresh.get(newPos).component);
                    }
                    @Override public boolean areContentsTheSame(int oldPos, int newPos) {
                        Entry old = items.get(oldPos), next = fresh.get(newPos);
                        return old == next && (oldPos < dockSize) == (newPos < dockSize);
                    }
                });
        items.clear();
        items.addAll(fresh);
        changes.dispatchUpdatesTo(this);
    }

    /** A banner_* drawable bundled with the launcher, or null for none or a name that is not one. */
    private Drawable bundledBanner(String name) {
        if (name == null || !name.startsWith("banner_")) return null;
        int id = ctx.getResources().getIdentifier(name, "drawable", ctx.getPackageName());
        return id != 0 ? ctx.getDrawable(id) : null;
    }

    private Drawable loadBanner(PackageManager pm, ResolveInfo ri) {
        int id = ri.activityInfo.banner;
        if (id == 0) id = ri.activityInfo.applicationInfo.banner;
        Drawable banner = null;
        if (id != 0) {
            try {
                Resources resources = pm.getResourcesForApplication(ri.activityInfo.applicationInfo);
                // Keep at least xhdpi detail rather than downsampling artwork before the focus zoom.
                int density = Math.max(DisplayMetrics.DENSITY_XHIGH, ctx.getResources().getDisplayMetrics().densityDpi);
                banner = resources.getDrawableForDensity(id, density, null);
            } catch (PackageManager.NameNotFoundException | Resources.NotFoundException ignored) {
            }
        }
        if (banner == null) banner = ri.activityInfo.loadBanner(pm);
        // A square "banner" counts as none: the tile shows the app's icon and name instead of a blur.
        return banner != null && isBannerShaped(banner.getIntrinsicWidth(), banner.getIntrinsicHeight()) ? banner : null;
    }

    void setArtworkVisible(boolean visible) {
        artworkVisible = visible;
        if (visible) requestArtwork();
        else {
            artworkHandler.removeCallbacks(loadArtwork);
            artworkScheduled = false;
        }
    }

    void setArtworkScrolling(boolean scrolling) {
        // Keep decode and first-time image uploads out of the grid's scroll animation.
        artworkScrolling = scrolling;
        if (!scrolling) requestArtwork();
    }

    void closeArtwork() {
        artworkClosed = true;
        artworkHandler.removeCallbacks(loadArtwork);
        attachedTiles.clear();
        artworkCache.evictAll();
    }

    void trimArtwork(int level) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) artworkCache.evictAll();
        else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            artworkCache.trimToSize(ARTWORK_CACHE_BYTES / 2);
    }

    private void requestArtwork() {
        if (!artworkVisible || artworkScrolling || artworkClosed || artworkLoading || artworkScheduled) return;
        artworkScheduled = true;
        artworkHandler.post(loadArtwork);
    }

    /** Prioritizes the focused tile, then other attached tiles from top to bottom. */
    private void loadNextArtwork() {
        artworkScheduled = false;
        if (!artworkVisible || artworkScrolling || artworkClosed || artworkLoading) return;
        Holder next = null;
        for (Holder holder : attachedTiles) {
            Entry entry = holder.boundEntry;
            if (entry == null || holder.boundArtwork != null || !artworkEntries.contains(entry)) continue;
            Artwork cached = artworkCache.get(entry);
            if (cached != null) {
                bindArtwork(holder, entry, cached);
                if (holder.card.isFocused()) {
                    int position = items.indexOf(entry);
                    if (position >= 0) listener.onTileArtworkChanged(position);
                }
                continue;
            }
            if (holder.card.isFocused()) {
                next = holder;
                break;
            }
            if (next == null || holder.getLayoutPosition() < next.getLayoutPosition()) next = holder;
        }
        if (next == null) return;
        Entry entry = next.boundEntry;
        float density = ctx.getResources().getDisplayMetrics().density;
        float zoom = focusScale() * (advancedEffects ? 1.035f : 1f);
        int tileWidth = Math.max(next.card.getWidth(), next.card.getLayoutParams().width);
        int bannerWidth = Math.max(Math.round(tileWidth * zoom), cinematic ? Math.round(446 * density) : 1);
        int bannerHeight = tileHeightPx(bannerWidth);
        int iconSize = Math.round(density * (cinematic ? 160 : 48 * zoom));
        artworkLoading = true;
        tileArtworkExecutor.execute(() -> {
            Artwork artwork = readArtwork(entry, bannerWidth, bannerHeight, iconSize);
            artworkHandler.post(() -> publishArtwork(entry, artwork));
        });
    }

    private Artwork readArtwork(Entry entry, int bannerWidth, int bannerHeight, int iconSize) {
        Drawable banner = null;
        Drawable icon = null;
        int accent = entry.accent == 0 ? FALLBACK_AMBIENT : entry.accent;
        PackageManager pm = ctx.getPackageManager();
        if (entry.kind != Entry.HOME_SETTINGS) {
            try {
                Drawable source = bundledBanner(appBanners.get(entry.pkg));
                if (source == null) source = loadBanner(pm, entry.info);
                if (entry.accent == 0 && source != null) accent = sampleColor(source);
                banner = capBitmap(source, bannerWidth, bannerHeight, true);
            } catch (RuntimeException | OutOfMemoryError unavailable) {
                android.util.Log.d("TvHome.Artwork", "Could not read banner for " + entry.pkg, unavailable);
            }
        }
        try {
            icon = entry.kind == Entry.HOME_SETTINGS ? ctx.getDrawable(R.drawable.ic_home_settings)
                    : capBitmap(entry.info.loadIcon(pm), iconSize, iconSize, false);
            if (entry.accent == 0 && banner == null) accent = sampleColor(icon);
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            // A package may be replaced during resource loading. Keep its independently decoded banner.
            android.util.Log.d("TvHome.Artwork", "Could not read icon for " + entry.pkg, unavailable);
        }
        return new Artwork(banner, icon, accent);
    }

    private Drawable capBitmap(Drawable artwork, int width, int height, boolean centerCrop) {
        if (artwork instanceof AdaptiveIconDrawable && drawableBytes(artwork) > 4L * width * height) {
            Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            artwork.setBounds(0, 0, width, height);
            artwork.draw(new Canvas(bitmap));
            return new BitmapDrawable(ctx.getResources(), bitmap);
        }
        if (!(artwork instanceof BitmapDrawable)) return artwork;
        Bitmap original = ((BitmapDrawable) artwork).getBitmap();
        if (original == null) return artwork;
        float x = (float) Math.max(1, width) / original.getWidth();
        float y = (float) Math.max(1, height) / original.getHeight();
        float scale = centerCrop ? Math.max(x, y) : Math.min(x, y);
        if (scale >= 1f) return artwork;
        int scaledWidth = Math.max(1, Math.round(original.getWidth() * scale));
        int scaledHeight = Math.max(1, Math.round(original.getHeight() * scale));
        Bitmap smaller;
        if (centerCrop && (scaledWidth > 2L * width || scaledHeight > 2L * height)) {
            int cropWidth = Math.min(original.getWidth(), Math.round(width / scale));
            int cropHeight = Math.min(original.getHeight(), Math.round(height / scale));
            int left = (original.getWidth() - cropWidth) / 2;
            int top = (original.getHeight() - cropHeight) / 2;
            smaller = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            new Canvas(smaller).drawBitmap(original, new Rect(left, top, left + cropWidth, top + cropHeight),
                    new Rect(0, 0, width, height), new Paint(Paint.FILTER_BITMAP_FLAG));
        } else {
            smaller = Bitmap.createScaledBitmap(original, scaledWidth, scaledHeight, true);
        }
        // The platform may share the source through its resource cache. Only the scaled bitmap is retained here.
        return new BitmapDrawable(ctx.getResources(), smaller);
    }

    private static int drawableBytes(Drawable drawable) {
        if (drawable instanceof BitmapDrawable) {
            Bitmap bitmap = ((BitmapDrawable) drawable).getBitmap();
            return bitmap == null ? 0 : bitmap.getAllocationByteCount();
        }
        if (drawable instanceof AdaptiveIconDrawable) {
            AdaptiveIconDrawable adaptive = (AdaptiveIconDrawable) drawable;
            return drawableBytes(adaptive.getBackground()) + drawableBytes(adaptive.getForeground());
        }
        if (drawable instanceof LayerDrawable) {
            LayerDrawable layers = (LayerDrawable) drawable;
            int bytes = 0;
            for (int i = 0; i < layers.getNumberOfLayers(); i++) bytes += drawableBytes(layers.getDrawable(i));
            return bytes;
        }
        return drawable == null ? 0 : 4096;
    }

    private void publishArtwork(Entry entry, Artwork artwork) {
        artworkLoading = false;
        if (artworkClosed || !artworkVisible) return;
        if (artworkEntries.contains(entry)) {
            artworkCache.put(entry, artwork);
            if (artworkScrolling) return;
            boolean focused = false;
            for (Holder holder : attachedTiles) {
                if (holder.boundEntry != entry) continue;
                bindArtwork(holder, entry, artwork);
                focused |= holder.card.isFocused();
            }
            if (focused) {
                int position = items.indexOf(entry);
                if (position >= 0) listener.onTileArtworkChanged(position);
            }
        }
        requestArtwork();
    }

    Drawable readWatchNextIcon(String owner) {
        try {
            int size = Math.round(64 * ctx.getResources().getDisplayMetrics().density);
            return capBitmap(ctx.getPackageManager().getApplicationIcon(owner), size, size, false);
        } catch (PackageManager.NameNotFoundException | RuntimeException | OutOfMemoryError unavailable) {
            return null;
        }
    }

    private static int sampleColor(Drawable artwork) {
        try {
            return vividColor(artwork);
        } catch (RuntimeException unavailable) {
            return FALLBACK_AMBIENT;
        }
    }

    /**
     * Some apps declare a small square image as their banner (Rockchip's Media Center ships a 64 px one). Cropped
     * over a 16:9 tile it is a blur. A drawable with no intrinsic size (a colour, a shape) still fills the tile.
     */
    static boolean isBannerShaped(int width, int height) {
        return width <= 0 || height <= 0 || width >= height * 1.4f;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        if (viewType == 1) {
            View row = LayoutInflater.from(ctx).inflate(R.layout.row_app_library, parent, false);
            View button = row.findViewById(R.id.btnLibrary);
            ((View) button.getParent()).setVisibility(showLibrary ? View.VISIBLE : View.GONE);
            button.setOnClickListener(v -> listener.onLibraryRequested());
            button.setOnFocusChangeListener((v, focused) -> { if (focused) listener.onLibraryFocused(); });
            button.setOnKeyListener((v, key, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (key == KeyEvent.KEYCODE_DPAD_UP) {
                    LinearLayout shelf = row.findViewById(R.id.watchNextRow);
                    if (shelf.getChildCount() > 0) shelf.getChildAt(0).requestFocus();
                    else listener.onLibraryUp();
                }
                return key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN
                        || key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT;
            });
            return new RecyclerView.ViewHolder(row) { };
        }
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_app, parent, false);
        float density = parent.getResources().getDisplayMetrics().density;
        int width = parent.getWidth() > 0 ? parent.getWidth() : parent.getMeasuredWidth();
        int inner = width - parent.getPaddingLeft() - parent.getPaddingRight();
        int w = tileWidthPx(inner, parent.getHeight(), dockSize, rowsBelowDock, dockTitle, dockRow, density), h = tileHeightPx(w);
        View card = v.findViewById(R.id.card);
        ViewGroup.LayoutParams cardLp = card.getLayoutParams();
        cardLp.width = w;
        cardLp.height = h;
        card.setLayoutParams(cardLp);
        View name = v.findViewById(R.id.name);
        ViewGroup.MarginLayoutParams nameLp = (ViewGroup.MarginLayoutParams) name.getLayoutParams();
        nameLp.width = w;
        nameLp.topMargin = h + Math.round((dockRow ? 7 : 4) * density);
        if (!dockRow) {
            // Compact spacing (COMPACT_ITEM_EXTRA_DP): 4dp item padding and a 20dp name instead of 8dp and 22dp.
            nameLp.height = Math.round(20 * density);
            int pad = Math.round(4 * density);
            v.setPadding(v.getPaddingLeft(), pad, v.getPaddingRight(), pad);
        }
        name.setLayoutParams(nameLp);
        return new Holder(v, listener, animations, advancedEffects, reducedMotion);
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        if (isFooterAt(position)) {
            bindWatchNext(holder.itemView);
            return;
        }
        Holder h = (Holder) holder;
        Entry e = items.get(position);
        if (h.boundEntry != e) h.boundArtwork = null;
        h.boundEntry = e;
        h.name.setText(e.name);
        h.card.setContentDescription(e.name);
        h.name.setVisibility(dockRow ? View.INVISIBLE : View.VISIBLE);   // the dock has no labels
        h.insetArtwork(h.card.isFocused());
        boolean focused = h.card.isFocused();   // a rebind after reload() can hit the focused tile
        h.name.setAlpha(focused ? 1f : 0f);
        h.card.setScaleX(focused && animations ? focusScale() : 1f);
        h.card.setScaleY(focused && animations ? focusScale() : 1f);
        h.card.setTranslationY(focused && advancedEffects ? -4f * ctx.getResources().getDisplayMetrics().density : 0f);
        h.card.setTranslationZ(focused && advancedEffects ? 8f * ctx.getResources().getDisplayMetrics().density : 0f);
        h.banner.setScaleX(focused && advancedEffects ? 1.035f : 1f);
        h.banner.setScaleY(focused && advancedEffects ? 1.035f : 1f);
        Artwork artwork = h.boundArtwork == null ? artworkCache.get(e) : h.boundArtwork;
        bindArtwork(h, e, artwork);
        if (attachedTiles.contains(h)) requestArtwork();
        h.card.setOnClickListener(v -> launch(e));
        h.card.setOnLongClickListener(v -> {
            int current = h.getBindingAdapterPosition();
            return current != RecyclerView.NO_POSITION && listener.onTileLongPressed(current, v);
        });
    }

    private void bindArtwork(Holder h, Entry entry, Artwork artwork) {
        h.boundArtwork = artwork;
        if (artwork != null && artwork.banner != null) {
            h.banner.setImageDrawable(copyArtwork(artwork.banner));
            h.banner.setVisibility(View.VISIBLE);
            h.icon.setVisibility(View.GONE);
            h.icon.setImageDrawable(null);
            h.label.setVisibility(View.GONE);
        } else {
            h.banner.setImageDrawable(null);
            h.banner.setVisibility(View.GONE);
            h.icon.setImageDrawable(artwork == null ? null : copyArtwork(artwork.icon));
            h.icon.setVisibility(artwork != null && artwork.icon != null ? View.VISIBLE : View.GONE);
            h.label.setText(entry.label);
            h.label.setVisibility(View.VISIBLE);
        }
    }

    private static Drawable copyArtwork(Drawable artwork) {
        Drawable.ConstantState state = artwork == null ? null : artwork.getConstantState();
        return state != null ? state.newDrawable() : artwork;
    }

    @Override public void onViewAttachedToWindow(@NonNull RecyclerView.ViewHolder holder) {
        super.onViewAttachedToWindow(holder);
        if (!(holder instanceof Holder)) return;
        Holder tile = (Holder) holder;
        attachedTiles.add(tile);
        Entry entry = tile.boundEntry;
        if (entry == null || tile.boundArtwork != null) return;
        Artwork cached = artworkCache.get(entry);
        if (cached != null) bindArtwork(tile, entry, cached);
        else requestArtwork();
    }

    @Override public void onViewDetachedFromWindow(@NonNull RecyclerView.ViewHolder holder) {
        if (holder instanceof Holder) {
            Holder tile = (Holder) holder;
            attachedTiles.remove(tile);
        }
        super.onViewDetachedFromWindow(holder);
    }

    @Override public void onViewRecycled(@NonNull RecyclerView.ViewHolder holder) {
        if (holder instanceof Holder) {
            Holder tile = (Holder) holder;
            tile.boundEntry = null;
            clearArtwork(tile);
        }
        super.onViewRecycled(holder);
    }

    private static void clearArtwork(Holder tile) {
        tile.boundArtwork = null;
        tile.banner.setImageDrawable(null);
        tile.icon.setImageDrawable(null);
    }

    /** Opens the tile's activity by explicit component, with no extras: a card can name nothing else. */
    private void launch(Entry e) {
        if (e.kind == Entry.HOME_SETTINGS) {
            ctx.startActivity(new Intent(ctx, HomeSettingsActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        Intent i = new Intent(Intent.ACTION_MAIN)
                .setComponent(e.component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        // TV apps launch with the same leanback intent as from the stock launcher or the remote, so an app
        // already running resumes instead of restarting; only phone apps added from the library use plain MAIN.
        if (leanbackPackages.contains(e.pkg)) i.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        String action = launchActions.get(e.pkg);
        if (action != null) {
            Intent byAction = new Intent(action).setPackage(e.pkg)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            if (ctx.getPackageManager().resolveActivity(byAction, 0) != null) i = byAction;
        }
        try {
            ctx.startActivity(i);
            if (cinematic) LastOpened.record(ctx, e.pkg);
            if (advancedEffects && ctx instanceof Activity) {
                ((Activity) ctx).overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit);
            }
        } catch (Exception ex) {
            Toast.makeText(ctx, ctx.getString(R.string.cant_open, e.label), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public int getItemCount() {
        return items.size() + (hasFooter() ? 1 : 0);
    }

    void setWatchNext(List<WatchNext.Entry> entries) {
        List<WatchNext.Entry> visible = entries.subList(0, Math.min(6, entries.size()));
        boolean same = visible.size() == watchNext.size();
        for (int i = 0; i < Math.min(watchNext.size(), visible.size()); i++) {
            WatchNext.Entry old = watchNext.get(i), next = visible.get(i);
            boolean matching = old.title.equals(next.title) && old.intent.toUri(0).equals(next.intent.toUri(0));
            same &= matching && old.cover == next.cover;
            if (matching && next.cover == null) next.fallbackIcon = old.fallbackIcon;
        }
        boolean hadFooter = hasFooter();
        watchNext = new ArrayList<>(visible);
        if (same) return;
        if (!hadFooter && hasFooter()) notifyItemInserted(items.size());
        else if (hadFooter && !hasFooter()) notifyItemRemoved(items.size());
        else if (hadFooter) notifyItemChanged(items.size());
    }

    void updateWatchNextCover(int index, WatchNext.Entry entry) {
        if (index < watchNext.size() && watchNext.get(index) == entry) {
            notifyItemChanged(items.size(), entry);
        }
    }

    @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position,
                                           @NonNull List<Object> payloads) {
        if (isFooterAt(position) && !payloads.isEmpty()) {
            LinearLayout row = holder.itemView.findViewById(R.id.watchNextRow);
            if (row.getChildCount() == watchNext.size()) {
                for (Object payload : payloads) {
                    if (!(payload instanceof WatchNext.Entry)) {
                        super.onBindViewHolder(holder, position, payloads);
                        return;
                    }
                    WatchNext.Entry entry = (WatchNext.Entry) payload;
                    int index = watchNext.indexOf(entry);
                    if (index >= 0) {
                        ImageView cover = row.getChildAt(index).findViewById(R.id.watchNextCover);
                        bindWatchNextArtwork(cover, entry);
                    }
                }
                return;
            }
        }
        super.onBindViewHolder(holder, position, payloads);
    }

    private void bindWatchNext(View footer) {
        LinearLayout row = footer.findViewById(R.id.watchNextRow);
        View focused = row.findFocus();
        Object focusedKey = focused == null ? null : focused.getTag();
        row.removeAllViews();
        int visibility = watchNext.isEmpty() ? View.GONE : View.VISIBLE;
        row.setVisibility(visibility);
        footer.findViewById(R.id.watchNextHeading).setVisibility(visibility);
        LayoutInflater inflater = LayoutInflater.from(ctx);
        View restore = null;
        for (WatchNext.Entry entry : watchNext) {
            View card = inflater.inflate(R.layout.item_watch_next, row, false);
            card.setClipToOutline(true);
            card.setContentDescription(entry.title);
            card.setTag(entry.intent.toUri(0));
            ((TextView) card.findViewById(R.id.watchNextTitle)).setText(entry.title);
            ImageView cover = card.findViewById(R.id.watchNextCover);
            bindWatchNextArtwork(cover, entry);
            card.setOnClickListener(v -> listener.onWatchNextRequested(entry));
            card.setOnFocusChangeListener((v, hasFocus) -> { if (hasFocus) listener.onLibraryFocused(); });
            card.setOnKeyListener((v, key, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (key == KeyEvent.KEYCODE_DPAD_UP) {
                    listener.onLibraryUp();
                    return true;
                }
                if (key == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (showLibrary) footer.findViewById(R.id.btnLibrary).requestFocus();
                    return true;
                }
                return false;
            });
            row.addView(card);
            if (card.getTag().equals(focusedKey)) restore = card;
        }
        if (restore != null) restore.requestFocus();
    }

    private static void bindWatchNextArtwork(ImageView view, WatchNext.Entry entry) {
        if (entry.cover != null) {
            view.setScaleType(ImageView.ScaleType.CENTER_CROP);
            view.setPadding(0, 0, 0, 0);
            view.setImageBitmap(entry.cover);
            return;
        }
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int inset = Math.round(19 * view.getResources().getDisplayMetrics().density);
        view.setPadding(inset, inset, inset, inset);
        if (entry.fallbackIcon == null) view.setImageResource(R.drawable.ic_apps);
        else view.setImageDrawable(copyArtwork(entry.fallbackIcon));
    }

    int appCount() { return items.size(); }

    boolean hasFooter() { return showLibrary || !watchNext.isEmpty(); }
    boolean isFooterAt(int position) { return hasFooter() && position == items.size(); }

    /** Adds one unbound holder for the first scroll. Artwork and labels still bind on demand. */
    boolean warmRecycledTile(RecyclerView grid) {
        int count = Math.min(dockSize, appCount() - dockSize);
        if (count <= 0) return false;
        int viewType = getItemViewType(dockSize);
        RecyclerView.RecycledViewPool pool = grid.getRecycledViewPool();
        int recycled = pool.getRecycledViewCount(viewType);
        if (recycled >= count) return false;
        if (count > 5) pool.setMaxRecycledViews(viewType, count);
        pool.putRecycledView(createViewHolder(grid, viewType));
        return recycled + 1 < count;
    }

    @Override public int getItemViewType(int position) { return isFooterAt(position) ? 1 : 0; }

    boolean containsPackage(String pkg) {
        for (Entry entry : items) if (entry.pkg.equals(pkg)) return true;
        return false;
    }

    @Override
    public long getItemId(int position) {
        return isFooterAt(position) ? Long.MIN_VALUE : items.get(position).component.flattenToShortString().hashCode();
    }

    /** Uses this saved order from the next reload() (Order.ranks). */
    void setSavedOrder(Order order) {
        savedRanks = Order.ranks(order);
    }

    /** Tiles that can be moved: everything but the "Default home" tile, which always stays last. */
    int movableCount() {
        int n = items.size();
        return n > 0 && items.get(n - 1).kind == Entry.HOME_SETTINGS ? n - 1 : n;
    }

    /** Keys of the movable tiles in their current order. */
    List<String> movableKeys() {
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < movableCount(); i++) keys.add(keyAt(i));
        return keys;
    }

    /** Moves one tile; the others shift by one. Stable ids keep the moved tile's view (and its focus). */
    void move(int from, int to) {
        if (from == to || from < 0 || to < 0 || from >= movableCount() || to >= movableCount()) return;
        items.add(to, items.remove(from));
        notifyItemMoved(from, to);
        // The dock row hides names by position: rebind the tiles whose side of the dock edge changed.
        if (from < dockSize || to < dockSize) {
            int lo = Math.min(from, to), hi = Math.max(from, to);
            notifyItemRangeChanged(lo, hi - lo + 1);
        }
    }

    void swap(int from, int to) {
        if (from == to || from < 0 || to < 0 || from >= movableCount() || to >= movableCount()) return;
        Collections.swap(items, from, to);
        notifyItemMoved(from, to);
        int shifted = to > from ? to - 1 : to + 1;
        if (shifted != from) notifyItemMoved(shifted, from);
        if ((from < dockSize) != (to < dockSize)) {
            notifyItemChanged(from);
            notifyItemChanged(to);
        }
    }

    /** Stable key for the app at a position (its component), or null. */
    String keyAt(int position) {
        return position >= 0 && position < items.size() ? items.get(position).component.flattenToShortString() : null;
    }

    /** Position of the app with this key, or -1 when it is gone. */
    int positionOf(String key) {
        if (key == null) return -1;
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).component.flattenToShortString().equals(key)) return i;
        }
        return -1;
    }

    /** The contiguous first row contains as many launchable apps as can fit. */
    int dockFilled() {
        return Math.min(dockSize, movableCount());
    }

    String labelAt(int position) {
        return position >= 0 && position < items.size() ? items.get(position).label : "";
    }

    Drawable iconAt(int position) {
        Artwork artwork = artworkAtPosition(position);
        return artwork == null ? null : artwork.icon;
    }

    String packageAt(int position) {
        return position >= 0 && position < items.size() ? items.get(position).pkg : null;
    }

    /** The tile's artwork, its banner or else its icon, for the cinematic shelf's backdrop (HeroArt). */
    Drawable artworkAt(int position) {
        Artwork artwork = artworkAtPosition(position);
        return artwork == null ? null : artwork.banner != null ? artwork.banner : artwork.icon;
    }

    private Artwork artworkAtPosition(int position) {
        if (position < 0 || position >= items.size()) return null;
        Entry entry = items.get(position);
        for (Holder holder : attachedTiles) {
            if (holder.boundEntry == entry && holder.boundArtwork != null) return holder.boundArtwork;
        }
        return artworkCache.get(entry);
    }

    float focusScale() {
        return !animations ? 1f : advancedEffects ? 1.12f : 1.10f;
    }

    /** A vivid colour sampled from the app's banner (or icon), cached per entry; a card's accent when it set one. */
    int ambientColorAt(int position) {
        Artwork artwork = artworkAtPosition(position);
        if (artwork != null) return artwork.ambient;
        int accent = position >= 0 && position < items.size() ? items.get(position).accent : 0;
        return accent == 0 ? FALLBACK_AMBIENT : accent;
    }

    private static int vividColor(Drawable live) {
        if (live == null) return 0xFF444444;
        // Draw a private copy: changing the bounds of the drawable an ImageView shows would blank the tile.
        Drawable d = live.getConstantState() != null ? live.getConstantState().newDrawable().mutate() : live;
        Rect saved = new Rect(d.getBounds());
        int n = 12;
        Bitmap bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        d.setBounds(0, 0, n, n);
        d.draw(c);
        d.setBounds(saved);
        int[] px = new int[n * n];
        bmp.getPixels(px, 0, n, 0, 0, n, n);
        bmp.recycle();
        float[] hsv = new float[3];
        int best = 0xFF444444;
        float bestScore = -1f;
        long r = 0, g = 0, b = 0;
        for (int p : px) {
            int pr = (p >> 16) & 0xFF, pg = (p >> 8) & 0xFF, pb = p & 0xFF;
            r += pr;
            g += pg;
            b += pb;
            int max = Math.max(pr, Math.max(pg, pb));
            int min = Math.min(pr, Math.min(pg, pb));
            float sat = max == 0 ? 0f : (max - min) / (float) max;
            float val = max / 255f;
            float score = sat * Math.min(1f, val * 1.4f);   // saturated and not too dark
            if (score > bestScore) {
                bestScore = score;
                best = p;
            }
        }
        if (bestScore < 0.25f) {   // nearly monochrome banner (e.g. white): use its average, lifted
            int avg = Color.rgb((int) (r / (n * n)), (int) (g / (n * n)), (int) (b / (n * n)));
            Color.colorToHSV(avg, hsv);
            hsv[2] = Math.max(hsv[2], 0.55f);
            return Color.HSVToColor(hsv);
        }
        Color.colorToHSV(best, hsv);
        hsv[1] = Math.min(1f, hsv[1] * 1.1f);
        hsv[2] = Math.max(0.5f, hsv[2]);
        return Color.HSVToColor(hsv);
    }

    /** Matches the 16dp outer focus-ring radius at every grid density. */
    static float cornerRadius(int tileWidthPx, float density) {
        return 16f * density;
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final View card;
        final ImageView banner;
        final ImageView icon;
        final TextView label;
        final TextView name;
        Entry boundEntry;
        Artwork boundArtwork;
        final boolean animations;
        final boolean advancedEffects;
        final boolean reducedMotion;
        private final int focusInset;
        private int artworkInset;

        void insetArtwork(boolean focused) {
            int inset = focused ? focusInset : 0;
            if (inset == artworkInset) return;
            artworkInset = inset;
            label.setTranslationY(-inset);
            banner.invalidateOutline();
        }

        Holder(View v, TileListener listener, boolean animations, boolean advancedEffects,
               boolean reducedMotion) {
            super(v);
            card = v.findViewById(R.id.card);
            banner = v.findViewById(R.id.banner);
            icon = v.findViewById(R.id.icon);
            label = v.findViewById(R.id.label);
            name = v.findViewById(R.id.name);
            this.animations = animations;
            this.advancedEffects = advancedEffects;
            this.reducedMotion = reducedMotion;

            final float density = v.getResources().getDisplayMetrics().density;
            focusInset = Math.round(3 * density);
            card.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    // Keep the artwork clip aligned with the focus ring even in the six-column layout.
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), cornerRadius(view.getWidth(), density));
                }
            });
            card.setClipToOutline(true);
            banner.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View view, Outline outline) {
                    if (view.getWidth() <= 2 * artworkInset || view.getHeight() <= 2 * artworkInset) {
                        outline.setEmpty();
                        return;
                    }
                    float corner = 16f * density - artworkInset;
                    outline.setRoundRect(artworkInset, artworkInset, view.getWidth() - artworkInset,
                            view.getHeight() - artworkInset, corner);
                }
            });
            banner.setClipToOutline(true);

            card.setOnKeyListener((view, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode != KeyEvent.KEYCODE_DPAD_UP && keyCode != KeyEvent.KEYCODE_DPAD_DOWN
                        && keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
                int pos = getBindingAdapterPosition();
                return listener != null && pos != RecyclerView.NO_POSITION && listener.onTileVerticalKey(pos, keyCode);
            });

            card.setOnFocusChangeListener((view, focused) -> {
                insetArtwork(focused);
                view.animate().cancel();
                banner.animate().cancel();
                boolean nameVisible = name.getVisibility() == View.VISIBLE;
                if (nameVisible) name.animate().cancel();
                float scale = !animations ? 1f : advancedEffects ? 1.12f : 1.10f;
                float s = focused ? scale : 1f;
                if (!animations) {
                    view.setScaleX(1f);
                    view.setScaleY(1f);
                    view.setTranslationY(0f);
                    view.setTranslationZ(0f);
                    banner.setScaleX(1f);
                    banner.setScaleY(1f);
                    if (nameVisible) {
                        name.setAlpha(focused ? 1f : 0f);
                        name.setTranslationY(0f);
                    }
                } else if (reducedMotion) {
                    view.animate().scaleX(s).scaleY(s)
                            .translationY(focused && advancedEffects ? -4f * density : 0f)
                            .translationZ(focused && advancedEffects ? 8f * density : 0f)
                            .setDuration(focused ? 100 : 75)
                            .setInterpolator(FOCUS_EASE)
                            .start();
                    if (nameVisible) name.animate().alpha(focused ? 1f : 0f).setDuration(100).start();
                    // Same place as the full motion's slide ends: the layout's -6dp is only its starting point, and
                    // left there the name overlaps the zoomed tile.
                    // Only on focus: snapping it back to -6dp while it fades out would jump it up over the tile.
                    if (nameVisible && focused) name.setTranslationY(density * 4f);
                } else {
                    view.animate().scaleX(s).scaleY(s)
                            .translationY(focused && advancedEffects ? -4f * density : 0f)
                            .translationZ(focused && advancedEffects ? 8f * density : 0f)
                            .setDuration(advancedEffects ? (focused ? 220 : 170) : (focused ? 260 : 180))
                            .setInterpolator(new OvershootInterpolator(focused ? (advancedEffects ? 0.7f : 1.6f) : 0f))
                            .withLayer().start();
                    if (advancedEffects) {
                        banner.animate().scaleX(focused ? 1.035f : 1f).scaleY(focused ? 1.035f : 1f)
                                .setDuration(280).start();
                    }
                    if (nameVisible) {
                        name.animate().alpha(focused ? 1f : 0f)
                                .translationY(focused ? density * 4f : -density * 6f)
                                .setDuration(220).start();
                    }
                }
                int pos = getBindingAdapterPosition();
                if (focused && listener != null && pos != RecyclerView.NO_POSITION) {
                    listener.onTileFocused(pos, view);
                }
            });
        }
    }
}
