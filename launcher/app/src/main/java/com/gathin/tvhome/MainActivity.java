package com.gathin.tvhome;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.SoundEffectConstants;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.AnimationUtils;
import android.view.animation.LayoutAnimationController;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * TV home with a pinned dock row and a remote-friendly app grid.
 */
public class MainActivity extends LauncherActivity implements AppAdapter.TileListener {

    private static final int LAUNCHER_SETTINGS_REQUEST = 42;
    /** Sent by QuickSettingsActivity: open Launcher settings from here so Home rebuilds when they close. */
    static final String ACTION_LAUNCHER_SETTINGS = "com.gathin.tvhome.action.LAUNCHER_SETTINGS";
    /** Tiles per row and dock slots (res/values/config.xml, columns). Set in onCreate. */
    static int COLUMNS = 4;
    private boolean rtlAppGrid;
    private static final long MINUTE_MS = 60_000L;
    private static final long STATS_MS = 10_000L;
    /** boot_splash: how long after the TV is switched on a resume of Home still counts as switching on. */
    private static final long SPLASH_WINDOW_MS = 15_000L;
    /** boot_splash: from the name starting to fade in until Home starts to show through. */
    private static final long SPLASH_HOLD_MS = 2_700L;
    /** The boot (Settings.Global.BOOT_COUNT) the splash was last shown for, so it shows once per boot. */
    private static final String SPLASH_BOOT_KEY = "splash_boot";
    private String liveTvPkg;
    private String liveTvAction;
    private String inputAction;
    private String sourcePanelService;
    private String sourcePanelAction;

    private AppAdapter adapter;
    private RecyclerView grid;
    private FrameLayout root;
    private WallpaperPlayer wallpaperPlayer;

    private View ambient;
    private TextView heroName;
    private ImageView heroLogo;
    private GradientDrawable heroFade;
    private TextView compactPreview;
    /** The top shelf: heroName, plus the cinematic shelf's "Last opened" line and dock position dots. */
    private View hero;
    private TextView heroMeta;
    private LinearLayout heroDots;
    /** Cinematic top shelf (config.xml, cinematic_home): the focused dock app's artwork behind a larger shelf. */
    private boolean cinematic;
    private ImageView heroArt;
    private static final float HERO_ART_ALPHA = 0.5f;
    /** Softened artwork per app (HeroArt, about 5 KB each), made the first time its dock tile is focused. */
    private final Map<String, Bitmap> heroArtCache = new HashMap<>();
    /** The app whose artwork heroArt shows, so focusing it again only fades it back in. */
    private String heroArtKey;

    private int ambientColor = -1;
    private ValueAnimator ambientAnimator;
    private boolean heroShown;
    private boolean animations;
    private boolean advancedEffects;
    private TextView greeting;
    private View btnInputs;
    private TextView btnWifi;
    private TextView shamsiDate;
    private TextView stats;
    private List<RaceWeekend.Race> raceCalendar;
    private View racePanel;
    private TextView raceKicker, raceHeadline, raceSessions;
    /** config.xml show_stats, overridable by a theme. Off: the line is gone and nothing is read. */
    private boolean showStats;
    private boolean shamsi;
    /** header_pills: the Inputs and Wi-Fi pills next to Settings. */
    private boolean headerPills = true;
    /** greeting_name: said after the greeting, which is shown in capitals. */
    private String greetingName = "";
    /** boot_splash: brand_name over black when the TV is switched on (see showSplash). */
    private boolean bootSplash;
    private View splash;
    /** builtin_wallpaper: the blurred background shown below the dock, and the sharp one it replaces. */
    private ImageView wallpaperBlur;
    private android.graphics.drawable.Drawable sharpWallpaper;
    private View leftBlock;
    private boolean scrolledDown;
    /** ui_sounds; null when off. */
    private UiSounds sounds;
    /** When the last D-pad key went down: a focus change this soon after it is the remote's move, not code's. */
    private long navKeyAt;
    private TextView splashName;
    /** True from showSplash until the fade-out starts; keys only skip the splash meanwhile. */
    private boolean splashShowing;
    /** A resume before this (elapsedRealtime) shows the splash: set at a new boot and when the screen wakes. */
    private long splashWindowEnd;
    private boolean resumed;
    private final BroadcastReceiver screenOnReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            // A TV woken from standby with Home already in front may resume before or after this arrives.
            splashWindowEnd = SystemClock.elapsedRealtime() + SPLASH_WINDOW_MS;
            if (resumed) showSplash();
        }
    };
    private final Runnable endSplash = () -> hideSplash(600);
    /** Optional time-of-day backdrop (config.xml, sky_intensity); 0 keeps it hidden. */
    private SkyView sky;
    private String vpnApp;

    private final Rect tileRect = new Rect();
    private final Rect revealRect = new Rect();
    // Static so they survive the activity being destroyed while another app is open (low-memory TVs,
    // or Developer options → "Don't keep activities"); they only reset when the process dies.
    private static int lastFocused = 0;
    /** App of the last focused tile, so focus follows it when the app list changes. */
    private static String lastFocusedKey;
    private float density;
    /** Module cards (res/values/config.xml, module_cards): discovered on resume, shown only after the owner's Show. */
    private boolean moduleCards;
    /** config settings_key_keycodes / settings_key_panel, so the Settings button works on Home without HomeKeyService. */
    private int[] settingsKeycodes = new int[0];
    private boolean settingsKeyPanel;
    /** Calmer motion for weak GPUs (config.xml, reduced_motion): stiff spring, short fades, no replay. */
    private boolean reducedMotion;
    /** config.xml dock_row: the first row is a separate dock (band, parked low, top shelf) rather than plain grid. */
    private boolean dockRow;
    /** Festive skin from the theme (see Festival); applied while it is active today. */
    private Festival festival = Festival.NONE;
    private boolean festive;
    private DiyaDrawable diya;
    private BellDrawable bell;
    private MarigoldDrawable marigold;
    private int greetingColor;
    /** The day the petal shower last played, so it greets the first Home of each day only. */
    private static LocalDate lastPetalShower;
    /** hidden_apps as the adapter sees them (config.xml or a theme's config.json): a hidden app gets no card either. */
    private Set<String> hiddenApps = Collections.emptySet();
    private List<Cards.Card> cards = Collections.emptyList();
    /** The grid has been laid out and focused since the last resume; the card prompt waits for this. */
    private boolean tilesReady;
    private Dialog cardPrompt;
    /** Set when a decision could not be saved: no more prompts until the next resume, instead of asking in a loop. */
    private boolean promptsPaused;
    /** Rebuild the tiles on resume: Home was fully hidden by an app, or Home was pressed. Not after a side panel such as Wi-Fi settings. */
    private final ExecutorService catalogExecutor = backgroundExecutor("Home data", 1);
    private final Set<String> changedPackages = new HashSet<>();
    private AppAdapter.Catalog catalog;
    private boolean catalogDirty = true;
    private boolean catalogLoading;
    private boolean homeInteracted;
    private boolean navigationHints;
    private Runnable pendingEditFocus;
    private static final ExecutorService ORDER_WRITER = backgroundExecutor("Home order", 1);
    private boolean savingOrder;
    private boolean recreateAfterOrderSave;
    private long navigationRevision;
    private boolean initialFocusPending;
    private LinearLayout moduleCardRows;
    private boolean started;
    /** The Inputs or Module cards dropdown while one is open, so onPause can close it. */
    private PopupWindow openPopup;
    /** Reorder mode is on (top-bar button). */
    private boolean reordering;
    /** Key of the tile being carried in reorder mode, or null. */
    private String movingKey;
    private static final int WATCH_NEXT_PERMISSION_REQUEST = 201;
    private boolean loadingWatchNext;
    private final ExecutorService artworkExecutor = backgroundExecutor("Home artwork", 2);
    private final ExecutorService tileArtworkExecutor = backgroundExecutor("Tile artwork", 1);
    private final List<Future<?>> coverJobs = new ArrayList<>();
    private final Runnable refreshWatchNext = () -> loadWatchNext(false);
    private int watchNextGeneration;
    private boolean libraryEnabled;
    private boolean showWatchNextWhenReady;
    private List<WatchNext.Entry> watchNextEntries = Collections.emptyList();
    private TextView heroWatchNext;
    private View featuredBackdrop;
    private String featuredKey;
    private WatchNext.Entry featuredEntry;
    private Bitmap featuredCover;
    private int featuredColor;
    private boolean featuredUpdatePending;
    private Drawable compactPreviewIcon;
    private final android.util.LruCache<String, java.util.Optional<WatchNext.Entry>> shelfPreviews =
            new android.util.LruCache<>(4);
    private String pendingPreviewOwner;
    private volatile String desiredPreviewOwner;
    private int previewGeneration;
    private Future<?> previewJob;
    private android.os.CancellationSignal previewCancellation;
    private final Runnable loadShelfPreview = this::loadShelfPreview;
    private static final long GRID_WARMUP_DELAY_MS = 800L;
    private final Runnable warmGrid = this::warmGrid;
    private boolean gridWarmupScheduled;
    private boolean gridWarmupDone;
    private final android.view.animation.DecelerateInterpolator gridEase =
            new android.view.animation.DecelerateInterpolator();
    private ImageView featuredImage;
    private TextView featuredTitle;
    private TextView featuredDetails;
    private boolean dockObscured;
    private boolean dockEditFocusPending;
    private TextView editModeLabel;
    private DockDecoration dockDecoration;
    private static final java.util.regex.Pattern EPISODE_DETAILS = java.util.regex.Pattern.compile(
            ",[ ]*(?=(?:[0-9]+[ ]*(?:сезон|выпуск|серия)|(?:season|episode)[ ]+[0-9]+))",
            java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE);
    private boolean dockTitleEnabled;
    /** Tile order when reorder mode started, to save only when something moved. */
    private List<String> orderAtStart;
    private String editReturnKey;
    private String dockPinKey;
    private View btnReorder;
    /** dock_apps as loaded (config.xml or a theme): a saved Order only applies while these are unchanged. */
    private List<String> dockApps;
    /** Edit-dock mode (Settings menu): a reorder session that swaps one chosen app into one dock place. */
    private boolean dockEditing;
    /** Dock place being changed in edit-dock mode, or -1 while the place is still being chosen. */
    private int dockEditSlot = -1;
    private AppLibraryDialog appLibrary;
    private boolean libraryFocusPending;
    private RecyclerView.OnScrollListener pendingFocusScroll;
    private int pendingFocusPosition = -1;
    private boolean pendingWatchNextFocus;
    private int pendingFocusDirection;

    private final Handler handler = new Handler(Looper.getMainLooper());
    /** Refreshes the network pill when the connection changes: at boot Wi-Fi often connects after Home is shown. */
    private final ConnectivityManager.NetworkCallback networkCallback = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onAvailable(@NonNull Network network) {
            requestStatusRefresh();
        }

        @Override
        public void onLost(@NonNull Network network) {
            requestStatusRefresh();
        }
    };
    /** Shows the Inputs pill once the TV registers an input: at boot HDMI inputs can appear after Home is shown. */
    private final TvInputManager.TvInputCallback inputCallback = new TvInputManager.TvInputCallback() {
        @Override
        public void onInputAdded(String inputId) {
            requestStatusRefresh();
        }

        @Override
        public void onInputRemoved(String inputId) {
            requestStatusRefresh();
        }
    };
    /** Listens for any VPN coming up or going down, even one this app's traffic is excluded from. */
    private final ConnectivityManager.NetworkCallback vpnCallback = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onAvailable(@NonNull Network network) {
            requestStatusRefresh();
        }

        @Override
        public void onLost(@NonNull Network network) {
            requestStatusRefresh();
        }
    };
    private final IntentFilter packageFilter = new IntentFilter();
    private final BroadcastReceiver packageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            // Updates send REMOVED followed by ADDED; keep the tile until the new APK is ready.
            if (Intent.ACTION_PACKAGE_REMOVED.equals(intent.getAction())
                    && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return;
            String pkg = intent.getData() == null ? null : intent.getData().getSchemeSpecificPart();
            if (pkg != null && vpnApp.equals(pkg)) {
                vpnAvailable = null;
                statusGeneration++;
                requestStatusRefresh();
            }
            invalidateCatalog(pkg);
        }
    };
    private final Runnable minuteTick = new Runnable() {
        @Override
        public void run() {
            updateGreeting();
            updateRace();
            requestStatusRefresh();
            sky.update();
            wallpaperPlayer.update();
            handler.postDelayed(this, MINUTE_MS);
        }
    };

    /**
     * design_width_dp: scale the activity's density so the screen is that many dp wide, before any resource is
     * read. A no-op on TVs that already match (1080p at 320 dpi, 720p at 213 dpi).
     */
    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        int designWidthDp = base.getResources().getInteger(R.integer.design_width_dp);
        if (designWidthDp <= 0) return;
        android.util.DisplayMetrics dm = base.getResources().getDisplayMetrics();
        int widthPx = Math.max(dm.widthPixels, dm.heightPixels), heightPx = Math.min(dm.widthPixels, dm.heightPixels);
        int dpi = Math.round(widthPx * 160f / designWidthDp);
        if (Math.abs(dpi - dm.densityDpi) <= 1) return;
        android.content.res.Configuration c = new android.content.res.Configuration();
        c.densityDpi = dpi;
        c.screenWidthDp = designWidthDp;
        c.screenHeightDp = Math.round(heightPx * 160f / dpi);
        c.smallestScreenWidthDp = c.screenHeightDp;
        applyOverrideConfiguration(c);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        density = getResources().getDisplayMetrics().density;
        // config.xml, overlaid by config.json from a pushed theme (see Config and tools/theme.sh).
        Config cfg = Config.load(this);
        settingsKeycodes = cfg.settingsKeycodes;
        settingsKeyPanel = cfg.settingsKeyPanel;
        COLUMNS = cfg.columns;
        libraryEnabled = cfg.appLibrary;
        animations = cfg.animations;
        advancedEffects = cfg.animations && cfg.advancedEffects;
        reducedMotion = cfg.reducedMotion;
        dockRow = cfg.dockRow;
        festival = cfg.festival;
        festive = festival.active(LocalDate.now());
        liveTvPkg = cfg.liveTvPackage;
        liveTvAction = cfg.liveTvAction;
        inputAction = cfg.inputAction;
        sourcePanelService = cfg.sourcePanelService;
        sourcePanelAction = cfg.sourcePanelAction;

        root = findViewById(R.id.root);
        root.setBackgroundColor(cfg.backgroundColor);
        // A theme wallpaper is drawn over this one (WallpaperPlayer adds it as the bottom child).
        if (cfg.builtinWallpaper) root.setBackgroundResource(R.drawable.home_wallpaper);
        leftBlock = findViewById(R.id.leftBlock);
        // Below the dock the built-in wallpaper turns into its blurred twin, baked from the design's bokeh
        // shader: a live blur is out of reach for the Mali-470. Not over a theme's own wallpaper.
        if (cfg.builtinWallpaper && cfg.wallpapers.isEmpty()) {
            sharpWallpaper = root.getBackground();
            wallpaperBlur = findViewById(R.id.wallpaperBlur);
            wallpaperBlur.setImageResource(R.drawable.home_wallpaper_blur);
            // One bitmap: its alpha can be applied while drawing, without a full-screen offscreen buffer.
            wallpaperBlur.forceHasOverlappingRendering(false);
        }
        wallpaperPlayer = new WallpaperPlayer(this, root, cfg);
        sky = findViewById(R.id.sky);
        sky.setIntensity(cfg.skyIntensity);

        ambient = findViewById(R.id.ambient);
        // ambient_glow false: the glow is still worked out, but never drawn.
        if (!cfg.ambientGlow) ambient.setVisibility(View.GONE);
        // The glow is one bitmap, so its alpha can be applied while drawing it. Otherwise every frame of
        // a fade renders it into a full-screen offscreen buffer first.
        ambient.forceHasOverlappingRendering(false);
        heroName = findViewById(R.id.heroName);
        heroWatchNext = findViewById(R.id.heroWatchNext);
        featuredBackdrop = findViewById(R.id.featuredBackdrop);
        featuredImage = findViewById(R.id.featuredImage);
        featuredTitle = findViewById(R.id.featuredTitle);
        featuredDetails = findViewById(R.id.featuredDetails);
        dockTitleEnabled = cfg.dockTitle;
        heroLogo = findViewById(R.id.heroLogo);
        heroFade = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{Color.TRANSPARENT, Color.TRANSPARENT});
        findViewById(R.id.heroFade).setBackground(heroFade);
        compactPreview = findViewById(R.id.compactPreview);
        editModeLabel = findViewById(R.id.editModeLabel);
        hero = findViewById(R.id.hero);
        hero.setClipToOutline(true);
        // The hero is now a group (name, and the cinematic lines): without this every fade of the default
        // shelf would render it through an offscreen buffer first, as the glow above notes.
        hero.forceHasOverlappingRendering(false);
        heroMeta = findViewById(R.id.heroMeta);
        heroDots = findViewById(R.id.heroDots);
        heroArt = findViewById(R.id.heroArt);
        cinematic = cfg.cinematicHome;
        if (cinematic) setUpCinematicShelf();
        // dock_title false: the name above the dock (and the cinematic lines under it) never shows; the glow
        // still follows the dock.
        if (!cfg.dockTitle) hero.setVisibility(View.GONE);
        greeting = findViewById(R.id.greeting);
        greetingColor = greeting.getCurrentTextColor();
        if (!cfg.brandName.isEmpty()) {
            TextView brand = findViewById(R.id.brand);
            brand.setText(cfg.brandName);
            brand.setVisibility(View.VISIBLE);
        }
        splash = findViewById(R.id.splash);
        splashName = findViewById(R.id.splashName);
        if (cfg.uiSounds) {
            sounds = new UiSounds(this);
            root.getViewTreeObserver().addOnGlobalFocusChangeListener((was, now) -> {
                if (was != null && now != null && SystemClock.elapsedRealtime() - navKeyAt < 300) sounds.move();
            });
        }
        bootSplash = cfg.bootSplash;
        if (bootSplash) {
            splashName.setText(cfg.brandName);
            IntentFilter screenOn = new IntentFilter(Intent.ACTION_SCREEN_ON);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenOnReceiver, screenOn, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenOnReceiver, screenOn);
            }
            int boot = Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, -1);
            if (boot != getPreferences(MODE_PRIVATE).getInt(SPLASH_BOOT_KEY, -2)) {
                getPreferences(MODE_PRIVATE).edit().putInt(SPLASH_BOOT_KEY, boot).apply();
                splashWindowEnd = SystemClock.elapsedRealtime() + SPLASH_WINDOW_MS;
                // Black from the first frame: the boot animation ends on it, and Home never flashes first.
                splash.setVisibility(View.VISIBLE);
            }
        }
        btnWifi = findViewById(R.id.btnWifi);
        headerPills = cfg.headerPills;
        if (!headerPills) btnWifi.setVisibility(View.GONE);
        shamsiDate = findViewById(R.id.shamsiDate);
        stats = findViewById(R.id.stats);
        raceCalendar = cfg.raceCalendar;
        racePanel = findViewById(R.id.racePanel);
        raceKicker = findViewById(R.id.raceKicker);
        raceHeadline = findViewById(R.id.raceHeadline);
        raceSessions = findViewById(R.id.raceSessions);
        showStats = cfg.showStats;
        shamsi = cfg.shamsiDate;
        greetingName = cfg.greetingName;
        if (shamsi) {
            shamsiDate.setVisibility(View.VISIBLE);
            TextView date = findViewById(R.id.date);
            date.setTextSize(11f);
            date.setPadding(0, (int) (4 * density), 0, 0);
        }
        vpnApp = cfg.vpnApp;
        moduleCards = cfg.moduleCards;
        hiddenApps = new HashSet<>(cfg.hiddenApps);

        grid = findViewById(R.id.grid);
        rtlAppGrid = getResources().getBoolean(R.bool.rtl_app_grid);
        // Mirror only the app grid; the header and other locales keep their own layouts.
        grid.setLayoutManager(new GridLayoutManager(this, COLUMNS) {
            @Override
            protected boolean isLayoutRTL() {
                return rtlAppGrid;
            }

            /**
             * Every "bring this tile on screen" scroll lands here, both RecyclerView's own on focus and
             * onTileFocused's. The stock version treats the grid's top padding as the visible top, but that
             * padding only pushes the dock down the screen: grid rows scroll up into it. With the stock rule,
             * Up into a row above the padding dragged that row down to the padding line, cut it off at the
             * bottom of the screen and could scroll the focused tile out entirely, dropping focus into the
             * top bar. Grid tiles now scroll just enough to show the rect between the grid's top edge and its
             * bottom; dock tiles are left to onTileFocused, which parks the dock row on the padding line.
             */
            @Override
            public boolean requestChildRectangleOnScreen(@NonNull RecyclerView parent, @NonNull View child,
                                                         @NonNull Rect rect, boolean immediate,
                                                         boolean focusedChildVisible) {
                if (dockRow) {
                    if (getPosition(child) < COLUMNS) return false;
                    // The focused lower tile will be revealed by onTileFocused at the grid anchor.
                    // Skip RecyclerView's nearer scroll before it can start a second animation.
                    if (child.hasFocus() && shouldAnchorGrid(child)) return false;
                }
                int top = child.getTop() + rect.top;
                int bottom = top + rect.height();
                // A row already fully on screen stays put, even inside the bottom padding (the last row
                // rows_below_dock leaves visible ends there; nudging it up was the bug). A row that has to scroll
                // in still stops at the padding line, clear of the screen edge, as before.
                int limitBottom = getHeight() - getPaddingBottom();
                int dy;
                if (top < 0) dy = top;
                else if (bottom <= getHeight()) dy = 0;
                else dy = Math.min(top, bottom - limitBottom);
                if (dy == 0) return false;
                if (immediate || !animations) parent.scrollBy(0, dy);
                else scrollForFocus(parent, dy);
                return true;
            }
        });
        ((GridLayoutManager) grid.getLayoutManager()).setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override public int getSpanSize(int position) { return adapter != null && adapter.isFooterAt(position) ? COLUMNS : 1; }
        });
        grid.setHasFixedSize(true);
        grid.setItemAnimator(null);
        // Tiles that scroll out while one is carried come back from the view cache without a rebind; set their
        // dimming again whenever one attaches, so none stays dim after the drop.
        grid.addOnChildAttachStateChangeListener(new RecyclerView.OnChildAttachStateChangeListener() {
            @Override
            public void onChildViewAttachedToWindow(@NonNull View v) {
                v.setAlpha(tileAlpha(grid.getChildAdapterPosition(v)));
            }

            @Override
            public void onChildViewDetachedFromWindow(@NonNull View v) {
            }
        });
        if (dockRow) {
            dockDecoration = new DockDecoration(COLUMNS, density, cinematic);
            grid.addItemDecoration(dockDecoration);
        }
        if (animations) {
            int enterAnim = reducedMotion ? R.anim.tile_enter_reduced : R.anim.tile_enter;
            float enterDelay = reducedMotion ? 0f : 0.06f;
            grid.setLayoutAnimation(new LayoutAnimationController(
                    AnimationUtils.loadAnimation(this, enterAnim), enterDelay));
        }
        adapter = new AppAdapter(this, this, COLUMNS, cfg, tileArtworkExecutor);
        dockApps = cfg.dockApps;
        adapter.setSavedOrder(Order.load(Order.file(this)));
        grid.setAdapter(adapter);

        // Push the dock row towards the bottom of the screen, leaving room for
        // rows_below_dock grid rows under it; the rest of the grid stays below until you press Down.
        int rowsBelowDock = cfg.rowsBelowDock;
        grid.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int h = b - t;
            // Item height follows the tile size, which follows the columns and the rows that must fit (AppAdapter.tileWidthPx).
            int inner = (r - l) - grid.getPaddingLeft() - grid.getPaddingRight();
            int tileW = AppAdapter.tileWidthPx(inner, h, COLUMNS, rowsBelowDock, cfg.dockTitle, cfg.dockRow, density);
            int itemH = AppAdapter.itemHeightPx(AppAdapter.tileHeightPx(tileW), density);
            int dockRow = itemH + (int) (AppAdapter.DOCK_EXTRA_DP * density);   // item height plus DockDecoration offsets
            int gridRows = itemH * rowsBelowDock;
            // Keep the hero below the header when the library is enabled on a short screen,
            // even when the theme requests an extra visible row below the dock.
            int shelfClearance = cfg.appLibrary ? hero.getMeasuredHeight() + (int) (40 * density) : 0;
            int want = Math.max(shelfClearance, h - dockRow - gridRows - (int) (AppAdapter.BOTTOM_ROOM_DP * density));
            // Where the rows cannot fit even at the smallest tile (3 rows with the title on), the title keeps its
            // room above the dock and the last rows run off the bottom instead of the title drawing over the clock.
            if (MainActivity.this.dockRow && cfg.dockTitle && rowsBelowDock > 0) want = Math.max(want, (int) (AppAdapter.TITLE_ROOM_DP * density));
            // No dock to push down: the grid starts at the top, with room for the first row's zoom and glass.
            if (!MainActivity.this.dockRow) want = (int) (AppAdapter.TOP_ROOM_DP * density);
            // dock_top_dp: the dock tiles' top edge at a fixed height on the screen. The first card sits under
            // the grid's top padding, DockDecoration's 6dp and the item's own 8dp.
            if (MainActivity.this.dockRow && cfg.dockTopDp >= 0) {
                int[] at = new int[2];
                grid.getLocationInWindow(at);
                want = Math.max(0, Math.round(cfg.dockTopDp * density) - at[1] - Math.round((6 + 8) * density));
            }
            if (grid.getPaddingTop() != want) {
                grid.setPadding(grid.getPaddingLeft(), want, grid.getPaddingRight(), grid.getPaddingBottom());
            }

        });

        grid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView rv, int state) {
                boolean scrolling = rv.getScrollState() != RecyclerView.SCROLL_STATE_IDLE;
                adapter.setArtworkScrolling(scrolling);
                if (scrolling) cancelGridWarmup();
                else scheduleGridWarmup();
                if (!scrolling && featuredUpdatePending && heroShown && lastFocused < COLUMNS) {
                    updateHeroWatchNext(lastFocused);
                }
            }

            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (wallpaperBlur != null) setScrolledDown(rv.computeVerticalScrollOffset() > 0);
                updateDockClipping();
            }
        });



        btnInputs = findViewById(R.id.btnInputs);
        View btnSettings = findViewById(R.id.btnSettings);
        btnInputs.setOnClickListener(v -> showInputs());
        btnWifi.setOnClickListener(v -> openNetworkPill());
        btnWifi.setOnLongClickListener(v -> {
            open(systemIntent(Settings.ACTION_WIFI_SETTINGS));
            return true;
        });
        btnSettings.setOnClickListener(v -> showSettingsMenu());
        View btnLibraryTop = findViewById(R.id.btnLibraryTop);
        btnLibraryTop.setVisibility(cfg.appLibrary ? View.VISIBLE : View.GONE);
        btnLibraryTop.setOnClickListener(v -> showAppLibrary(v));
        btnReorder = findViewById(R.id.btnReorder);
        btnReorder.setOnClickListener(v -> toggleReorder());
        btnReorder.setVisibility(cfg.reorderButton ? View.VISIBLE : View.GONE);

        // Keep focus on the top bar at its ends and at the top: Android's focus finder would otherwise
        // jump to a tile far below when there is nothing in that direction.
        boolean rtlMenuBar = getResources().getBoolean(R.bool.rtl_menu_bar);
        View.OnKeyListener pillKeys = (v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) return true;
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                // Back to the dock tile Up came from, not wherever the focus finder lands.
                focusTile(lastFocused % COLUMNS);
                return true;
            }
            int firstButton = btnInputs.getVisibility() == View.VISIBLE ? R.id.btnInputs : R.id.btnWifi;
            int leftButton = rtlMenuBar ? R.id.btnSettings : firstButton;
            int rightButton = rtlMenuBar ? firstButton : R.id.btnSettings;
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) return v.getId() == leftButton;
            return keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && v.getId() == rightButton;
        };
        btnInputs.setOnKeyListener(pillKeys);
        btnWifi.setOnKeyListener(pillKeys);
        btnSettings.setOnKeyListener(pillKeys);
        btnReorder.setOnKeyListener(pillKeys);
        btnLibraryTop.setOnKeyListener(pillKeys);
        if (advancedEffects) {
            for (View button : new View[]{btnInputs, btnWifi, btnReorder, btnSettings}) {
                button.setOnFocusChangeListener((view, focused) -> view.animate()
                        .scaleX(focused ? 1.04f : 1f).scaleY(focused ? 1.04f : 1f)
                        .setDuration(160).start());
            }
        }
        if (festive) applyFestiveSkin((TextView) btnInputs, (TextView) btnSettings);



        packageFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        packageFilter.addDataScheme("package");

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(packageReceiver, packageFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(packageReceiver, packageFilter);
        }
        // Not after recreate(): the launch intent survives it and would open the settings again.
        if (savedInstanceState == null) openLauncherSettingsIfAsked(getIntent());
    }

    private boolean openLauncherSettingsIfAsked(Intent intent) {
        if (intent == null || !ACTION_LAUNCHER_SETTINGS.equals(intent.getAction())) return false;
        setIntent(new Intent(Intent.ACTION_MAIN));
        startActivityForResult(new Intent(this, LauncherSettingsActivity.class), LAUNCHER_SETTINGS_REQUEST);
        return true;
    }

    /**
     * Home pressed while Home is already in front: singleTask delivers it here, then onResume runs.
     * Back to the top with the first dock tile focused, like the stock launcher. Back from an app
     * never comes this way, so returning to the app you left from is unchanged (#118).
     */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (openLauncherSettingsIfAsked(intent)) return;
        if (intent == null || !intent.hasCategory(Intent.CATEGORY_HOME)) return;
        navigationRevision++;
        cancelEditFocus();
        grid.scrollToPosition(0);
        lastFocused = 0;
        lastFocusedKey = adapter.getItemCount() > 0 ? adapter.keyAt(0) : null;
        homeInteracted = false;
        if (catalog != null) restoreFocus();
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
        if (tim != null) tim.registerCallback(inputCallback, handler);
        if (cm != null) {
            cm.registerDefaultNetworkCallback(networkCallback);
            cm.registerNetworkCallback(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build(), vpnCallback);
        }
    }


    @Override
    protected void onResume() {
        super.onResume();
        adapter.setArtworkVisible(true);
        navigationHints = getSharedPreferences(Config.SETTINGS_NAME, MODE_PRIVATE)
                .getBoolean(Config.NAV_HINTS_KEY, true);
        if (checkSelfPermission(WatchNext.PERMISSION) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            handler.postDelayed(refreshWatchNext, 300);
        }
        // A festival that started or ended while Home was in the background: rebuild with or without it.
        if (festive != festival.active(LocalDate.now())) {
            recreate();
            return;
        }
        promptsPaused = false;
        if (catalogDirty) reloadApps(catalog == null);
        resumed = true;
        scheduleGridWarmup();
        if (bootSplash) {
            if (SystemClock.elapsedRealtime() < splashWindowEnd) showSplash();
            else if (!splashShowing) splash.setVisibility(View.GONE);
        }
        updateGreeting();
        // Home can come back already scrolled to the top without a scroll event (a rebuild): match the background.
        if (wallpaperBlur != null) grid.post(() -> setScrolledDown(grid.computeVerticalScrollOffset() > 0));
        updateRace();
        requestStatusRefresh();
        if (showStats) startStats();
        sky.update();
        wallpaperPlayer.start();
        handler.postDelayed(minuteTick, MINUTE_MS);
        if (festive && diya != null) {
            diya.start();
            LocalDate today = LocalDate.now();
            if (!reducedMotion && !today.equals(lastPetalShower)) {
                lastPetalShower = today;
                handler.postDelayed(this::playPetalShower, 450);
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == LAUNCHER_SETTINGS_REQUEST && resultCode == RESULT_OK) recreate();
    }

    @Override public void recreate() {
        if (savingOrder) {
            recreateAfterOrderSave = true;
            return;
        }
        super.recreate();
    }

    private static ExecutorService backgroundExecutor(String name, int workers) {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(workers, workers, 3, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), task -> new Thread(() -> {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                    task.run();
                }, name));
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    private void invalidateCatalog(String pkg) {
        if (pkg != null) changedPackages.add(pkg);
        catalogDirty = true;
        if (started) reloadApps(false);
    }

    /** Rebuilds the tiles (and the module cards), then puts focus back where it was. */
    private void reloadApps(boolean animate) {
        if (catalogLoading) return;
        catalogDirty = false;
        catalogLoading = true;
        AppAdapter.Catalog previous = catalog;
        Set<String> invalidated = new HashSet<>(changedPackages);
        changedPackages.clear();
        catalogExecutor.execute(() -> {
            List<Cards.Card> none = Collections.emptyList();
            List<Cards.Card> discovered = moduleCards
                    ? CardFeature.run(() -> Cards.discover(this, hiddenApps, Cards.load(Cards.storeFile(this))), none)
                    : none;
            AppAdapter.Catalog fresh = adapter.scan(discovered.isEmpty() ? none
                    : CardFeature.run(() -> Cards.shown(discovered), none), previous, invalidated);
            handler.post(() -> {
                if (isDestroyed() || isFinishing()) return;
                catalogLoading = false;
                if (catalogDirty) {
                    changedPackages.addAll(invalidated);
                    if (started) reloadApps(animate);
                    return;
                }
                catalog = fresh;
                cards = discovered;
                applyApps(animate && resumed);
                if (appLibrary != null) appLibrary.refresh();
                if (moduleCardRows != null && moduleCardRows.isAttachedToWindow()) {
                    CardFeature.run(() -> {
                        updateCardStates(moduleCardRows);
                        return null;
                    }, null);
                }
            });
        });
    }

    private void applyApps(boolean animate) {
        cancelPendingFocusScroll();
        RecyclerView.ViewHolder footer = grid.findViewHolderForAdapterPosition(adapter.appCount());
        final View focusedFooter = adapter.isFooterAt(adapter.appCount()) && footer != null
                ? footer.itemView.findFocus() : null;
        // Capture the app before rebinding can move focus and overwrite its key.
        final String returnKey = lastFocusedKey;
        final int returnSlot = lastFocused;
        final boolean initialFocus = animate && !homeInteracted && openPopup == null;
        initialFocusPending = initialFocus && !hasWindowFocus();
        final boolean restoreFocus = appLibrary == null && openPopup == null && hasWindowFocus()
                && (grid.hasFocus() || initialFocus);
        if (restoreFocus && focusedFooter == null) {
            heroShown = false;
            hero.setAlpha(0f);
            ambient.setAlpha(0f);
            heroArt.animate().cancel();
            heroArt.setAlpha(0f);
        }
        reloadTiles();
        if (animate && animations && !reducedMotion) grid.scheduleLayoutAnimation();

        if (restoreFocus) {
            if (focusedFooter != null) restoreFooterFocus(focusedFooter);
            else restoreFocus();
        } else {
            // A package change must not steal focus from a top button or the Inputs popup.
            int pos = adapter.positionOf(returnKey);
            lastFocused = Math.max(0, Math.min(pos >= 0 ? pos : returnSlot, adapter.appCount() - 1));
            lastFocusedKey = adapter.keyAt(lastFocused);
            if (pos < 0) hideHero();
            // A newly installed app may have brought a card with it.
            tilesReady = true;
            showCardPrompt();
        }
    }

    private void restoreFooterFocus(View previous) {
        Object key = previous.getTag();
        boolean library = previous.getId() == R.id.btnLibrary;
        grid.post(() -> {
            if (!hasWindowFocus() || openPopup != null) return;
            int position = adapter.appCount();
            RecyclerView.ViewHolder footer = grid.findViewHolderForAdapterPosition(position);
            if (adapter.isFooterAt(position) && footer != null) {
                if (footer.itemView.hasFocus()) return;
                View target = library ? footer.itemView.findViewById(R.id.btnLibrary)
                        : key == null ? null : footer.itemView.findViewWithTag(key);
                if (target != null && target.requestFocus()) return;
            }
            focusFooter(!library, key);
        });
    }

    /**
     * Rebuilds the tiles; the module cards the owner chose to show stand in for their app's tile.
     * Every step into the card code runs under CardFeature: if it fails, the tiles are the ordinary
     * ones and cards stay off for this process.
     */
    private void reloadTiles() {
        featuredKey = null;
        if (reordering) endReorder(false, false);
        // Read these before reload(): rebinding can move focus to the first tile and overwrite them.
        final String returnKey = lastFocusedKey;
        final int returnSlot = lastFocused;
        heroArtCache.clear();
        heroArtKey = null;
        adapter.applyCatalog(catalog);
        lastFocusedKey = returnKey;
        lastFocused = returnSlot;
    }

    /**
     * Return to the app we left from, or the same slot if that app is gone. Always refocus: after
     * reload() the view that holds focus may no longer show the app it had.
     */
    private void restoreFocus() {
        final boolean returnToLibrary = libraryFocusPending;
        final String returnKey = lastFocusedKey;
        final int returnSlot = lastFocused;
        grid.post(() -> {
            int pos = adapter.positionOf(returnKey);
            if (returnToLibrary || libraryFocusPending) focusLibrary();
            else focusTile(pos >= 0 ? pos : returnSlot);
            tilesReady = true;
            showCardPrompt();
        });
    }

    @Override
    protected void onPause() {
        super.onPause();
        cancelShelfPreview();
        adapter.setArtworkVisible(false);
        resumed = false;
        cancelGridWarmup();
        cancelEditFocus();
        // Another app or an input took over (or a key skipped it): the splash never waits behind it.
        if (bootSplash) {
            handler.removeCallbacks(endSplash);
            splash.animate().cancel();
            splashShowing = false;
            splash.setVisibility(View.GONE);
        }
        endReorder(false, false);
        wallpaperPlayer.stop();
        stopAmbientAnimation();
        hero.animate().cancel();
        ambient.animate().cancel();
        heroArt.animate().cancel();
        handler.removeCallbacks(minuteTick);
        stopStats();
        if (diya != null) diya.stop();
        cancelPendingFocusScroll();
        // Nothing of ours stays on screen over another app; an undecided prompt simply returns next time.
        if (cardPrompt != null) cardPrompt.dismiss();
        if (appLibrary != null) appLibrary.close();
        if (openPopup != null) openPopup.dismiss();
    }

    @Override
    protected void onStop() {
        super.onStop();
        started = false;
        cancelShelfPreview();
        shelfPreviews.evictAll();
        statusGeneration++;
        handler.removeCallbacks(refreshStatus);
        handler.removeCallbacks(refreshWatchNext);
        watchNextGeneration++;
        loadingWatchNext = false;
        showWatchNextWhenReady = false;
        cancelCoverJobs();
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
        if (tim != null) tim.unregisterCallback(inputCallback);
        if (cm != null) {
            cm.unregisterNetworkCallback(networkCallback);
            cm.unregisterNetworkCallback(vpnCallback);
        }
    }


    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            if (dockEditFocusPending) focusDockEditor();
            else if (libraryFocusPending && appLibrary == null) focusLibrary();
            else if (initialFocusPending) {
                initialFocusPending = false;
                if (!homeInteracted && openPopup == null) restoreFocus();
            }
            scheduleGridWarmup();
            showCardPrompt();
        } else {
            cancelGridWarmup();
        }
    }

    @Override
    protected void onDestroy() {
        cancelGridWarmup();
        super.onDestroy();
        if (bootSplash) unregisterReceiver(screenOnReceiver);
        if (sounds != null) sounds.release();
        wallpaperPlayer.close();
        cancelCoverJobs();
        artworkExecutor.shutdownNow();
        adapter.closeArtwork();
        tileArtworkExecutor.shutdownNow();
        catalogExecutor.shutdownNow();
        handler.removeCallbacks(refreshStatus);
        handler.removeCallbacks(refreshWatchNext);
        unregisterReceiver(packageReceiver);
    }


    /**
     * A Settings button sent as a keycode (settings_key_keycodes, e.g. 83 on TCL Google TV remotes) opens the same
     * thing HomeKeyService would. While that service runs it consumes the key first; without it (not enabled,
     * or switched off by a force-stop) the stock launcher that used to handle the key is gone, and the button did
     * nothing even on Home.
     */
    private boolean handleSettingsKey(KeyEvent event) {
        for (int code : settingsKeycodes) {
            if (event.getKeyCode() != code) continue;
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                open(settingsKeyPanel ? new Intent(this, QuickSettingsActivity.class)
                        : systemIntent(Settings.ACTION_SETTINGS));
            }
            return true;
        }
        return false;
    }

    // ---- blurred background below the dock ---------------------------------------------------------

    /**
     * Below the dock: the blurred wallpaper fades in and the brand and clock fade out; back on the dock, the
     * reverse. Once the blur is fully in, the sharp wallpaper under it is no longer drawn, so the GPU still
     * paints one full-screen picture per frame.
     */
    private void setScrolledDown(boolean down) {
        if (wallpaperBlur == null || down == scrolledDown) return;
        scrolledDown = down;
        long ms = !animations ? 0 : reducedMotion ? 150 : 300;
        wallpaperBlur.animate().cancel();
        leftBlock.animate().cancel();
        if (down) {
            wallpaperBlur.setVisibility(View.VISIBLE);
            wallpaperBlur.animate().alpha(1f).setDuration(ms).withEndAction(() -> root.setBackground(null)).start();
        } else {
            root.setBackground(sharpWallpaper);
            wallpaperBlur.animate().alpha(0f).setDuration(ms)
                    .withEndAction(() -> wallpaperBlur.setVisibility(View.GONE)).start();
        }
        leftBlock.animate().alpha(down ? 0f : 1f).setDuration(ms).start();
    }

    // ---- boot splash -----------------------------------------------------------------------------

    /** brand_name fades in on black, holds, and Home fades in under it. Any key but volume skips the rest. */
    private void showSplash() {
        if (sounds != null) sounds.startup();
        splashWindowEnd = 0;
        splashShowing = true;
        handler.removeCallbacks(endSplash);
        splash.animate().cancel();
        splashName.animate().cancel();
        splash.setAlpha(1f);
        splash.setVisibility(View.VISIBLE);
        splashName.setAlpha(0f);
        splashName.setScaleX(0.96f);
        splashName.setScaleY(0.96f);
        splashName.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(reducedMotion || !animations ? 300 : 900)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f)).start();
        handler.postDelayed(endSplash, SPLASH_HOLD_MS);
    }

    private void hideSplash(long ms) {
        if (splash.getVisibility() != View.VISIBLE) return;
        splashShowing = false;
        handler.removeCallbacks(endSplash);
        splash.animate().alpha(0f).setDuration(ms)
                .withEndAction(() -> splash.setVisibility(View.GONE)).start();
    }

    private static boolean isVolumeKey(int code) {
        return code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_VOLUME_MUTE;
    }

    // ---- reorder ---------------------------------------------------------------------------------



    /**
     * Reorder mode (top-bar button). While it is on, every key comes here first:
     * - nothing carried: arrows move focus as usual; OK on a tile picks it up instead of opening the app;
     *   Back ends the mode and saves the order.
     * - a tile carried: arrows move it; Back (or OK) puts it down and the mode stays on for the next one.
     * Other keys (volume, Home) pass through; leaving the launcher cancels an unconfirmed move.
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            homeInteracted = true;
            navigationRevision++;
            cancelGridWarmup();
        }
        if (splashShowing && !isVolumeKey(event.getKeyCode())) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) hideSplash(200);
            return true;
        }
        if (sounds != null && event.getAction() == KeyEvent.ACTION_DOWN) {
            int code = event.getKeyCode();
            if (code >= KeyEvent.KEYCODE_DPAD_UP && code <= KeyEvent.KEYCODE_DPAD_RIGHT) {
                navKeyAt = SystemClock.elapsedRealtime();
            } else if ((code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                    || code == KeyEvent.KEYCODE_NUMPAD_ENTER) && event.getRepeatCount() == 0 && getCurrentFocus() != null) {
                sounds.select();
            }
        }
        if (handleSettingsKey(event)) return true;
        if (!reordering) return super.dispatchKeyEvent(event);
        if (dockEditing) return dispatchDockEdit(event);
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        int code = event.getKeyCode();
        boolean ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
        boolean back = code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE;
        if (movingKey != null) {
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (down) moveBy(code);
                    return true;
                default:
                    if (ok || back) {
                        if (!down) {
                            endReorder(ok, true);
                        }
                        return true;
                    }
                    return super.dispatchKeyEvent(event);
            }
        }
        if (back) {
            if (!down) endReorder(false, true);
            return true;
        }
        int pos = focusedTilePosition();
        if (ok && grid.hasFocus()) {
            // RecyclerView can briefly report NO_POSITION during a move or rebind. Still consume
            // OK on the grid: falling through would let the focused card open its app in reorder mode.
            if (!down && pos >= 0) pickUp(pos);
            return true;
        }
        return super.dispatchKeyEvent(event);   // arrows navigate; OK on a top-bar pill works as usual
    }

    /** Adapter position of the focused tile, or -1 when focus is not on a tile. */
    private int focusedTilePosition() {
        View f = getCurrentFocus();
        if (f == null || f.getId() != R.id.card || !(f.getParent() instanceof View)) return -1;
        return grid.getChildAdapterPosition((View) f.getParent());
    }

    /** The reorder button: turns the mode on (focus goes back to the last tile), or off again. */
    private void toggleReorder() {
        if (reordering) {
            endReorder(false, true);
            return;
        }
        if (!beginReorder()) return;
        focusTile(Math.max(0, Math.min(lastFocused, adapter.movableCount() - 1)));
        showEditHint(R.string.edit_pick_tile, R.string.edit_pick_tile_short);
    }

    /** The start shared by reorder and edit-dock mode. False when there is nothing to move. */
    private boolean beginReorder() {
        if (savingOrder) return false;
        List<String> keys = adapter.movableKeys();
        if (keys.size() < 2) return false;
        reordering = true;
        orderAtStart = keys;
        editReturnKey = lastFocusedKey;

        btnReorder.setActivated(true);
        return true;
    }

    /** Edit dock (Settings menu): focus goes to the first dock place, which OK then chooses. */
    private void startDockEdit() {
        startDockEdit(null);
    }

    private void startDockEdit(String pinKey) {
        if (adapter.dockFilled() == 0) return;
        if (reordering) endReorder(false, false);
        if (!beginReorder()) return;
        dockEditing = true;
        dockPinKey = pinKey;
        dockEditSlot = -1;
        dockEditFocusPending = true;
        if (pinKey == null) showEditHint(R.string.edit_pick_slot, R.string.edit_pick_slot_short);
        else showEditHint(R.string.edit_pin_slot, R.string.edit_pin_slot_short);
        focusDockEditor();
    }

    private void showEditHint(int hint, int shortHint) {
        editModeLabel.setText(navigationHints ? hint : shortHint);
        editModeLabel.setVisibility(View.VISIBLE);
    }

    private void focusDockEditor() {
        if (!dockEditing || !hasWindowFocus()) return;
        dockEditFocusPending = false;
        ((GridLayoutManager) grid.getLayoutManager()).scrollToPositionWithOffset(0, 0);
        grid.post(() -> {
            if (dockEditing && dockEditSlot < 0) focusTile(0);
        });
    }

    /**
     * Keys in edit-dock mode. First OK on a dock tile chooses that place (the other dock tiles dim) and focus moves
     * to the grid; then OK on any tile swaps that app into the place, saves the order and ends the mode. Back goes
     * one step back: from choosing the app to choosing the place, and from there out of the mode.
     */
    private boolean dispatchDockEdit(KeyEvent event) {
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        int code = event.getKeyCode();
        boolean ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
        boolean back = code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE;
        if (dockEditSlot < 0 && (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN)) {
            return true;
        }
        if (back) {
            if (!down) {
                if (dockEditSlot >= 0) {
                    int slot = dockEditSlot;
                    dockEditSlot = -1;
                    showEditHint(R.string.edit_pick_slot, R.string.edit_pick_slot_short);
                    dimOthers();
                    focusTile(slot);
                } else {
                    endReorder(false, true);
                }
            }
            return true;
        }
        int pos = focusedTilePosition();
        if (ok) {
            if (!down && pos >= 0) {
                int n = adapter.movableCount();
                if (dockEditSlot < 0) {
                    if (pos < adapter.dockFilled()) {
                        if (dockPinKey != null) {
                            int incoming = adapter.positionOf(dockPinKey);
                            if (incoming >= 0) swapIntoDock(pos, incoming);
                            else endReorder(false, true);
                            return true;
                        }
                        dockEditSlot = pos;
                        dimOthers();
                        focusTile(Math.min(COLUMNS, n - 1));
                        editModeLabel.setText(getString(navigationHints ? R.string.edit_pick_app
                                : R.string.edit_pick_app_short, adapter.labelAt(pos)));
                    }
                } else if (pos < n) {
                    swapIntoDock(dockEditSlot, pos);
                }
            }
            return true;   // never opens the app while editing
        }
        return super.dispatchKeyEvent(event);   // arrows navigate as usual
    }

    /** Puts the app at pos into dock place slot, and the app that was there where the chosen one was; then saves. */
    private void swapIntoDock(int slot, int pos) {
        keepScroll(() -> adapter.swap(pos, slot));
        lastFocusedKey = adapter.keyAt(slot);
        endReorder(true, true);
    }

    private void pickUp(int pos) {
        if (pos >= adapter.movableCount()) return;   // the "Default home" tile stays put
        movingKey = adapter.keyAt(pos);
        showEditHint(R.string.edit_move_tile, R.string.edit_move_tile_short);
        dimOthers();
    }

    /** Puts the carried tile down where it is; the mode stays on. */
    private void drop() {
        movingKey = null;
        dimOthers();
    }

    /** While a tile is carried, every other tile is dimmed so the carried one stands out; otherwise all are full. */
    private void dimOthers() {
        for (int i = 0; i < grid.getChildCount(); i++) {
            View item = grid.getChildAt(i);
            item.setAlpha(tileAlpha(grid.getChildAdapterPosition(item)));
        }
    }

    /** A tile's alpha: dim unless it is the carried one, or, in edit-dock mode, a dock tile other than the chosen place. */
    private void updateDockClipping() {
        RecyclerView.ViewHolder first = grid.findViewHolderForAdapterPosition(0);
        if (!dockRow || first == null) return;
        View card = first.itemView.findViewById(R.id.card);
        if (card == null) return;
        boolean obscured = first.itemView.getTop() + card.getTop() < 0;
        if (dockObscured != obscured) {
            dockObscured = obscured;
            dimOthers();
            grid.invalidate();
        }
    }

    private float tileAlpha(int pos) {
        if (dockObscured && pos >= 0 && pos < COLUMNS) return 0f;
        if (movingKey != null) {
            return pos != RecyclerView.NO_POSITION && movingKey.equals(adapter.keyAt(pos)) ? 1f : 0.45f;
        }
        if (dockEditSlot >= 0 && pos >= 0 && pos < COLUMNS && pos != dockEditSlot) return 0.45f;
        return 1f;
    }

    /** Ends the edit session. Only an explicit confirmation persists its order. */
    private void endReorder(boolean save, boolean refocus) {
        if (!reordering) return;
        cancelEditFocus();
        dockEditing = false;
        dockPinKey = null;
        dockEditFocusPending = false;
        editModeLabel.setVisibility(View.GONE);
        dockEditSlot = -1;
        String target = save ? (movingKey != null ? movingKey : lastFocusedKey) : editReturnKey;
        drop();
        reordering = false;
        btnReorder.setActivated(false);
        List<String> keys = adapter.movableKeys();
        List<String> before = orderAtStart;
        orderAtStart = null;
        editReturnKey = null;
        if (!keys.equals(before)) {
            if (save) {
                persistOrder(keys, target, refocus);
                return;
            }
            reloadTiles();
        }
        if (refocus) {
            int position = adapter.positionOf(target);
            if (position >= 0) refocusAfterLayout(position);
        }
    }

    private void persistOrder(List<String> keys, String target, boolean refocus) {
        Order order = new Order(Order.dockKey(dockApps), keys);
        java.io.File file = Order.file(this);
        long revision = navigationRevision;
        savingOrder = true;
        ORDER_WRITER.execute(() -> {
            boolean saved = Order.save(file, order);
            handler.post(() -> {
                if (isDestroyed()) return;
                savingOrder = false;
                if (saved) adapter.setSavedOrder(order);
                else Toast.makeText(this, R.string.reorder_not_saved, Toast.LENGTH_SHORT).show();
                if (recreateAfterOrderSave) {
                    recreateAfterOrderSave = false;
                    recreate();
                    return;
                }
                reloadTiles();
                if (refocus && navigationRevision == revision) refocusAfterLayout(adapter.positionOf(target));
            });
        });
    }

    private void moveOutOfFavorites(String key) {
        if (savingOrder) return;
        List<String> keys = adapter.movableKeys();
        if (Order.moveOutOfTopRow(keys, key, COLUMNS)) persistOrder(keys, key, true);
    }

    /**
     * Moves the carried tile one step. Left and Right wrap across rows, like a list; Up and Down move a whole row,
     * and Down into a short last row lands on its last tile. Nothing moves past either end or up into the top bar.
     */
    private void moveBy(int keyCode) {
        int from = adapter.positionOf(movingKey);
        int n = adapter.movableCount();
        if (from < 0 || from >= n) {
            drop();
            return;
        }
        int to;
        // rtl_app_grid (Hebrew) mirrors the grid: position 0 is on the right, so Left moves towards the end.
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) to = rtlAppGrid ? from + 1 : from - 1;
        else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) to = rtlAppGrid ? from - 1 : from + 1;
        else if (keyCode == KeyEvent.KEYCODE_DPAD_UP) to = from - COLUMNS;
        else if (from + COLUMNS < n) to = from + COLUMNS;
        else to = from / COLUMNS < (n - 1) / COLUMNS ? n - 1 : from;
        if (to < 0 || to >= n || to == from) return;
        keepScroll(() -> adapter.move(from, to));
        refocusAfterLayout(to);
    }

    /**
     * Applies an adapter change without the grid jumping. After a move the layout manager anchors on the focused
     * tile, keeping it at its old place on screen and shifting every other row; pinning the first visible row at its
     * current offset as the next layout's anchor keeps the scroll where it was. onTileFocused still scrolls
     * afterwards if the moved tile itself ends up off screen.
     */
    private void keepScroll(Runnable change) {
        GridLayoutManager lm = (GridLayoutManager) grid.getLayoutManager();
        int first = lm.findFirstVisibleItemPosition();
        View firstView = first != RecyclerView.NO_POSITION ? lm.findViewByPosition(first) : null;
        int offset = firstView != null ? lm.getDecoratedTop(firstView) - grid.getPaddingTop() : 0;
        change.run();
        if (firstView != null) lm.scrollToPositionWithOffset(first, offset);
    }

    /**
     * Restore focus to the moved tile once the grid applies the latest edit.
     * The grid has a fixed size, so it applies adapter changes on the next animation frame rather than in a layout
     * pass; until then it cannot find the tile by position. Wait frame by frame (at most 10) for that. No focus
     * change fires for a moved tile, so focusTile's already-focused path calls onTileFocused itself.
     */
    private void refocusAfterLayout(int pos) {
        cancelEditFocus();
        if (pos < 0) return;
        pendingEditFocus = new Runnable() {
            int frames;

            @Override
            public void run() {
                if (pendingEditFocus != this) return;
                if ((!hasWindowFocus() || grid.hasPendingAdapterUpdates() || grid.isLayoutRequested())
                        && resumed && ++frames < 10) {
                    grid.postOnAnimation(this);
                    return;
                }
                pendingEditFocus = null;
                if (!resumed || !hasWindowFocus() || openPopup != null) return;
                if (grid.isInTouchMode()) {
                    RecyclerView.ViewHolder holder = grid.findViewHolderForAdapterPosition(pos);
                    View card = holder == null ? null : holder.itemView.findViewById(R.id.card);
                    if (card != null) card.requestFocusFromTouch();
                }
                focusTile(pos);
                dimOthers();
            }
        };
        grid.postOnAnimation(pendingEditFocus);
    }

    private void cancelEditFocus() {
        if (pendingEditFocus == null) return;
        grid.removeCallbacks(pendingEditFocus);
        pendingEditFocus = null;
    }

    @Override
    public void onBackPressed() {
        // Home screen: Back goes nowhere.
    }

    // ---- tile focus ------------------------------------------------------------------------------

    @Override
    public void onLibraryRequested() {
        showAppLibrary(null);
    }

    private void showAppLibrary(View anchor) {
        if (appLibrary != null) appLibrary.close();
        if (openPopup != null) openPopup.dismiss();
        libraryFocusPending = false;
        appLibrary = new AppLibraryDialog(this, animations, reducedMotion, adapter::containsPackage, () -> invalidateCatalog(null), () -> {
            appLibrary = null;
            openPopup = null;
            if (anchor != null) {
                anchor.post(anchor::requestFocus);
                return;
            }
            libraryFocusPending = true;
            grid.post(() -> {
                if (libraryFocusPending && appLibrary == null && hasWindowFocus() && !isFinishing()) focusLibrary();
            });
        });
        openPopup = appLibrary.popup;
        appLibrary.show();
    }

    @Override
    public void onTileFocused(int position, View card) {
        lastFocused = position;
        lastFocusedKey = adapter.keyAt(position);
        // The shelf position depends on the tile's layout bounds.
        if (card.getWidth() == 0) {
            card.post(() -> {
                if (card.isFocused() && card.getWidth() > 0) onTileFocused(position, card);
            });
            return;
        }
        float pad = 6f * density;
        View item = (View) card.getParent();
        if (dockRow && position < COLUMNS) {
            // Dock: park it at the bottom of the screen and show the top shelf for this app.
            int decoratedTop = item.getTop() - (int) (6 * density);
            int dy = decoratedTop - grid.getPaddingTop();
            // Avoid scrolling a row that is already aligned.
            boolean scroll = Math.abs(dy) > (int) (8 * density);
            if (scroll) {
                if (!animations) grid.scrollBy(0, dy);
                else scrollForFocus(grid, dy);
            }
            compactPreview.animate().cancel();
            compactPreview.setVisibility(View.INVISIBLE);
            int shelfAnchor = 0;
            if (!usesStaticShelf()) {
                tileRect.set(0, 0, card.getWidth(), card.getHeight());
                root.offsetDescendantRectToMyCoords(card, tileRect);
                shelfAnchor = tileRect.top - (scroll ? dy : 0);
            }
            showHero(position, shelfAnchor);
            scheduleGridWarmup();
        } else {
            finishGridWarmup();
            // A plain grid (dock_row false) has no dock to carry the glow, so it follows every tile there.
            boolean anchorGrid = dockRow && shouldAnchorGrid(item);
            if (dockRow) {
                hideHero();
                showCompactPreview(position);
            } else {
                showGlowOnly(position);
            }
            if (anchorGrid) {
                int scroll = item.getTop() - gridAnchor();
                if (animations) scrollForFocus(grid, scroll);
                else grid.scrollBy(0, scroll);
            } else {
                revealRect.set(0, -(int) pad * 2, item.getWidth(), item.getHeight() + (int) pad);
                grid.requestChildRectangleOnScreen(item, revealRect, !animations);
            }
        }
    }

    private boolean canWarmGrid() {
        return !gridWarmupDone && resumed && dockRow && animations && !splashShowing && !reordering
                && hasWindowFocus() && openPopup == null && lastFocused < COLUMNS
                && adapter.appCount() > COLUMNS && grid.getScrollState() == RecyclerView.SCROLL_STATE_IDLE
                && grid.findFocus() != null;
    }

    private void scheduleGridWarmup() {
        if (gridWarmupScheduled || !canWarmGrid()) return;
        gridWarmupScheduled = true;
        grid.postDelayed(warmGrid, GRID_WARMUP_DELAY_MS);
    }

    private void warmGrid() {
        gridWarmupScheduled = false;
        if (!canWarmGrid()) return;
        if (grid.isLayoutRequested() || grid.hasPendingAdapterUpdates()) {
            scheduleGridWarmup();
            return;
        }
        // One small allocation per frame while idle, only until the first row is ready.
        if (adapter.warmRecycledTile(grid)) {
            gridWarmupScheduled = true;
            grid.postOnAnimation(warmGrid);
        } else {
            // Leave the caption measured while it is still invisible.
            bindCompactPreview(Math.min(lastFocused + COLUMNS, adapter.appCount() - 1));
            gridWarmupDone = true;
        }
    }

    private void cancelGridWarmup() {
        if (!gridWarmupScheduled) return;
        grid.removeCallbacks(warmGrid);
        gridWarmupScheduled = false;
    }

    private void finishGridWarmup() {
        cancelGridWarmup();
        gridWarmupDone = true;
    }

    private boolean shouldAnchorGrid(View item) {
        return compactPreview.getVisibility() != View.VISIBLE && item.getTop() > gridAnchor();
    }

    private int gridAnchor() {
        return Math.round(32 * density);
    }

    private void scrollForFocus(RecyclerView target, int dy) {
        if (reducedMotion) target.smoothScrollBy(0, dy, gridEase, 145);
        else target.smoothScrollBy(0, dy);
    }

    private boolean usesStaticShelf() {
        return dockTitleEnabled && !cinematic && ambient.getVisibility() != View.VISIBLE;
    }

    @Override public void onTileArtworkChanged(int position) {
        if (position != lastFocused) return;
        if (dockRow && position < COLUMNS && heroShown) {
            featuredKey = null;
            if (usesStaticShelf()) {
                updateHeroWatchNext(position);
            } else {
                fillHero(position, adapter.labelAt(position));
                setAmbient(adapter.ambientColorAt(position));
                if (cinematic) {
                    heroArtKey = null;
                    showHeroArt(position);
                }
            }
        } else if (dockRow && position >= COLUMNS && compactPreview.getVisibility() == View.VISIBLE) {
            showCompactPreview(position);
        } else if (!dockRow && ambient.getVisibility() == View.VISIBLE) {
            setAmbient(adapter.ambientColorAt(position));
        }
    }

    // ---- top shelf -------------------------------------------------------------------------------

    private void showHero(int position, float dockTopInRoot) {
        if (usesStaticShelf()) {
            updateHeroWatchNext(position);
            heroShown = true;
            return;
        }
        String label = adapter.labelAt(position);
        int color = ambient.getVisibility() == View.VISIBLE ? adapter.ambientColorAt(position) : 0;
        float y = dockTopInRoot - 23 * density - hero.getHeight();
        boolean changed = !label.contentEquals(heroName.getText());
        if (cinematic) showHeroArt(position);

        if (!animations || reducedMotion) {
            // Snap the shelf instead of sliding and fading it: each of those frames repaints the
            // full-screen panel, and this switch exists for the GPUs that cannot afford it.
            hero.animate().cancel();
            ambient.animate().cancel();
            fillHero(position, label);
            hero.setY(y);
            hero.setTranslationX(0f);
            if (animations && (changed || !heroShown)) {
                hero.setAlpha(0.65f);
                hero.animate().alpha(1f).setDuration(140).start();
            } else hero.setAlpha(1f);
            setAmbient(color);
            if (!animations) {
                ambient.setAlpha(1f);
                heroShown = true;
            } else if (!heroShown) {
                ambient.setAlpha(0f);
                ambient.animate().alpha(1f).setDuration(160).start();
                heroShown = true;
            }
            return;
        }

        if (!heroShown) {
            stopAmbientAnimation();
            hero.animate().cancel();
            ambient.animate().cancel();
            fillHero(position, label);
            hero.setY(y);
            hero.setTranslationX(0f);
            hero.animate().alpha(1f).setDuration(260).start();
            setAmbient(color);
            ambient.animate().alpha(1f).setDuration(600).start();
            heroShown = true;
        } else if (changed) {
            if (advancedEffects) hero.animate().cancel();
            hero.animate().alpha(0f).translationX(-12 * density).setDuration(120).withEndAction(() -> {
                fillHero(position, label);
                hero.setY(y);
                hero.setTranslationX(12 * density);
                hero.animate().alpha(1f).translationX(0f).setDuration(200).start();
            }).start();
            if (advancedEffects) {
                transitionAmbient(color);
            } else if (color != ambientColor) {
                ambient.animate().alpha(0.35f).setDuration(200).withEndAction(() -> {
                    setAmbient(color);
                    ambient.animate().alpha(1f).setDuration(500).start();
                }).start();
            }
        } else {
            hero.setY(y);
        }
    }

    /** The shelf's text for this dock app: its name and, on the cinematic shelf, "Last opened" and the dots. */
    private void fillHero(int position, String label) {
        heroName.setText(label);
        updateHeroWatchNext(position);
        if (hero.getVisibility() != View.VISIBLE) return;

        int tone = androidx.core.graphics.ColorUtils.blendARGB(0xFF171E2B, adapter.ambientColorAt(position), 0.22f);
        ((GradientDrawable) hero.getBackground()).setColors(new int[]{tone, tone});
        heroFade.setColors(new int[]{tone, tone & 0x66FFFFFF, tone & 0x00FFFFFF});
        if (!cinematic) return;
        updateHeroMeta(position);
        updateHeroDots(position);
    }

    private void bindCompactPreview(int position) {
        String label = adapter.labelAt(position);
        if (!android.text.TextUtils.equals(label, compactPreview.getText())) compactPreview.setText(label);
        Drawable source = adapter.iconAt(position);
        if (source != compactPreviewIcon) {
            compactPreviewIcon = source;
            Drawable icon = copyArtwork(source);
            if (icon != null) {
                int size = Math.round(24 * density);
                icon.setBounds(0, 0, size, size);
            }
            compactPreview.setCompoundDrawablesRelative(icon, null, null, null);
        }
    }

    private void showCompactPreview(int position) {
        bindCompactPreview(position);
        if (compactPreview.getVisibility() == View.VISIBLE) return;
        compactPreview.setVisibility(View.VISIBLE);
        compactPreview.setAlpha(animations ? 0f : 1f);
        if (animations) compactPreview.animate().alpha(1f).setDuration(140).start();
    }

    private Drawable copyArtwork(Drawable artwork) {
        Drawable.ConstantState state = artwork == null ? null : artwork.getConstantState();
        return state == null ? null : state.newDrawable(getResources());
    }

    // ---- cinematic shelf -------------------------------------------------------------------------

    /** The parts that never change: a larger name, the meta line and the dots, the artwork and the scrim. */
    private void setUpCinematicShelf() {
        heroName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 68f);
        heroName.setLetterSpacing(-0.025f);
        heroMeta.setVisibility(View.INVISIBLE);   // keeps its height, so the name does not jump when it fills in
        heroDots.setVisibility(View.VISIBLE);
        heroArt.setVisibility(View.VISIBLE);
        // One stretched bitmap: apply its alpha while drawing instead of through an offscreen buffer.
        heroArt.forceHasOverlappingRendering(false);
        View scrim = findViewById(R.id.heroScrim);
        scrim.setBackground(scrimDrawable());
        scrim.setVisibility(View.VISIBLE);
    }

    /**
     * Darkens the side the shelf's text is on and the lower part of the screen, so the name, the dock and
     * the grid stay readable over the artwork. One small bitmap stretched over the screen, like the glow.
     */
    private Drawable scrimDrawable() {
        int w = 480, h = 270;
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        boolean rtl = getResources().getBoolean(R.bool.rtl_menu_bar);
        Paint paint = new Paint();
        paint.setShader(new LinearGradient(rtl ? w : 0, 0, rtl ? 0 : w, 0,
                new int[]{0xD1060406, 0x59060406, 0x00060406}, new float[]{0f, 0.42f, 0.7f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, paint);
        paint.setShader(new LinearGradient(0, 0, 0, h,
                new int[]{0x00060406, 0x00060406, 0xDB060406, 0xFF060406}, new float[]{0f, 0.28f, 0.58f, 0.76f},
                Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, paint);
        BitmapDrawable scrim = new BitmapDrawable(getResources(), bmp);
        scrim.setGravity(Gravity.FILL);
        return scrim;
    }

    /** Swaps the backdrop to this app's artwork: fade out, swap, fade in, the way the shelf's name changes. */
    private void showHeroArt(int position) {
        String key = adapter.keyAt(position);
        if (key == null) return;
        heroArt.animate().cancel();
        if (key.equals(heroArtKey)) {
            fadeHeroArt(420);
            return;
        }
        Bitmap art = heroArtCache.get(key);
        if (art == null) {
            art = HeroArt.from(adapter.artworkAt(position));
            if (art != null) heroArtCache.put(key, art);
        }
        heroArtKey = key;
        final Bitmap next = art;
        if (!animations || reducedMotion || heroArt.getAlpha() == 0f) {
            heroArt.setImageBitmap(next);
            fadeHeroArt(600);
            return;
        }
        heroArt.animate().alpha(0f).setDuration(140).withEndAction(() -> {
            heroArt.setImageBitmap(next);
            heroArt.animate().alpha(HERO_ART_ALPHA).setDuration(420).start();
        }).start();
    }

    private void fadeHeroArt(int ms) {
        if (!animations) heroArt.setAlpha(HERO_ART_ALPHA);
        else heroArt.animate().alpha(HERO_ART_ALPHA).setDuration(reducedMotion ? Math.min(ms, 160) : ms).start();
    }

    /** "Last opened yesterday, 9:40 PM", the time in white; nothing (but the same height) when it was never seen. */
    private void updateHeroMeta(int position) {
        long when = LastOpened.get(this, adapter.packageAt(position));
        if (when <= 0) {
            heroMeta.setVisibility(View.INVISIBLE);
            return;
        }
        String rel = LastOpened.describe(this, when);
        String text = getString(R.string.last_opened, rel);
        SpannableString line = new SpannableString(text);
        int at = text.indexOf(rel);
        if (at >= 0) line.setSpan(new ForegroundColorSpan(0xFFFFFFFF), at, at + rel.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        heroMeta.setText(line);
        heroMeta.setVisibility(View.VISIBLE);
    }

    /** One dot per dock app, the focused one drawn long and white. Hebrew docks start on the right, so do the dots. */
    private void updateHeroDots(int position) {
        int count = Math.min(adapter.dockFilled(), COLUMNS);
        heroDots.setVisibility(count > 1 ? View.VISIBLE : View.INVISIBLE);
        if (heroDots.getChildCount() != count) {
            heroDots.removeAllViews();
            for (int i = 0; i < count; i++) {
                View dot = new View(this);
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(3 * density);
                dot.setBackground(bg);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams((int) (6 * density), (int) (6 * density));
                if (i > 0) lp.leftMargin = (int) (6 * density);
                heroDots.addView(dot, lp);
            }
        }
        for (int i = 0; i < count; i++) {
            View dot = heroDots.getChildAt(rtlAppGrid ? count - 1 - i : i);
            boolean on = i == position;
            ((GradientDrawable) dot.getBackground()).setColor(on ? 0xFFFFFFFF : 0x4DFFFFFF);
            ViewGroup.LayoutParams lp = dot.getLayoutParams();
            int w = (int) ((on ? 20 : 6) * density);
            if (lp.width != w) {
                lp.width = w;
                dot.setLayoutParams(lp);
            }
        }
    }

    /**
     * The glow used to be a full-screen radial GradientDrawable. On Android 10 that drawable is
     * drawn on the CPU, so fading it for half a second redrew 1920×1080 every frame and the
     * highlight looked like it was running at a few frames per second. A small bitmap stretched
     * over the screen is one texture. It is painted once in white and tinted with the app's colour,
     * so changing apps neither repaints it on the CPU (about 11 ms) nor uploads it again.
     */
    private void setAmbient(int color) {
        if (ambient.getVisibility() != View.VISIBLE) return;
        if (color == ambientColor && ambient.getBackground() != null) return;
        ambientColor = color;
        BitmapDrawable glow = (BitmapDrawable) ambient.getBackground();
        if (glow == null) {
            int w = 480;
            int h = 270;
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bmp);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            if (cinematic) {
                // Higher and stronger, from the corner away from the shelf's text: the app's colour floods
                // the top of the screen over its artwork, and the scrim keeps the text side dark.
                boolean rtl = getResources().getBoolean(R.bool.rtl_menu_bar);
                paint.setShader(new RadialGradient(
                        w * (rtl ? 0.20f : 0.80f), h * 0.06f, w * 0.78f,
                        new int[]{0xA6FFFFFF, 0x47FFFFFF, 0x00FFFFFF},
                        new float[]{0f, 0.5f, 1f},
                        Shader.TileMode.CLAMP));
            } else {
                paint.setShader(new RadialGradient(
                        w * 0.32f, h * 0.42f, w * 0.62f,
                        new int[]{0x5CFFFFFF, 0x26FFFFFF, 0x00FFFFFF},
                        new float[]{0f, 0.45f, 1f},
                        Shader.TileMode.CLAMP));
            }
            canvas.drawRect(0, 0, w, h, paint);
            glow = new BitmapDrawable(getResources(), bmp);
            glow.setGravity(Gravity.FILL);
            ambient.setBackground(glow);
        }
        // The default tint mode, SRC_IN, keeps the mask's alpha and takes the colour from the tint.
        glow.setTint(0xFF000000 | color);
    }

    private void transitionAmbient(int color) {
        if (ambient.getVisibility() != View.VISIBLE) return;
        // A rapid focus change continues from the colour actually displayed on screen.
        stopAmbientAnimation();
        ambient.animate().cancel();
        if (color == ambientColor) {
            ambient.animate().alpha(1f).setDuration(180).start();
            return;
        }
        ambient.animate().alpha(1f).setDuration(180).start();
        ambientAnimator = ValueAnimator.ofObject(new ArgbEvaluator(), ambientColor, color);
        ambientAnimator.setDuration(360);
        ambientAnimator.addUpdateListener(animation -> setAmbient((int) animation.getAnimatedValue()));
        ambientAnimator.start();
    }

    private void stopAmbientAnimation() {
        if (ambientAnimator != null) {
            ambientAnimator.cancel();
            ambientAnimator = null;
        }
    }

    /**
     * dock_row false: the glow behind the grid takes the focused tile's colour; the big name above the dock does not
     * show (every tile has its name underneath).
     */
    private void showGlowOnly(int position) {
        if (ambient.getVisibility() != View.VISIBLE) return;
        int color = adapter.ambientColorAt(position);
        stopAmbientAnimation();
        hero.animate().cancel();
        ambient.animate().cancel();
        hero.setAlpha(0f);
        heroArt.animate().cancel();
        heroArt.setAlpha(0f);
        heroShown = false;
        if (!animations || reducedMotion) {
            setAmbient(color);
            ambient.setAlpha(1f);
            return;
        }
        if (color == ambientColor && ambient.getBackground() != null) {
            ambient.animate().alpha(1f).setDuration(300).start();
            return;
        }
        // The same dip-and-swap as the dock's top shelf.
        ambient.animate().alpha(0.35f).setDuration(ambient.getAlpha() > 0.35f ? 200 : 0).withEndAction(() -> {
            setAmbient(color);
            ambient.animate().alpha(1f).setDuration(500).start();
        }).start();
    }

    private void hideHero() {
        featuredUpdatePending = false;
        requestShelfPreview(null);
        setFeaturedBackdrop(false);
        if (!heroShown) return;
        stopAmbientAnimation();
        heroShown = false;
        fadeShelfLayer(hero, reducedMotion ? 100 : 160);
        fadeShelfLayer(ambient, reducedMotion ? 140 : 300);
        fadeShelfLayer(heroArt, reducedMotion ? 140 : 300);
    }

    private void fadeShelfLayer(View layer, int duration) {
        if (layer.getVisibility() != View.VISIBLE) return;
        layer.animate().cancel();
        if (animations) layer.animate().alpha(0f).setDuration(duration).start();
        else layer.setAlpha(0f);
    }



    // ---- optional system stats (config.xml show_stats) --------------------------------------------

    /** Background reader. Started only while Home is resumed and show_stats is on. */
    private HandlerThread statsThread;
    /** The current run's handler; a run whose handler is no longer this one stops (volatile: read off-thread). */
    private volatile Handler statsBg;

    private void startStats() {
        if (statsThread != null) return;
        stats.setVisibility(View.VISIBLE);
        cpuTotalPrev = -1;
        idlePrev = -1;
        procStatDead = false;
        statsThread = new HandlerThread("stats");
        statsThread.start();
        // Each start gets its own handler, held by its task: stopStats on the main thread can clear the field
        // at any moment without the reader tripping over it.
        Handler bg = new Handler(statsThread.getLooper());
        statsBg = bg;
        bg.post(new Runnable() {
            @Override
            public void run() {
                if (statsBg != bg) return;
                String line = readStatsLine();
                handler.post(() -> {
                    if (showStats && stats != null && statsBg == bg) stats.setText(line);
                });
                if (statsBg == bg) bg.postDelayed(this, STATS_MS);
            }
        });
    }

    private void stopStats() {
        if (statsThread == null) return;
        statsBg.removeCallbacksAndMessages(null);
        statsThread.quit();
        statsThread = null;
        statsBg = null;
        stats.setVisibility(View.GONE);
    }

    /** One quiet line, e.g. "CPU 8%  ·  Memory 430 MB free  ·  Storage 3.1 GB free". Runs off the main thread. */
    private static void appendStat(StringBuilder line, String part) {
        if (line.length() > 0) line.append("  ·  ");
        line.append(part);
    }

    private String readStatsLine() {
        int cpu = cpuPercent();
        if (cpu < 0) {
            try {
                Thread.sleep(200);             // second sample, so the first line already has a CPU figure
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "";
            }
            cpu = cpuPercent();
        }
        // Android 8 and later hide /proc/stat from apps on many TVs: then the line leaves CPU out rather than
        // showing a dash that never fills in.
        StringBuilder line = new StringBuilder();
        if (cpu >= 0) line.append(getString(R.string.stats_cpu, cpu));
        long mem = memAvailableMb();
        if (mem >= 0) appendStat(line, getString(R.string.stats_memory, mem));
        String free = formatGb(Environment.getDataDirectory().getFreeSpace());
        if (!free.isEmpty()) appendStat(line, getString(R.string.stats_storage, free));
        return line.toString();
    }

    // -1: need another sample. -2: this source cannot be read (Android 9 hides /proc/stat from apps).
    private static final int CPU_UNREADABLE = -2;
    private long cpuTotalPrev = -1, cpuIdlePrev = -1;
    private boolean procStatDead;
    private long idlePrev = -1, wallPrev = -1;

    private int cpuPercent() {
        if (!procStatDead) {
            int fromStat = cpuFromProcStat();
            if (fromStat != CPU_UNREADABLE) return fromStat;
            procStatDead = true;
            idlePrev = -1;
        }
        return cpuFromIdle();
    }

    private int cpuFromProcStat() {
        String s = readFirstLine("/proc/stat");
        if (s == null || !s.startsWith("cpu")) return CPU_UNREADABLE;
        String[] t = s.trim().split("\\s+");
        if (t.length < 5) return CPU_UNREADABLE;
        try {
            long user = Long.parseLong(t[1]), nice = Long.parseLong(t[2]), sys = Long.parseLong(t[3]);
            long idle = Long.parseLong(t[4]);
            long iowait = t.length > 5 ? Long.parseLong(t[5]) : 0;
            long irq = t.length > 6 ? Long.parseLong(t[6]) : 0;
            long soft = t.length > 7 ? Long.parseLong(t[7]) : 0;
            long total = user + nice + sys + idle + iowait + irq + soft;
            long idleAll = idle + iowait;
            if (cpuTotalPrev < 0) {
                cpuTotalPrev = total;
                cpuIdlePrev = idleAll;
                return -1;
            }
            long dt = total - cpuTotalPrev, di = idleAll - cpuIdlePrev;
            cpuTotalPrev = total;
            cpuIdlePrev = idleAll;
            if (dt <= 0) return -1;
            int busy = (int) Math.round((dt - di) * 100.0 / dt);
            return Math.max(0, Math.min(100, busy));
        } catch (NumberFormatException e) {
            return CPU_UNREADABLE;
        }
    }

    /** Busy percent from cpuidle time (microseconds) across the cores. -1 until the second sample. */
    private int cpuFromIdle() {
        long idle = 0;
        int cores = 0;
        for (int i = 0; i < 8; i++) {
            boolean any = false;
            for (int state = 0; state < 8; state++) {
                String t = readFirstLine("/sys/devices/system/cpu/cpu" + i
                        + "/cpuidle/state" + state + "/time");
                if (t == null) break;
                try {
                    idle += Long.parseLong(t.trim());
                    any = true;
                } catch (NumberFormatException e) {
                    break;
                }
            }
            if (!any) break;
            cores++;
        }
        if (cores == 0) return -1;
        long wall = SystemClock.elapsedRealtime() * 1000L;
        if (idlePrev < 0) {
            idlePrev = idle;
            wallPrev = wall;
            return -1;
        }
        long di = idle - idlePrev;
        long dw = (wall - wallPrev) * cores;
        idlePrev = idle;
        wallPrev = wall;
        if (dw <= 0) return -1;
        int busy = (int) Math.round((dw - di) * 100.0 / dw);
        return Math.max(0, Math.min(100, busy));
    }

    private long memAvailableMb() {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/meminfo"))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("MemAvailable:")) {
                    String[] t = line.split("\\s+");
                    return t.length >= 2 ? Long.parseLong(t[1]) / 1024 : -1;
                }
            }
        } catch (IOException | NumberFormatException ignored) {
        }
        return -1;
    }

    private static String readFirstLine(String path) {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(path))) {
            return r.readLine();
        } catch (IOException e) {
            return null;
        }
    }

    private static String formatGb(long bytes) {
        if (bytes <= 0) return "";
        double gb = bytes / (1024.0 * 1024 * 1024);
        return gb >= 10 ? String.format(Locale.US, "%.0f GB", gb)
                : String.format(Locale.US, "%.1f GB", gb);
    }

    // ---- navigation ------------------------------------------------------------------------------

    @Override
    public boolean onTileVerticalKey(int position, int keyCode) {
        if (pendingFocusScroll != null && pendingFocusDirection != keyCode) cancelPendingFocusScroll();
        pendingFocusDirection = keyCode;
        int count = adapter.appCount();
        int target;
        // Horizontal: swallow the key at a row's ends so focus never wraps to the next row or
        // escapes up into the top bar. Mid-row moves fall through to the default focus search.
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            boolean forward = rtlAppGrid ? keyCode == KeyEvent.KEYCODE_DPAD_LEFT : keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
            if (forward && libraryEnabled && position == count - 1 && adapter.isFooterAt(count)) {
                focusLibrary();
                return true;
            }
            // In the dock, the last app is the row's end: the empty slots after it take no focus.
            int rowCount = position < COLUMNS ? Math.min(count, adapter.dockFilled()) : count;
            return GridNavigation.atHorizontalEdge(position, rowCount, COLUMNS,
                    rtlAppGrid, keyCode == KeyEvent.KEYCODE_DPAD_LEFT);
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            if (position < COLUMNS) return false;          // dock row: let focus move to the top bar
            target = position - COLUMNS;
        } else {
            int lastRowStart = ((count - 1) / COLUMNS) * COLUMNS;
            if (position >= lastRowStart) {
                if (adapter.isFooterAt(count)) focusFooter(true);
                return true;
            }
            target = Math.min(position + COLUMNS, count - 1);
        }
        focusTile(target);
        // The default focus search clicks for Left/Right; Up/Down are handled here, so click for them too.
        grid.playSoundEffect(keyCode == KeyEvent.KEYCODE_DPAD_UP
                ? SoundEffectConstants.NAVIGATION_UP : SoundEffectConstants.NAVIGATION_DOWN);
        return true;
    }

    @Override public void onLibraryFocused() {
        libraryFocusPending = false;

        hideHero();
        compactPreview.setVisibility(View.INVISIBLE);
    }

    @Override public void onLibraryUp() {
        if (adapter.appCount() == 0) { btnWifi.requestFocus(); return; }
        int lastRow = ((adapter.appCount() - 1) / COLUMNS) * COLUMNS;
        focusTile(Math.min(lastRow + lastFocused % COLUMNS, adapter.appCount() - 1));
    }

    @Override public void onWatchNextRequested(WatchNext.Entry entry) {
        open(entry.intent);
    }

    private void focusLibrary() {
        focusFooter(false);
    }

    private View footerTarget(RecyclerView.ViewHolder holder, boolean preferWatchNext, Object key) {
        LinearLayout row = holder.itemView.findViewById(R.id.watchNextRow);
        if ((preferWatchNext || !libraryEnabled) && row.getChildCount() > 0) {
            View saved = key != null ? row.findViewWithTag(key) : null;
            return saved != null ? saved : row.getChildAt(0);
        }
        return holder.itemView.findViewById(R.id.btnLibrary);
    }

    private void focusFooter(boolean preferWatchNext) {
        focusFooter(preferWatchNext, null);
    }

    private void focusFooter(boolean preferWatchNext, Object key) {
        int position = adapter.appCount();
        if (key == null && pendingFocusScroll != null && pendingFocusPosition == position
                && pendingWatchNextFocus == preferWatchNext) return;
        cancelPendingFocusScroll();
        if (!adapter.isFooterAt(position)) return;
        RecyclerView.ViewHolder holder = grid.findViewHolderForAdapterPosition(position);
        if (holder != null) {
            View button = footerTarget(holder, preferWatchNext, key);
            Rect visible = new Rect();
            if (button.getGlobalVisibleRect(visible) && visible.height() >= button.getHeight()) {
                if (button.requestFocus()) libraryFocusPending = false;
                return;
            }
        }
        if (!animations) {
            grid.scrollToPosition(position);
            grid.post(() -> {
                if (appLibrary != null || !hasWindowFocus()) return;
                RecyclerView.ViewHolder footer = grid.findViewHolderForAdapterPosition(adapter.appCount());
                if (footer != null && adapter.isFooterAt(adapter.appCount())
                        && footerTarget(footer, preferWatchNext, key).requestFocus()) libraryFocusPending = false;
            });
            return;
        }
        pendingFocusPosition = position;
        pendingWatchNextFocus = preferWatchNext;
        pendingFocusScroll = new RecyclerView.OnScrollListener() {
            @Override public void onScrollStateChanged(@NonNull RecyclerView rv, int state) {
                if (state != RecyclerView.SCROLL_STATE_IDLE) return;
                rv.removeOnScrollListener(this);
                if (pendingFocusScroll != this) return;
                pendingFocusScroll = null;
                RecyclerView.ViewHolder footer = rv.findViewHolderForAdapterPosition(position);
                if (footer != null && footerTarget(footer, preferWatchNext, key).requestFocus())
                    libraryFocusPending = false;
            }
        };
        grid.addOnScrollListener(pendingFocusScroll);
        grid.smoothScrollToPosition(position);
    }

    private void cancelPendingFocusScroll() {
        if (pendingFocusScroll != null) {
            grid.removeOnScrollListener(pendingFocusScroll);
            pendingFocusScroll = null;
            grid.stopScroll();
        }
    }

    private void focusTile(int position) {
        libraryFocusPending = false;
        if (adapter.appCount() == 0) {
            cancelPendingFocusScroll();
            if (adapter.isFooterAt(0)) focusLibrary();
            else btnWifi.requestFocus();
            return;
        }
        final int pos = Math.max(0, Math.min(position, adapter.appCount() - 1));
        if (pendingFocusScroll != null && pendingFocusPosition == pos) return;
        cancelPendingFocusScroll();
        RecyclerView.ViewHolder vh = grid.findViewHolderForAdapterPosition(pos);
        if (vh != null) {
            View card = vh.itemView.findViewById(R.id.card);
            // An already focused tile does not dispatch another focus-change event.
            if (card.isFocused()) onTileFocused(pos, card);
            else if (reordering && card.isInTouchMode()) card.requestFocusFromTouch();
            else card.requestFocus();
            return;
        }
        // Not laid out yet: scroll there, then focus once the scroll settles.
        if (!animations) {
            grid.scrollToPosition(pos);
            grid.post(() -> {
                RecyclerView.ViewHolder h = grid.findViewHolderForAdapterPosition(pos);
                if (h != null) h.itemView.findViewById(R.id.card).requestFocus();
            });
            return;
        }
        pendingFocusPosition = pos;
        pendingFocusScroll = new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView rv, int newState) {
                if (newState != RecyclerView.SCROLL_STATE_IDLE) return;
                rv.removeOnScrollListener(this);
                if (pendingFocusScroll != this) return;
                pendingFocusScroll = null;
                RecyclerView.ViewHolder h = rv.findViewHolderForAdapterPosition(pos);
                View target = h != null ? h.itemView.findViewById(R.id.card) : rv.getChildAt(0);
                if (target != null) target.requestFocus();
            }
        };
        grid.addOnScrollListener(pendingFocusScroll);
        grid.smoothScrollToPosition(pos);
    }

    // ---- top bar ---------------------------------------------------------------------------------

    private void updateGreeting() {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        int res;
        if (hour < 5) res = R.string.good_night;
        else if (hour < 12) res = R.string.good_morning;
        else if (hour < 17) res = R.string.good_afternoon;
        else if (hour < 22) res = R.string.good_evening;
        else res = R.string.good_night;
        String festiveGreeting = festive ? festival.greetingText() : "";
        if (!festiveGreeting.isEmpty()) {
            greeting.setText(festiveGreeting);
            greeting.setTextColor(liftTowardsWhite(festival.accentColor(), 0.25f));
        } else {
            greeting.setText(greetingName.isEmpty() ? getString(res)
                    : getString(R.string.greeting_with_name, getString(res), greetingName));
            greeting.setTextColor(greetingColor);
        }
        if (shamsi) shamsiDate.setText(Shamsi.today());
    }

    // ---- race-weekend panel (a theme's race_calendar) -----------------------------------------------

    private static final int RACE_RED = 0xFFFF3B2F;

    /**
     * Shows or hides the race-weekend panel for this minute. Text only, set once a minute with the clock:
     * nothing animates, so the panel costs the GPU nothing between ticks.
     */
    private void updateRace() {
        if (raceCalendar.isEmpty()) return;
        RaceWeekend.State s = RaceWeekend.at(raceCalendar, java.time.Instant.now());
        if (s == null) {
            racePanel.setVisibility(View.GONE);
            return;
        }
        RaceWeekend.Race race = s.race;
        raceKicker.setText(race.place.isEmpty()
                ? getString(R.string.race_kicker_no_place, race.round, race.shortName())
                : getString(R.string.race_kicker, race.round, race.shortName(), race.place));

        if (s.live != null) {
            SpannableString live = new SpannableString("\u25CF  " + getString(R.string.race_live, s.live.title()));
            live.setSpan(new android.text.style.ForegroundColorSpan(RACE_RED), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            raceHeadline.setText(live);
        } else if (s.next != null) {
            String in = RaceWeekend.countdown(s.untilNext);
            raceHeadline.setText(s.next.isRace() ? getString(R.string.race_lights_out, in)
                    : getString(R.string.race_next, s.next.title(), in));
        } else {
            raceHeadline.setText(R.string.race_finished);
        }

        // FP1 FRI 11:00 PM   FP2 SAT 2:30 AM ...: done sessions fade, the live one is red, the next one bright.
        java.time.format.DateTimeFormatter when = java.time.format.DateTimeFormatter.ofPattern(
                android.text.format.DateFormat.is24HourFormat(this) ? "EEE HH:mm" : "EEE h:mm a", Locale.getDefault())
                .withZone(java.time.ZoneId.systemDefault());
        android.text.SpannableStringBuilder row = new android.text.SpannableStringBuilder();
        for (int i = 0; i < race.sessions.size(); i++) {
            RaceWeekend.Session session = race.sessions.get(i);
            if (i > 0) row.append("     ");
            int start = row.length();
            row.append(session.shortName()).append("  ").append(when.format(session.start).toUpperCase(Locale.getDefault()));
            int color;
            switch (s.statuses.get(i)) {
                case DONE: color = 0x47FFFFFF; break;
                case LIVE: color = RACE_RED; break;
                case NEXT: color = 0xFFFFFFFF; break;
                default: color = 0x99FFFFFF;
            }
            row.setSpan(new android.text.style.ForegroundColorSpan(color), start, row.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        raceSessions.setText(row);
        racePanel.setVisibility(View.VISIBLE);
    }

    private Boolean vpnAvailable;
    private boolean statusLoading;
    private boolean statusDirty;
    private int statusGeneration;
    private final Runnable refreshStatus = this::refreshStatus;

    private void requestStatusRefresh() {
        handler.removeCallbacks(refreshStatus);
        handler.postDelayed(refreshStatus, 60);
    }

    private void refreshStatus() {
        if (!started || isDestroyed()) return;
        if (statusLoading) {
            statusDirty = true;
            return;
        }
        statusLoading = true;
        Boolean knownVpn = vpnAvailable;
        int generation = statusGeneration;
        catalogExecutor.execute(() -> {
            boolean vpnTarget = knownVpn != null ? knownVpn : vpnLaunchIntent() != null;
            NetworkStatus status = readNetworkStatus();
            boolean inputsAvailable = hasInputs();
            handler.post(() -> {
                statusLoading = false;
                if (!started || isDestroyed()) return;
                if (statusDirty || generation != statusGeneration) {
                    statusDirty = false;
                    requestStatusRefresh();
                    return;
                }
                vpnAvailable = vpnTarget;
                renderWifiLabel(status, vpnTarget);
                btnInputs.setVisibility(inputsAvailable && headerPills ? View.VISIBLE : View.GONE);
            });
        });
    }

    private static final class NetworkStatus {
        final String text;
        final boolean vpn, online, steady;
        final int icon, flame;

        NetworkStatus(String text, boolean vpn, boolean online, boolean steady, int icon, int flame) {
            this.text = text;
            this.vpn = vpn;
            this.online = online;
            this.steady = steady;
            this.icon = icon;
            this.flame = flame;
        }
    }

    private NetworkStatus readNetworkStatus() {
        String text = getString(R.string.wifi);
        boolean vpn = false, online = false;
        int icon = R.drawable.ic_wifi;
        // The diya's flame: 0 is out (offline), 1 to 4 follow the Wi-Fi signal, Ethernet burns steady at 4.
        int flame = 0;
        boolean steady = false;
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            boolean wifi = false, ethernet = false;
            // All networks, not just the active one: with a VPN up the active network is the VPN itself.
            for (Network net : cm != null ? cm.getAllNetworks() : new Network[0]) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(net);
                if (caps == null) continue;
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    vpn = true;
                    continue;
                }
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue;
                online = true;
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) ethernet = true;
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) wifi = true;
            }
            if (!online) {
                text = getString(R.string.offline);
                vpn = false;
            } else if (ethernet) {
                text = getString(R.string.ethernet);
                icon = R.drawable.ic_ethernet;
                flame = 4;
                steady = true;
            } else if (wifi) {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                WifiInfo info = wm != null ? wm.getConnectionInfo() : null;
                String ssid = info != null ? info.getSSID() : null;
                flame = info != null ? Math.max(1, Math.min(4, WifiManager.calculateSignalLevel(info.getRssi(), 5))) : 3;
                if (ssid != null) {
                    ssid = ssid.replace("\"", "").trim();
                    if (!ssid.isEmpty() && !ssid.contains("unknown") && !ssid.equals("0x")) text = ssid;
                }
            }
        } catch (Exception ignored) {
        }
        return new NetworkStatus(text, vpn, online, steady, icon, flame);
    }

    private void renderWifiLabel(NetworkStatus status, boolean vpnTarget) {
        String text = status.text;
        boolean vpn = status.vpn;
        if (vpnTarget) {
            text = getString(vpn ? R.string.vpn : R.string.vpn_off);
            btnWifi.setText(getString(vpn ? R.string.vpn : R.string.vpn_off_short));
            btnWifi.setContentDescription(text);
            btnWifi.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_lock, 0, 0, 0);
            return;
        }
        btnWifi.setContentDescription(null);

        if (vpn) {
            // Network name, then the green lock-and-VPN (or red "VPN off") capsule drawn in place of the word.
            String badge = getString(vpn ? R.string.vpn : R.string.vpn_off);
            VpnBadge span = new VpnBadge(vpn ? getDrawable(R.drawable.ic_lock) : null, density);
            // The pill has a maximum width and ellipsizes at the end, which would cut the badge off after
            // a long network name, so shorten the name to whatever room the badge leaves. The total paddings
            // include the Wi-Fi icon.
            TextPaint paint = btnWifi.getPaint();
            float room = btnWifi.getMaxWidth() - btnWifi.getTotalPaddingStart() - btnWifi.getTotalPaddingEnd()
                    - span.getSize(paint, badge, 0, badge.length(), null) - paint.measureText(" ") - 2 * density;
            String name = TextUtils.ellipsize(text, paint, Math.max(0, room), TextUtils.TruncateAt.END).toString();
            // A long badge ("VPN отключён") can leave room for a stub like "MT…", which says nothing and, after
            // rounding, can push the badge itself out of the pill. Show the badge alone then.
            // The space stays even then: a line holding only the span gets no font metrics and collapses.
            text = name.length() < text.length() && name.length() < 5 ? "" : name;
            SpannableString label = new SpannableString(text + " " + badge);
            label.setSpan(span, text.length() + 1, label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            btnWifi.setText(label);
        } else {
            btnWifi.setText(text);
        }
        if (festive && diya != null) {
            diya.setSteady(status.steady);
            diya.setFlame(status.online && status.flame == 0 ? 3 : status.flame);
        } else {
            btnWifi.setCompoundDrawablesRelativeWithIntrinsicBounds(status.icon, 0, 0, 0);
        }
    }

    // ---- festive skin ------------------------------------------------------------------------------

    /**
     * Swaps the pill icons for the festival's: a bell for Inputs that swings when focused, a diya for the
     * network whose flame follows the connection, and a marigold for Settings that turns when focused.
     */
    private void applyFestiveSkin(TextView inputs, TextView settings) {
        bell = new BellDrawable(density);
        marigold = new MarigoldDrawable(density);
        diya = new DiyaDrawable(density);
        bell.setReducedMotion(reducedMotion);
        marigold.setReducedMotion(reducedMotion);
        diya.setReducedMotion(reducedMotion);
        setFestiveIcon(inputs, bell);
        setFestiveIcon(btnWifi, diya);
        setFestiveIcon(settings, marigold);
        addFocusAction(inputs, bell::ring);
        addFocusAction(settings, marigold::turn);
    }

    private static void setFestiveIcon(TextView pill, Drawable icon) {
        // The pills tint their icons to follow focus; the festive ones keep their own colours.
        pill.setCompoundDrawableTintList(null);
        pill.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null);
    }

    /** Runs {@code action} when the view gains focus, keeping any focus listener it already had. */
    private static void addFocusAction(View view, Runnable action) {
        View.OnFocusChangeListener previous = view.getOnFocusChangeListener();
        view.setOnFocusChangeListener((v, focused) -> {
            if (previous != null) previous.onFocusChange(v, focused);
            if (focused) action.run();
        });
    }

    private void playPetalShower() {
        if (isFinishing() || isDestroyed()) return;
        PetalShowerView shower = new PetalShowerView(this);
        root.addView(shower, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        shower.play(60, 2200, () -> root.removeView(shower));
    }

    private static int liftTowardsWhite(int argb, float amount) {
        int r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
        r += (int) ((255 - r) * amount);
        g += (int) ((255 - g) * amount);
        b += (int) ((255 - b) * amount);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** The network pill opens the VPN app when one is configured and installed, otherwise Wi-Fi settings. */
    private Intent vpnLaunchIntent() {
        if (vpnApp.isEmpty()) return null;
        Intent intent = getPackageManager().getLeanbackLaunchIntentForPackage(vpnApp);
        return intent != null ? intent : getPackageManager().getLaunchIntentForPackage(vpnApp);
    }

    private void openNetworkPill() {
        Intent i = vpnLaunchIntent();
        open(i != null ? i : systemIntent(Settings.ACTION_WIFI_SETTINGS));
    }


    /**
     * China-market MIUI TV firmware answers no standard Settings intents at all; open Xiaomi's own
     * settings app (com.xiaomi.mitv.settings) there, so the Settings and Wi-Fi pills keep working.
     * On firmware with a standard settings handler the behaviour is unchanged.
     */
    private Intent systemIntent(String standardAction) {
        Intent i = new Intent(standardAction);
        if (i.resolveActivity(getPackageManager()) != null) return i;
        i = new Intent().setComponent(new ComponentName(
                "com.xiaomi.mitv.settings", "com.xiaomi.mitv.settings.entry.MainActivity"));
        if (i.resolveActivity(getPackageManager()) != null) return i;
        return new Intent(standardAction);   // nothing found: let open() show the can't-open toast
    }

    /** Hides the Inputs pill when it would have nothing to list: streaming boxes have no HDMI-in, AV or tuner. */
    private boolean hasInputs() {
        boolean any = liveTvIntent() != null || !sourcePanelService.isEmpty();
        TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
        if (!any && tim != null) {
            for (TvInputInfo info : tim.getTvInputList()) {
                // Inputs hidden in Settings > Inputs are left out of the menu, so they don't count here either.
                if (info.isPassthroughInput() && !info.isHidden(this)) {
                    any = true;
                    break;
                }
            }
        }
        return any;
    }

    /** The Live TV app's launch intent: its leanback entry point, or the configured action if it has none. */
    private Intent liveTvIntent() {
        if (liveTvPkg.isEmpty()) return null;
        Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(liveTvPkg);
        if (i != null || liveTvAction.isEmpty()) return i;
        Intent byAction = new Intent(liveTvAction).setPackage(liveTvPkg);
        return getPackageManager().resolveActivity(byAction, 0) != null ? byAction : null;
    }

    /** The TV's own source-selection panel, for TVs that have no TvInputManager (TCL Android TV 9): a
     *  service, or an activity on sets whose panel is a dialog (BYINTEK U4's QuickSourceActivity). */
    private void openSourcePanel() {
        Intent i = new Intent(sourcePanelAction);
        ComponentName c = ComponentName.unflattenFromString(sourcePanelService);
        if (c != null) i.setComponent(c);
        try {
            if (getPackageManager().resolveActivity(i, 0) != null) {
                startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            }
            startService(i);
        } catch (Exception e) {
            Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show();
        }
    }

    private void open(Intent i) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show();
        }
    }

    /** Switches to a passthrough input (HDMI, AV). The standard way is ACTION_VIEW on its channel URI,
     *  which the Live TV app handles; where nothing takes that, the configured `input_action` is sent
     *  with the same URI instead (XGIMI's HDMI player only answers com.xgimi.action.hdmiPlayer). */
    private void openInput(String inputId) {
        Uri uri = TvContract.buildChannelUriForPassthroughInput(inputId);
        Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, "vnd.android.cursor.item/channel")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(view);
            return;
        } catch (ActivityNotFoundException e) {
            if (inputAction.isEmpty()) {
                Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show();
                return;
            }
        }
        open(new Intent(inputAction).setDataAndType(uri, "vnd.android.cursor.item/channel"));
    }

    /** Dropdown menu under the Inputs pill: HDMI ports (with connection state), AV and Live TV. */
    private void showInputs() {
        // A configured source panel and no Live TV row to offer next to it: the panel is the whole menu.
        // The BYINTEK U4 needs this, as its TvInputManager lists three HDMI ports and an AV input it doesn't have.
        if (!sourcePanelService.isEmpty() && liveTvIntent() == null) {
            openSourcePanel();
            return;
        }
        View anchor = findViewById(R.id.btnInputs);
        View panel = getLayoutInflater().inflate(R.layout.popup_inputs, root, false);
        LinearLayout rows = panel.findViewById(R.id.rows);

        // Compact: as wide as the Inputs pill (a touch wider so "HDMI 1" fits), hanging right below it.
        int width = Math.max(anchor.getWidth(), (int) (150 * density));
        final PopupWindow popup = glassPopup(panel, width);

        TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
        boolean sawNonHdmi = false;
        String tunerId = null;
        boolean tunerIsHw = false;
        boolean tunerIsAnalog = false;
        if (tim != null) {
            List<TvInputInfo> inputs = new ArrayList<>(tim.getTvInputList());
            // HDMI ports first in port order, then AV and the rest.
            Collections.sort(inputs, (a, b) -> {
                boolean ha = a.getType() == TvInputInfo.TYPE_HDMI, hb = b.getType() == TvInputInfo.TYPE_HDMI;
                if (ha != hb) return ha ? -1 : 1;
                return String.valueOf(a.loadLabel(this)).compareToIgnoreCase(String.valueOf(b.loadLabel(this)));
            });
            // An HDMI-CEC device (a media player or soundbar) gets an input of its own whose parent is the
            // port it sits on, so the port and the device would each get a row (Vestel MT7332: "HDMI 1"
            // and "HDMI Media Player"). The device takes its port's row instead, and a bare port is listed
            // only when nothing on it speaks CEC.
            Set<String> inputIds = new HashSet<>();
            for (TvInputInfo info : inputs) inputIds.add(info.getId());
            Map<String, List<TvInputInfo>> cecDevices = new HashMap<>();
            for (TvInputInfo info : inputs) {
                String parent = info.getParentId();
                if (parent == null || !inputIds.contains(parent)) continue;
                if (!info.isPassthroughInput() || info.isHidden(this)) continue;
                List<TvInputInfo> onPort = cecDevices.get(parent);
                if (onPort == null) cecDevices.put(parent, onPort = new ArrayList<>());
                onPort.add(info);
            }
            // Some TVs (Sony) report every HDMI port as connected whether or not anything is plugged in,
            // so drop the HDMI status then. A TV with every port really in use loses it too.
            int hdmiPorts = 0, hdmiConnected = 0;
            for (TvInputInfo info : inputs) {
                if (!info.isPassthroughInput() || info.getType() != TvInputInfo.TYPE_HDMI) continue;
                if (info.getParentId() != null && inputIds.contains(info.getParentId())) continue;
                hdmiPorts++;
                if (tim.getInputState(info.getId()) == TvInputManager.INPUT_STATE_CONNECTED) hdmiConnected++;
            }
            boolean hdmiStateBogus = hdmiPorts > 1 && hdmiConnected == hdmiPorts;
            for (TvInputInfo info : inputs) {
                if (info.getType() == TvInputInfo.TYPE_TUNER
                        && (info.getServiceInfo().applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0) {
                    // Prefer a hardware tuner: the framework names those ".../HW<n>". System apps such as
                    // AirPlay also register software inputs of type TUNER and may sort first (seen on TCL G05).
                    // Among tuners of the same kind, skip an analog input when another is present.
                    // MediaTek names them AnalogInputService and TunerInputService; alphabetical order
                    // would pick the analog one, and Live TV then opens a dead ATV source.
                    boolean hw = info.getId().matches(".*/HW\\d+$");
                    boolean analog = info.getId().toLowerCase(Locale.ROOT).contains("analog");
                    boolean better = tunerId == null
                            || (hw && !tunerIsHw)
                            || (hw == tunerIsHw && tunerIsAnalog && !analog)
                            || (hw == tunerIsHw && analog == tunerIsAnalog
                                    && info.getId().compareTo(tunerId) < 0);
                    if (better) {
                        tunerId = info.getId();
                        tunerIsHw = hw;
                        tunerIsAnalog = analog;
                    }
                }
                // Inputs hidden in the TV's Settings > Inputs stay out of the menu too.
                if (!info.isPassthroughInput() || info.isHidden(this)) continue;
                // A CEC device's row is added with its port, below.
                if (info.getParentId() != null && inputIds.contains(info.getParentId())) continue;
                CharSequence l = info.loadLabel(this);
                String label = l == null ? info.getId() : l.toString();
                boolean hdmi = info.getType() == TvInputInfo.TYPE_HDMI;
                if (hdmi && !label.toUpperCase(Locale.ROOT).contains("HDMI")) label = "HDMI " + label;
                CharSequence custom = info.loadCustomLabel(this);
                boolean named = custom != null && custom.length() > 0 && !custom.toString().equals(label);
                if (!hdmi && rows.getChildCount() > 0 && !sawNonHdmi) addSeparator(rows);
                if (!hdmi) sawNonHdmi = true;
                List<TvInputInfo> devices = cecDevices.get(info.getId());
                if (devices != null) {
                    // "Media Player · HDMI 1": the device's own name (or the one given to it or to its port in
                    // Settings > Inputs), then the port. Opening the device's input also makes it the CEC
                    // active source, which wakes it.
                    for (TvInputInfo device : devices) {
                        CharSequence name = device.loadCustomLabel(this);
                        if (name == null || name.length() == 0) name = named ? custom : device.loadLabel(this);
                        String deviceLabel = name == null || name.length() == 0 ? label : name + " \u00B7 " + label;
                        final String deviceId = device.getId();
                        int state = hdmiStateBogus ? -1 : tim.getInputState(deviceId);
                        addInputRow(rows, popup, R.drawable.ic_input, deviceLabel, state, () -> openInput(deviceId));
                    }
                    continue;
                }
                // The name given in Settings > Inputs (e.g. "MacBook Pro") goes first, the port after it.
                if (named) label = custom + " \u00B7 " + label;
                final String id = info.getId();
                int state = hdmi && hdmiStateBogus ? -1 : tim.getInputState(id);
                addInputRow(rows, popup, hdmi ? R.drawable.ic_input : R.drawable.ic_av, label, state,
                        () -> openInput(id));
            }
        }
        // Nothing to list where there is no TvInputManager: the TV's own source panel switches inputs.
        if (rows.getChildCount() == 0 && !sourcePanelService.isEmpty()) {
            addInputRow(rows, popup, R.drawable.ic_input, getString(R.string.inputs), -1, this::openSourcePanel);
        }
        Intent liveTv = liveTvIntent();
        if (liveTv != null && tunerId != null) {
            // Tune that input only when the Live TV package itself handles the URI.
            // The unrestricted input player also resolves it (that is how HDMI opens), but on the
            // AIWA AI PONT SA that player stays black, and the Live TV package does not handle the
            // URI at all, which used to toast "Not available on this TV". Keep the leanback activity
            // then: it is the same path as the Live TV tile. Do not drop the package restriction.
            Intent tuned = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(TvContract.buildChannelUriForPassthroughInput(tunerId),
                            "vnd.android.cursor.item/channel")
                    .setPackage(liveTvPkg);
            if (tuned.resolveActivity(getPackageManager()) != null) liveTv = tuned;
        }
        if (liveTv != null) {
            if (rows.getChildCount() > 0) addSeparator(rows);
            final Intent liveTvIntent = liveTv;
            addInputRow(rows, popup, R.drawable.ic_livetv, getString(R.string.live_tv), -1, () -> open(liveTvIntent));
        }
        if (rows.getChildCount() == 0) {
            Toast.makeText(this, R.string.no_inputs, Toast.LENGTH_SHORT).show();
            return;
        }

        // Fit the widest row: TVs that report a status on every port (Sony) would otherwise squeeze the names out.
        panel.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        popup.setWidth(Math.max(width, Math.min(panel.getMeasuredWidth(), (int) (360 * density))));

        int alignment = getResources().getBoolean(R.bool.rtl_menu_bar) ? Gravity.END : Gravity.START;
        dropIn(popup, panel, anchor, alignment);
        rows.getChildAt(0).requestFocus();
    }

    private PopupWindow glassPopup(View panel, int width) {
        final PopupWindow popup = new PopupWindow(panel, width, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));   // needed for Back to dismiss
        popup.setOutsideTouchable(true);
        popup.setAnimationStyle(0);
        popup.setElevation(0f);
        popup.setOnDismissListener(() -> {
            if (openPopup == popup) openPopup = null;
            if (popup.getContentView().findViewById(R.id.rows) == moduleCardRows) moduleCardRows = null;
        });
        openPopup = popup;
        return popup;
    }

    /** Drop in: fade and unfold from the top edge, hanging under the anchor pill. */
    private void dropIn(PopupWindow popup, View panel, View anchor, int gravity) {
        panel.setAlpha(0f);
        panel.setPivotY(0f);
        panel.setScaleY(0.92f);
        panel.setTranslationY(-8 * density);
        popup.showAsDropDown(anchor, 0, (int) (10 * density), gravity);
        panel.animate().alpha(1f).scaleY(1f).translationY(0f).setDuration(220)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f)).start();
    }

    private void addSeparator(LinearLayout rows) {
        View line = new View(this);
        line.setBackgroundColor(0x1FFFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) density);
        int m = (int) (6 * density), h = (int) (12 * density);
        lp.setMargins(h, m, h, m);
        rows.addView(line, lp);
    }

    private void addInputRow(LinearLayout rows, PopupWindow popup, int iconRes, String title, int state, Runnable action) {
        View row = getLayoutInflater().inflate(R.layout.item_input, rows, false);
        ((ImageView) row.findViewById(R.id.icon)).setImageResource(iconRes);
        ((TextView) row.findViewById(R.id.title)).setText(title);
        TextView status = row.findViewById(R.id.status);
        View dot = row.findViewById(R.id.dot);
        // This TV reports "standby" for every port whether or not something is plugged in, so only
        // definite states are shown.
        if (state == TvInputManager.INPUT_STATE_CONNECTED) {
            status.setText(R.string.connected);
            dot.setVisibility(View.VISIBLE);
        } else if (state == TvInputManager.INPUT_STATE_DISCONNECTED) {
            status.setText(R.string.not_connected);
            dot.setVisibility(View.GONE);
        } else {
            status.setVisibility(View.GONE);
            dot.setVisibility(View.GONE);
        }
        row.setOnClickListener(v -> {
            popup.dismiss();
            action.run();
        });
        rows.addView(row);
    }

    @Override
    public boolean onTileLongPressed(int position, View card) {
        if (reordering) return true;
        String key = adapter.keyAt(position);
        String packageName = adapter.packageAt(position);
        if (key == null || packageName == null) return false;

        View panel = getLayoutInflater().inflate(R.layout.popup_inputs, root, false);
        LinearLayout rows = panel.findViewById(R.id.rows);
        PopupWindow popup = glassPopup(panel, Math.round(224 * density));
        WatchNext.Entry next = watchNextFor(packageName);
        if (position < COLUMNS && key.equals(featuredKey) && featuredEntry != null && featuredEntry != next) {
            WatchNext.Entry preview = featuredEntry;
            addSettingsMenuRow(rows, popup, R.string.open_shelf_preview, () -> open(preview.intent));
        } else if (next != null) {
            addSettingsMenuRow(rows, popup, R.string.watch_next, () -> open(next.intent));
        }
        if (position < adapter.movableCount()) {
            if (adapter.movableKeys().size() > 1) {
                addSettingsMenuRow(rows, popup, R.string.reorder_tile, () -> {
                    if (!beginReorder()) return;
                    int current = adapter.positionOf(key);
                    if (current < 0) {
                        endReorder(false, false);
                        return;
                    }
                    editReturnKey = key;
                    pickUp(current);
                    refocusAfterLayout(current);
                });
            }
            if (dockRow && position < COLUMNS && adapter.movableCount() > COLUMNS) {
                addSettingsMenuRow(rows, popup, R.string.unpin_tile, () -> moveOutOfFavorites(key));
            } else if (dockRow && position >= COLUMNS) {
                addSettingsMenuRow(rows, popup, R.string.pin_tile, () -> startDockEdit(key));
            }
        }
        addSettingsMenuRow(rows, popup, R.string.library_app_info,
                () -> open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))));
        panel.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        int width = Math.max(popup.getWidth(), panel.getMeasuredWidth());
        popup.setWidth(width);
        int[] location = new int[2];
        card.getLocationInWindow(location);
        int inset = Math.round(20 * density);
        int gap = Math.round(10 * density);
        int right = location[0] + card.getWidth() + gap;
        int left = location[0] - width - gap;
        int x = right + width + inset <= root.getWidth() ? right : Math.max(inset, left);
        int y = Math.max(inset, Math.min(location[1], root.getHeight() - panel.getMeasuredHeight() - inset));
        popup.showAtLocation(root, Gravity.TOP | Gravity.LEFT, x, y);
        rows.getChildAt(0).requestFocus();
        return true;
    }

    // ---- launcher settings and module cards -------------------------------------------------------

    /** A single entrance for launcher settings, TV settings, and Home actions. */
    private void showSettingsMenu() {
        View anchor = findViewById(R.id.btnSettings);
        View panel = getLayoutInflater().inflate(R.layout.popup_inputs, root, false);
        LinearLayout rows = panel.findViewById(R.id.rows);
        PopupWindow popup = glassPopup(panel, (int) (200 * density));
        addSettingsMenuRow(rows, popup, R.string.launcher_settings, () -> startActivityForResult(
                new Intent(this, LauncherSettingsActivity.class), LAUNCHER_SETTINGS_REQUEST));
        addSettingsMenuRow(rows, popup, R.string.tv_settings, () -> open(systemIntent(Settings.ACTION_SETTINGS)));
        if (moduleCards) addSettingsMenuRow(rows, popup, R.string.module_cards, this::showModuleCards);
        if (adapter.movableKeys().size() > 1) {
            if (dockRow && adapter.dockFilled() > 0) {
                addSettingsMenuRow(rows, popup, R.string.edit_favorites, this::startDockEdit);
            }
            addSettingsMenuRow(rows, popup, R.string.reorder, this::toggleReorder);
        }
        addSettingsMenuRow(rows, popup, R.string.watch_next, this::openWatchNext);
        Intent store = getPackageManager().getLeanbackLaunchIntentForPackage("com.android.vending");
        if (store != null) addSettingsMenuRow(rows, popup, R.string.google_play, () -> open(store));
        panel.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        popup.setWidth(Math.max((int) (200 * density), panel.getMeasuredWidth()));
        // Hebrew puts Settings at the left of the header: grow the menu inward from it.
        dropIn(popup, panel, anchor, getResources().getBoolean(R.bool.rtl_menu_bar)
                ? Gravity.START : Gravity.END);
        rows.getChildAt(0).requestFocus();
    }

    private void openWatchNext() {
        if (checkSelfPermission(WatchNext.PERMISSION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{WatchNext.PERMISSION}, WATCH_NEXT_PERMISSION_REQUEST);
            return;
        }
        loadWatchNext(true);
    }

    private void loadWatchNext(boolean showList) {
        handler.removeCallbacks(refreshWatchNext);
        showWatchNextWhenReady |= showList;
        if (loadingWatchNext) return;
        loadingWatchNext = true;
        cancelCoverJobs();
        int generation = ++watchNextGeneration;
        catalogExecutor.execute(() -> {
            List<WatchNext.Entry> entries = WatchNext.read(getContentResolver());
            entries.removeIf(entry -> hiddenApps.contains(entry.owner));
            for (int i = 0; i < Math.min(6, entries.size()); i++) {
                entries.get(i).cover = WatchNext.cachedCover(entries.get(i));
            }
            handler.post(() -> publishWatchNext(generation, entries));
        });
    }

    private void publishWatchNext(int generation, List<WatchNext.Entry> entries) {
        if (isFinishing() || isDestroyed() || generation != watchNextGeneration) return;
        loadingWatchNext = false;
        boolean show = showWatchNextWhenReady;
        showWatchNextWhenReady = false;
        watchNextEntries = entries;
        adapter.setWatchNext(entries);
        if (heroShown && lastFocused < COLUMNS) updateHeroWatchNext(lastFocused);
        if (show && hasWindowFocus() && openPopup == null) showWatchNext(entries);

        for (int i = 0; i < Math.min(6, entries.size()); i++) {
            WatchNext.Entry entry = entries.get(i);
            if (entry.cover != null) continue;
            final int index = i;
            boolean needsIcon = entry.fallbackIcon == null;
            coverJobs.add(artworkExecutor.submit(() -> {
                Bitmap cover = WatchNext.loadCover(getContentResolver(), entry);
                Drawable icon = cover == null && needsIcon && !Thread.currentThread().isInterrupted()
                        ? adapter.readWatchNextIcon(entry.owner) : null;
                if (cover == null && icon == null) return;
                handler.post(() -> {
                    if (generation != watchNextGeneration || isDestroyed()) return;
                    entry.cover = cover;
                    entry.fallbackIcon = icon;
                    adapter.updateWatchNextCover(index, entry);
                    if (heroShown && lastFocused < COLUMNS && entry == watchNextFor(adapter.packageAt(lastFocused))) {
                        updateHeroWatchNext(lastFocused);
                    }
                });
            }));
        }
    }

    private void cancelCoverJobs() {
        for (Future<?> job : coverJobs) job.cancel(true);
        coverJobs.clear();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        WatchNext.trimCovers(level);
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) shelfPreviews.evictAll();
        if (adapter != null) adapter.trimArtwork(level);
    }

    private WatchNext.Entry watchNextFor(String owner) {
        for (WatchNext.Entry entry : watchNextEntries) {
            if (entry.owner.equals(owner)) return entry;
        }
        return null;
    }

    private WatchNext.Entry shelfPreviewFor(String owner) {
        if (owner == null) return null;
        java.util.Optional<WatchNext.Entry> result = shelfPreviews.get(owner);
        return result == null ? null : result.orElse(null);
    }

    private void requestShelfPreview(String owner) {
        desiredPreviewOwner = owner;
        // A temporary focus change must not interrupt a download already in flight.
        // Only the most recent owner may start another one when this request completes.
        if (previewJob != null) return;
        if (owner != null && owner.equals(pendingPreviewOwner)) return;
        pendingPreviewOwner = null;
        handler.removeCallbacks(loadShelfPreview);
        if (owner == null || !resumed || shelfPreviews.get(owner) != null
                || checkSelfPermission(WatchNext.PERMISSION) != android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        pendingPreviewOwner = owner;
        handler.postDelayed(loadShelfPreview, 550);
    }

    private void loadShelfPreview() {
        String owner = pendingPreviewOwner;
        if (owner == null || !resumed) return;
        int generation = previewGeneration;
        android.os.CancellationSignal cancellation = new android.os.CancellationSignal();
        previewCancellation = cancellation;
        WatchNext.Entry next = watchNextFor(owner);
        boolean loadHistoryCover = next != null && watchNextEntries.indexOf(next) >= 6;
        previewJob = artworkExecutor.submit(() -> {
            Bitmap cover = loadHistoryCover ? WatchNext.loadCover(getContentResolver(), next) : null;
            try {
                WatchNext.Entry entry = cover != null ? next : WatchNext.readPreview(
                        getContentResolver(), owner, cancellation, () -> owner.equals(desiredPreviewOwner));
                handler.post(() -> showShelfPreview(generation, owner, entry, cover, true));
            } catch (java.util.concurrent.CancellationException unfocused) {
                handler.post(() -> showShelfPreview(generation, owner, null, null, false));
            }
        });
    }

    private void showShelfPreview(int generation, String owner, WatchNext.Entry entry, Bitmap cover, boolean completed) {
        if (generation != previewGeneration || isDestroyed()) return;
        if (entry != null && cover != null) entry.cover = cover;
        if (completed) {
            shelfPreviews.put(owner, java.util.Optional.ofNullable(cover == null ? entry : null));
        }
        pendingPreviewOwner = null;
        previewJob = null;
        previewCancellation = null;
        if (heroShown && owner.equals(desiredPreviewOwner)
                && lastFocused < COLUMNS && owner.equals(adapter.packageAt(lastFocused))) {
            updateHeroWatchNext(lastFocused);
        }
        requestShelfPreview(desiredPreviewOwner);
    }

    private void cancelShelfPreview() {
        desiredPreviewOwner = null;
        if (pendingPreviewOwner == null) return;
        shelfPreviews.remove(pendingPreviewOwner);
        pendingPreviewOwner = null;
        previewGeneration++;
        handler.removeCallbacks(loadShelfPreview);
        if (previewCancellation != null) previewCancellation.cancel();
        previewCancellation = null;
        if (previewJob != null) previewJob.cancel(true);
        previewJob = null;
    }

    private void setFeaturedBackdrop(boolean featured) {
        int visibility = featured ? View.VISIBLE : View.INVISIBLE;
        if (featuredBackdrop.getVisibility() == visibility) return;
        featuredBackdrop.setVisibility(visibility);
        if (dockDecoration != null) {
            dockDecoration.setFeatured(featured);
            grid.invalidate();
        }
    }

    private void updateHeroWatchNext(int position) {
        String owner = adapter.packageAt(position);
        WatchNext.Entry entry = watchNextFor(owner);
        boolean featured = dockTitleEnabled && !cinematic;
        featuredUpdatePending = featured && grid.getScrollState() != RecyclerView.SCROLL_STATE_IDLE;
        if (featuredUpdatePending) return;
        setFeaturedBackdrop(featured);
        if (featured) {
            boolean fromChannel = false;
            if (entry == null || entry.cover == null) {
                requestShelfPreview(owner);
                WatchNext.Entry preview = shelfPreviewFor(owner);
                fromChannel = preview != null;
                entry = preview;
            } else {
                requestShelfPreview(null);
            }
            String key = adapter.keyAt(position);
            Bitmap cover = entry == null ? null : entry.cover;
            if (key != null && key.equals(featuredKey) && entry == featuredEntry && cover == featuredCover) return;
            featuredKey = key;
            featuredEntry = entry;
            boolean hasCover = cover != null;
            int color = androidx.core.graphics.ColorUtils.blendARGB(
                    0xFF151D2B, adapter.ambientColorAt(position), 0.26f);
            if (color != featuredColor) {
                featuredBackdrop.setBackgroundColor(color);
                featuredColor = color;
            }
            if (cover != featuredCover) {
                featuredCover = cover;
                featuredImage.setImageBitmap(cover);
            }
            int imageVisibility = hasCover ? View.VISIBLE : View.INVISIBLE;
            if (featuredImage.getVisibility() != imageVisibility) featuredImage.setVisibility(imageVisibility);
            String title = entry == null ? adapter.labelAt(position) : entry.title;
            java.util.regex.Matcher details = EPISODE_DETAILS.matcher(title);
            boolean hasDetails = details.find();
            featuredTitle.setText(hasDetails ? title.substring(0, details.start()) : title);
            featuredDetails.setVisibility(fromChannel || hasDetails || entry != null && !hasCover
                    ? View.VISIBLE : View.GONE);
            if (fromChannel) featuredDetails.setText(getString(R.string.shelf_from_channel, adapter.labelAt(position)));
            else if (hasDetails) featuredDetails.setText(title.substring(details.end()));
            else if (entry != null && !hasCover) featuredDetails.setText(adapter.labelAt(position));
            Drawable icon = hasCover ? null : copyArtwork(adapter.iconAt(position));
            if (icon != null) {
                int size = Math.round((entry == null ? 28 : 20) * density);
                icon.setBounds(0, 0, size, size);
            }
            featuredTitle.setCompoundDrawablePadding(Math.round(12 * density));
            featuredDetails.setCompoundDrawablePadding(Math.round(8 * density));
            featuredTitle.setCompoundDrawablesRelative(entry == null ? icon : null, null, null, null);
            featuredDetails.setCompoundDrawablesRelative(entry == null ? null : icon, null, null, null);
            hero.setVisibility(View.INVISIBLE);
        } else {
            featuredImage.setImageDrawable(null);
            featuredCover = null;
            featuredKey = null;
            heroLogo.setImageDrawable(copyArtwork(adapter.artworkAt(position)));
            hero.setVisibility(dockTitleEnabled ? View.VISIBLE : View.GONE);
        }
        heroWatchNext.setVisibility(entry == null ? View.GONE : View.VISIBLE);
        if (entry != null) heroWatchNext.setText(getString(R.string.watch_next_title, entry.title));
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == WATCH_NEXT_PERMISSION_REQUEST && results.length > 0) {
            if (results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                root.post(this::openWatchNext);
            } else {
                Toast.makeText(this, R.string.watch_next_permission, Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void showWatchNext(List<WatchNext.Entry> entries) {
        if (entries.isEmpty()) {
            Toast.makeText(this, R.string.watch_next_empty, Toast.LENGTH_LONG).show();
            return;
        }
        View panel = getLayoutInflater().inflate(R.layout.popup_inputs, root, false);
        LinearLayout rows = panel.findViewById(R.id.rows);
        PopupWindow popup = glassPopup(panel, Math.round(410 * density));
        for (int i = 0; i < Math.min(6, entries.size()); i++) {
            WatchNext.Entry entry = entries.get(i);
            addSettingsMenuRow(rows, popup, entry.title, () -> open(entry.intent));
        }
        View anchor = findViewById(R.id.btnSettings);
        dropIn(popup, panel, anchor, Gravity.END);
        rows.getChildAt(0).requestFocus();
    }

    private void addSettingsMenuRow(LinearLayout rows, PopupWindow popup, int title, Runnable action) {
        addSettingsMenuRow(rows, popup, getString(title), action);
    }

    private void addSettingsMenuRow(LinearLayout rows, PopupWindow popup, CharSequence title, Runnable action) {
        View row = getLayoutInflater().inflate(R.layout.item_input, rows, false);
        row.setFocusableInTouchMode(true);
        row.setDefaultFocusHighlightEnabled(false);
        row.findViewById(R.id.icon).setVisibility(View.GONE);
        row.findViewById(R.id.dot).setVisibility(View.GONE);
        row.findViewById(R.id.status).setVisibility(View.GONE);
        ((TextView) row.findViewById(R.id.title)).setText(title);
        row.setOnClickListener(v -> {
            popup.dismiss();
            action.run();
        });
        // The OK-up after opening the menu must not activate its first row.
        final boolean[] pressed = {false};
        row.setOnKeyListener((v, code, event) -> {
            if (code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) pressed[0] = true;
                return true;
            }
            boolean activate = pressed[0];
            pressed[0] = false;
            if (activate) {
                popup.dismiss();
                action.run();
            }
            return true;
        });
        rows.addView(row);
    }

    /**
     * Asks about the next card that has no decision for its current signing key. One prompt at a
     * time, only over a laid out grid with window focus (not under a popup or another app), and
     * the next one follows as soon as this one is answered. Nothing is shown until the owner says Show.
     */
    private void showCardPrompt() {
        if (!moduleCards || !tilesReady || catalogDirty || catalogLoading
                || promptsPaused || cardPrompt != null || !hasWindowFocus() || isFinishing()
                || reordering) return;
        if (cards.isEmpty() || !CardFeature.working()) return;
        CardFeature.run(() -> {
            showCardPromptNow();
            return null;
        }, null);
    }

    private void showCardPromptNow() {
        final Cards.Card card = Cards.firstPending(cards);
        if (card == null) return;

        View panel = getLayoutInflater().inflate(R.layout.dialog_card_prompt, root, false);
        ((TextView) panel.findViewById(R.id.title)).setText(getString(R.string.card_prompt_title, card.appLabel));
        ((TextView) panel.findViewById(R.id.body)).setText(card.state == Cards.State.RESIGNED
                ? getString(R.string.card_prompt_resigned, card.appLabel)
                : card.state == Cards.State.RELABELLED
                ? getString(R.string.card_prompt_relabelled, card.appLabel)
                : getString(R.string.card_prompt_body, card.appLabel));
        TextView names = panel.findViewById(R.id.names);
        if (Cards.fold(card.label).equals(Cards.fold(card.appLabel))) names.setVisibility(View.GONE);
        else names.setText(getString(R.string.card_prompt_names, card.label, card.appLabel));
        ((TextView) panel.findViewById(R.id.identity)).setText(
                getString(R.string.card_prompt_identity, card.pkg, Cards.shortDigest(card.digest)));
        TextView keep = panel.findViewById(R.id.btnKeep);
        TextView show = panel.findViewById(R.id.btnShow);

        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(panel);
        dialog.setCanceledOnTouchOutside(false);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout((int) (440 * density), ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setDimAmount(0.6f);
        }
        // One decision per prompt: the buttons and Back (cancel) all end here.
        final boolean[] decided = {false};
        View.OnClickListener choose = v -> {
            if (decided[0]) return;
            decided[0] = true;
            cardPrompt = null;
            decideCard(card, v.getId() == R.id.btnShow);
            dialog.dismiss();
            restoreFocus();
        };
        keep.setOnClickListener(choose);
        show.setOnClickListener(choose);
        dialog.setOnCancelListener(d -> choose.onClick(keep));
        dialog.setOnDismissListener(d -> {
            if (cardPrompt == dialog) cardPrompt = null;
        });
        // Left and Right move between the two buttons; Up and Down stay put; the ends don't wrap.
        View.OnKeyListener keys = (v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) return true;
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) return v.getId() == R.id.btnKeep;
            return keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && v.getId() == R.id.btnShow;
        };
        keep.setOnKeyListener(keys);
        show.setOnKeyListener(keys);
        cardPrompt = dialog;
        dialog.show();
        keep.requestFocus();
    }

    /** Writes the owner's decision and rebuilds the tiles; focus is left where it is. */
    private void decideCard(Cards.Card card, boolean show) {
        boolean saved = CardFeature.run(() -> Cards.decide(Cards.storeFile(this), card, show), false);
        if (!saved) {
            Toast.makeText(this, R.string.card_not_saved, Toast.LENGTH_SHORT).show();
            promptsPaused = true;
        }
        invalidateCatalog(card.pkg);
    }

    /** Dropdown under the Settings pill (hold OK): every discovered card, its package and key; OK toggles Shown and Hidden. */
    private void showModuleCards() {
        if (cards.isEmpty() || !CardFeature.working()) {
            Toast.makeText(this, R.string.no_module_cards, Toast.LENGTH_SHORT).show();
            return;
        }
        CardFeature.run(() -> {
            showModuleCardsNow();
            return null;
        }, null);
    }

    private void showModuleCardsNow() {
        View anchor = findViewById(R.id.btnSettings);
        View panel = getLayoutInflater().inflate(R.layout.popup_cards, root, false);
        LinearLayout rows = panel.findViewById(R.id.rows);
        moduleCardRows = rows;
        final PopupWindow popup = glassPopup(panel, (int) (400 * density));
        List<Cards.Card> listed = new ArrayList<>(cards);
        Collections.sort(listed, Cards::byLabel);
        for (Cards.Card card : listed) {
            View row = getLayoutInflater().inflate(R.layout.item_card_row, rows, false);
            row.setTag(card.pkg);
            ((TextView) row.findViewById(R.id.title)).setText(card.label);
            TextView app = row.findViewById(R.id.app);
            if (Cards.fold(card.label).equals(Cards.fold(card.appLabel))) app.setVisibility(View.GONE);
            else app.setText(getString(R.string.card_app_name, card.appLabel));
            ((TextView) row.findViewById(R.id.pkg)).setText(card.pkg);
            ((TextView) row.findViewById(R.id.digest)).setText(Cards.longDigest(card.digest));
            final String pkg = card.pkg;
            row.setOnClickListener(v -> CardFeature.run(() -> {
                // The list stays open; the decision is for the card as it is now, not as it was listed.
                if (catalogLoading) return null;
                Cards.Card now = cardFor(pkg);
                if (now == null) return null;
                decideCard(now, now.state != Cards.State.SHOWN);
                return null;
            }, null));
            rows.addView(row);
        }
        updateCardStates(rows);
        // Scroll inside the panel instead of running off the bottom of a 720p screen.
        panel.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        int[] at = new int[2];
        anchor.getLocationInWindow(at);
        int room = root.getHeight() - (at[1] + anchor.getHeight()) - (int) (34 * density);
        popup.setHeight(Math.min(panel.getMeasuredHeight(), Math.max(room, (int) (120 * density))));
        dropIn(popup, panel, anchor, Gravity.END);
        rows.getChildAt(0).requestFocus();
    }

    private Cards.Card cardFor(String pkg) {
        for (Cards.Card c : cards) if (c.pkg.equals(pkg)) return c;
        return null;
    }

    /** Writes the state of every row in the Module cards list from the current card list. */
    private void updateCardStates(LinearLayout rows) {
        List<Cards.Card> drawn = Cards.shown(cards);
        for (int i = 0; i < rows.getChildCount(); i++) {
            View row = rows.getChildAt(i);
            Cards.Card card = row.getTag() instanceof String ? cardFor((String) row.getTag()) : null;
            ((TextView) row.findViewById(R.id.state)).setText(card != null ? stateText(card, drawn.contains(card)) : "");
        }
    }

    /** The row's state: a card the owner set to Shown but which is beyond the eight drawn says so. */
    private String stateText(Cards.Card card, boolean drawn) {
        switch (card.state) {
            case SHOWN:
                return getString(drawn ? R.string.card_state_shown : R.string.card_state_over_limit);
            case HIDDEN:
                return getString(R.string.card_state_hidden);
            case RESIGNED:
                return getString(R.string.card_state_new_key);
            case RELABELLED:
                return getString(R.string.card_state_new_label);
            default:
                return getString(R.string.card_state_new);
        }
    }
}
