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

import android.app.IUriGrantsManager;
import android.app.UriGrantsManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BlendMode;
import android.graphics.ColorFilter;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Handler;
import android.os.UserHandle;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.View;
import android.widget.RemoteViews;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * The images of another app's views that the system server shows (an autofill service's dataset picker, fill dialog
 * and save dialog, and the service's icon), made in the protected VM on an image thread while the views already show.
 * Nothing waits for the VM on the thread that shows them, on a binder thread or under a lock of the caller.
 *
 * <p>On the showing thread, {@link #prepareInPlace} replaces every URI and data image of the views by a placeholder
 * and keeps the original for the image thread, and {@link #context} gives the context to apply the views with: the
 * placeholders and every bitmap file of the app that is not made yet load as empty drawables that wait. {@link #start}
 * sends the work to an image thread: the URI and data images (each only if the app may read it) and the app's bitmap
 * files the views name are decoded in the VM there, at most {@link ImageBudget#MAX_IMAGES} images and
 * {@link ImageBudget#MAX_PIXELS} pixels for the whole set. When it ends, the waiting drawables get their pixels on the
 * showing thread and the views redraw.
 *
 * <p>The views show without waiting for this, so {@link ImageBudget#TIME_MS} ends the set's turn on the image thread,
 * not its images: a VM that has to change to another user first, or a slow provider, takes longer than one turn. What
 * was made in a round fills in, what the time or the service left out keeps waiting and is asked for in another round,
 * once the app's quota has the time for it, and when the service answers again or late
 * ({@link VmDecode#addRecoveryListener}). There are at most {@link #MAX_AGAIN} more rounds, and as many again after an
 * outage. What is missing then stays empty, as does at once what the VM refused, what the app may not read and what is
 * over the caps.
 *
 * <p>A finished set keeps what was made as long as somebody holds the set, so that a UI opened again shows it at once.
 * All sets together keep {@link #MAX_KEPT_PIXELS}: past that, the ones shown longest ago let go, and a UI opened again
 * shows their images only while an earlier one still has them.
 *
 * <p>In the system server the app's bitmap files come from its clean copy store first ({@link #setStore}): a file
 * with a maker copy shows at once, without VM work. A file without a copy takes the late path above, and the image
 * made there stays with the presentation. URI and data images always take the late path.
 */
public final class LateImages {
    private static final String TAG = "VmDecode";
    // The package name of the placeholder icons: no app can have it, as it is not a valid package name.
    static final String PACKAGE = "de.diamaneos.late images";
    private static final int ICON_DP = 128;
    private static final int PICTURE_DP = 320;
    // Images of the views made in the VM, and views and drawables made ahead: past these, they stay empty.
    private static final int MAX_ICONS = ImageBudget.MAX_IMAGES;
    private static final int MAX_VIEWS = 64;
    private static final int MAX_RESOURCES = 8;
    // Drawables that wait for their pixels.
    private static final int MAX_WAITING = 256;

    /** Rounds after the first for what was left out, until the service comes back from an outage. */
    static final int MAX_AGAIN = 3;
    // The wait before another round when a call failed or was late: its late answer asks sooner.
    private static final long AGAIN_MS = 2_000;
    // How a round ended, else the wait before the next one: every image is made or stays empty, or some are missing and
    // no turn is left, so only the service's return brings another round.
    private static final long DONE = -1;
    private static final long NO_TURN = -2;
    // The sets with images left out, and their turns.
    private static final RetryTurns<LateImages> sLeftOut = new RetryTurns<>(MAX_AGAIN);
    private static final AtomicBoolean sListening = new AtomicBoolean();
    /** Pixels all finished sets together keep for a UI opened again (16 MB in ARGB): as many as one set may have. */
    static final long MAX_KEPT_PIXELS = ImageBudget.MAX_PIXELS;
    private static final KeptSets<LateImages> sKept = new KeptSets<>(MAX_KEPT_PIXELS);

    private final Context mContext;
    private final String mOwner;
    private final int mUserId;
    private final Handler mShowing;
    private final int mIconPx;
    private final int mPictureWidth;
    private final int mPictureHeight;
    private final AppResourceImages mShownGate;
    private final Resources mPlaceholders = new Placeholders();
    private final Runnable mNextRound = nextRoundOf(new WeakReference<>(this));
    private final Object mLock = new Object();
    private final List<Icon> mOriginals = new ArrayList<>(); // guarded by mLock
    private final List<RemoteViews> mViews = new ArrayList<>(); // copies for the image thread, guarded by mLock
    private final List<Integer> mResources = new ArrayList<>(); // guarded by mLock
    // Weakly: a drawable nobody shows any more (a closed picker's) needs no image. Guarded by mLock.
    private final List<WeakReference<Waiting>> mWaiting = new ArrayList<>();
    private final List<Listener<?>> mFilledListeners = new ArrayList<>(); // guarded by mLock
    private boolean mStarted; // guarded by mLock
    private boolean mRound; // a round is queued, runs or is about to fill in, guarded by mLock
    private boolean mAsked; // the service came back during the round, guarded by mLock
    private boolean mReloading; // an XML drawable loads again, on the showing thread, guarded by mLock
    private boolean mDone; // no round comes any more, guarded by mLock
    private boolean mEnded; // nobody opens a UI with these images any more, guarded by mLock
    // From the start until the last fill, guarded by mLock: the image thread's gate, which holds the files made.
    private NotificationImageGate mGate;
    // The URI and data images made (null: to be asked for, the empty icon: stays empty). After the last fill for a
    // later show, until the set lets go (then null, as the files mShownGate has). Guarded by mLock.
    private Icon[] mMade;
    // The URI and data images made, weakly: once the set let go, a later show takes them while the views of an earlier
    // one still hold them, else the cache. Guarded by mLock.
    private WeakReference<Bitmap>[] mMadeRefs;
    private boolean[] mMadeAdaptive;
    // Package icons made whole before, by package, user, resource and configuration: a later call takes them without
    // any image work.
    private static final android.util.LruCache<String, Drawable.ConstantState> sMadeIcons =
            new android.util.LruCache<>(16);
    private Context mUserContext; // for the cache keys of URI and data images, guarded by mLock
    // The store of clean copies the app's bitmap files are taken from first (the system server's), or null.
    private static volatile CleanCopies sStore;

    /**
     * The store of clean copies every LateImages takes an app's bitmap files from before the late path (the system
     * server's clean icon cache, set once at its start). Null means there is no store.
     */
    public static void setStore(CleanCopies store) {
        sStore = store;
    }

    /**
     * For the views of {@code ownerPackage} (the app every decode is charged to) for {@code userId}, shown with
     * {@code context} (the system server's own), whose drawables are filled in on {@code showing}.
     */
    public LateImages(Context context, String ownerPackage, int userId, Handler showing) {
        mContext = context;
        mOwner = ownerPackage == null ? "" : ownerPackage;
        mUserId = userId;
        mShowing = showing;
        final DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        mIconPx = Math.max(1, (int) (ICON_DP * metrics.density));
        mPictureWidth = Math.max(1, Math.min(metrics.widthPixels, metrics.heightPixels));
        mPictureHeight = Math.max(1, (int) (PICTURE_DP * metrics.density));
        // The same box as the image thread's gate, so what it made is found here. It never asks the VM: this is not
        // an image thread.
        mShownGate = new AppResourceImages(context, mOwner, userId, new ImageBudget(0, 0, 0), mPictureWidth,
                mPictureHeight, false);
        mShownGate.setLate(this);
        final CleanCopies store = sStore;
        if (store != null) {
            // A kept copy shows at once: the shown gate only reads it from disk, it never asks the VM.
            mShownGate.setStore(store);
        }
    }

    /**
     * The drawable {@code resId} of {@code packageName} for {@code userId}, shown at once: vectors and the system
     * image's files load, the package's bitmap files are empty until an image thread has made them in the VM, and then
     * show on {@code showing}. Null only when it cannot be loaded at all.
     */
    public static Drawable packageDrawable(Context context, String packageName, int userId, int resId,
            Handler showing) {
        if (resId == 0 || packageName == null) {
            return null;
        }
        final String apk;
        try {
            // The APK path is in the key: an update of the app gives a new path, so its new icon is not hidden by
            // the old one in the cache.
            apk = context.getPackageManager().getApplicationInfoAsUser(packageName, 0, userId).sourceDir;
        } catch (Exception e) {
            Log.w(TAG, "drawable of " + packageName + " not loaded: " + e);
            return null;
        }
        final String cacheKey = userId + ":" + packageName + ":" + apk + ":" + resId + ":"
                + AppIcons.configKey(context.getResources().getConfiguration());
        final Drawable.ConstantState made = sMadeIcons.get(cacheKey);
        if (made != null) {
            return made.newDrawable();
        }
        try {
            final LateImages late = new LateImages(context, packageName, userId, showing);
            final Context app = context.createPackageContextAsUser(packageName, 0, UserHandle.of(userId));
            final Drawable drawable = VmImageContext.wrap(app, late.mShownGate).getDrawable(resId);
            synchronized (late.mLock) {
                if (late.mWaiting.isEmpty()) {
                    // Nothing waits (a vector, files of the system image, files made before): no image work, and
                    // the next call takes it as it is.
                    final Drawable.ConstantState state = drawable == null ? null : drawable.getConstantState();
                    if (state != null) {
                        sMadeIcons.put(cacheKey, state);
                    }
                    return drawable;
                }
                late.mResources.add(resId);
            }
            late.start();
            return drawable;
        } catch (Exception e) {
            Log.w(TAG, "drawable of " + packageName + " not loaded: " + e);
            return null;
        }
    }

    /**
     * The context to apply the prepared views with: resources whose bitmap files of apps outside the system image
     * load as made here (empty until then), and starts and system services from {@code caller}, as
     * {@link NoImageViews#context}. Throws when it cannot be made.
     */
    public Context context(Context caller) {
        sKept.shown(this);
        return new NoImageViews.Starts(VmImageContext.wrap(caller, mShownGate), caller);
    }

    /**
     * Replaces, in place, every URI and data image of {@code views} (the caller's own copy) by a placeholder that
     * shows the image once it is made, and keeps the views for the image thread. Before {@link #start}. False when
     * the views cannot be checked: then they may not be shown.
     */
    public boolean prepareInPlace(RemoteViews views) {
        if (views == null) {
            return true;
        }
        synchronized (mLock) {
            if (mStarted || mViews.size() >= MAX_VIEWS) {
                // Too late for the image thread, or past the cap: the views show without the app's images, and
                // nothing is copied for them.
                return NoImageViews.stripInPlace(views);
            }
        }
        try {
            if (!RemoteViewsImages.convert(views, mToPlaceholders)) {
                return false;
            }
            final RemoteViews copy = views.clone();
            synchronized (mLock) {
                if (mViews.size() < MAX_VIEWS) {
                    mViews.add(copy);
                }
            }
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "views from another app not shown: " + e);
            return false;
        }
    }

    /** A prepared copy of {@code views} (see {@link #prepareInPlace}), or null when they cannot be checked. */
    public RemoteViews preparedCopy(RemoteViews views) {
        if (views == null) {
            return null;
        }
        try {
            final RemoteViews copy = views.clone();
            return prepareInPlace(copy) ? copy : null;
        } catch (RuntimeException e) {
            Log.w(TAG, "views from another app not shown: " + e);
            return null;
        }
    }

    /**
     * Adds {@code views}, prepared already and changed since (transformations), to what the image thread makes the
     * app's bitmap files ahead for. Before {@link #start}.
     */
    public void addViews(RemoteViews views) {
        if (views == null) {
            return;
        }
        final RemoteViews copy;
        try {
            copy = views.clone();
        } catch (RuntimeException e) {
            return;
        }
        synchronized (mLock) {
            if (!mStarted && mViews.size() < MAX_VIEWS) {
                mViews.add(copy);
            }
        }
    }

    /** Sends the work to an image thread. Once: the views prepared before are the ones it makes the images of. */
    public void start() {
        synchronized (mLock) {
            if (mStarted) {
                return;
            }
            mStarted = true;
            if (mOriginals.isEmpty() && mViews.isEmpty() && mResources.isEmpty()) {
                mDone = true;
                return;
            }
            mMade = new Icon[mOriginals.size()];
        }
        round();
    }

    // Queues a round, unless one is on its way or none is needed any more.
    private void round() {
        synchronized (mLock) {
            if (mDone || mRound) {
                mAsked = true;
                return;
            }
            mWaiting.removeIf(ref -> ref.get() == null);
            if (mEnded && mWaiting.isEmpty()) {
                // Nobody shows these images, and nobody will.
                return;
            }
            mRound = true;
            mAsked = false;
        }
        mShowing.removeCallbacks(mNextRound);
        final ImageThreads.Task task = ImageThreads.execute(mOwner, () -> {
            final long again = make();
            mShowing.post(() -> filled(again));
        }, () -> {
            // Gave way to another app's task: what is not made stays empty.
            mShowing.post(() -> filled(DONE));
        });
        if (task == null) {
            Log.w(TAG, "images of " + mOwner + " not made: too many image tasks waiting");
            mShowing.post(() -> filled(DONE));
        }
    }

    // A wait for the next round does not keep a set nobody shows any more.
    private static Runnable nextRoundOf(WeakReference<LateImages> set) {
        return () -> {
            final LateImages images = set.get();
            if (images != null) {
                images.round();
            }
        };
    }

    // The service answers again, or answered late: the sets with images left out ask again, while they have turns. Not
    // before the app's quota has the time of a round: with none the turn would make nothing.
    private static void serviceAnswers() {
        for (LateImages images : sLeftOut.due(VmDecode.wakes())) {
            synchronized (images.mLock) {
                images.mAsked = true;
            }
            images.mShowing.postDelayed(images.mNextRound, NotificationImageGate.roundWaitMs(images.mOwner));
        }
    }

    // One round on an image thread: the URI and data images in the VM, and the app's bitmap files of the views and
    // drawables ahead, all within one budget, without what earlier rounds made. How it ended: the wait before the next
    // round, DONE or NO_TURN.
    private long make() {
        final Icon[] originals;
        final RemoteViews[] views;
        final int[] resources;
        final Icon[] made;
        NotificationImageGate gate;
        synchronized (mLock) {
            originals = mOriginals.toArray(new Icon[0]);
            views = mViews.toArray(new RemoteViews[0]);
            resources = new int[Math.min(mResources.size(), MAX_RESOURCES)];
            for (int i = 0; i < resources.length; i++) {
                resources[i] = mResources.get(i);
            }
            made = mMade.clone();
            gate = mGate;
        }
        final int unavailable = VmDecode.unavailableCount();
        boolean leftOut = false;
        VmIcons.localCacheWrites(true);
        try {
            if (gate == null) {
                gate = NotificationImageGate.forNotification(mContext, mOwner, mUserId, mIconPx, mPictureWidth,
                        mPictureHeight);
                final CleanCopies store = sStore;
                if (store != null) {
                    // This worker may read the maker copies.
                    gate.resourceImages().setStore(store);
                }
            } else {
                gate.nextRound();
            }
            final ApplicationInfo ai = mContext.getPackageManager().getApplicationInfoAsUser(mOwner, 0, mUserId);
            final Context app = gate.packageContext(
                    mContext.createApplicationContext(ai, Context.CONTEXT_RESTRICTED));
            final IUriGrantsManager grants = UriGrantsManager.getService();
            for (int i = 0; i < originals.length; i++) {
                if (made[i] != null) {
                    continue;
                }
                // The system server could read any URI: only what the app itself may read is opened for it.
                if (!ForeignIcons.uriGranted(originals[i], grants, ai.uid, mOwner, mUserId)) {
                    made[i] = VmIcons.emptyIcon();
                    continue;
                }
                final Icon icon = gate.layoutIcon(originals[i]);
                if (isImage(icon) || !timeOrServiceFailed(gate, unavailable)) {
                    made[i] = icon;
                } else {
                    leftOut = true;
                }
            }
            AppResourceImages.beginTracking();
            for (RemoteViews v : views) {
                gate.prewarmViews(v, app);
            }
            for (int id : resources) {
                gate.prewarmDrawable(app, id);
            }
            // With the time up, files may not even have been looked at.
            leftOut |= (views.length > 0 || resources.length > 0) && timeOrServiceFailed(gate, unavailable)
                    && (AppResourceImages.missed() || gate.budget().expired());
        } catch (Throwable e) {
            leftOut = false;
            Log.w(TAG, "images of " + mOwner + " not made, they stay empty: " + e);
        } finally {
            VmIcons.localCacheWrites(false);
            if (gate != null) {
                gate.finish(false);
            }
            synchronized (mLock) {
                mGate = gate;
                mMade = made;
            }
        }
        if (!leftOut) {
            return DONE;
        }
        sLeftOut.leftOut(this, VmDecode.wakes(), VmDecode.capacityWakes());
        if (sListening.compareAndSet(false, true)) {
            VmDecode.addRecoveryListener(LateImages::serviceAnswers);
        }
        if (!sLeftOut.take(this)) {
            return NO_TURN;
        }
        return Math.max(NotificationImageGate.roundWaitMs(mOwner),
                VmDecode.unavailableCount() != unavailable ? AGAIN_MS : 0);
    }

    // True when what was not made in this round may be made in another: its time is up, or a call on this thread
    // failed for the service since unavailable was read.
    private static boolean timeOrServiceFailed(NotificationImageGate gate, int unavailable) {
        return gate.budget().expired() || VmDecode.unavailableCount() != unavailable;
    }

    // On the showing thread, after a round: the waiting drawables get what was made. After the last one nothing waits
    // any more.
    private void filled(long again) {
        final boolean last;
        final List<Waiting> waiting = new ArrayList<>();
        final AppResourceImages files;
        final Icon[] made;
        final boolean keeps;
        synchronized (mLock) {
            last = again == DONE || (again == NO_TURN && !mAsked && !VmDecode.isDown());
            mDone = last;
            files = mGate == null ? null : mGate.resourceImages();
            made = mMade;
            keeps = last && !mEnded;
            for (WeakReference<Waiting> ref : mWaiting) {
                final Waiting w = ref.get();
                if (w != null) {
                    waiting.add(w);
                }
            }
            mWaiting.clear();
            if (last) {
                mGate = null;
                mViews.clear();
                keepWeakly(made);
                if (!keeps) {
                    mMade = null;
                }
            }
        }
        final List<Waiting> missing = new ArrayList<>();
        for (Waiting w : waiting) {
            try {
                if (!fill(w, made, files)) {
                    missing.add(w);
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "image not filled in, it stays empty: " + e);
            }
        }
        if (keeps) {
            // A later show finds the files here. The URI and data images are in mMade.
            mShownGate.useRound(files);
            for (LateImages old : sKept.keep(this, keptPixels(made, files))) {
                old.letGo();
            }
            final boolean ended;
            synchronized (mLock) {
                ended = mEnded;
            }
            if (ended) {
                // Meanwhile.
                ended();
            }
        }
        final List<Listener<?>> listeners;
        final boolean asked;
        synchronized (mLock) {
            if (!last) {
                for (Waiting w : missing) {
                    mWaiting.add(new WeakReference<>(w));
                }
            }
            mRound = false;
            asked = mAsked;
            listeners = new ArrayList<>(mFilledListeners);
            if (last) {
                mFilledListeners.clear();
            }
        }
        for (Listener<?> l : listeners) {
            Waiters.runSafely(l);
        }
        if (last) {
            sLeftOut.done(this);
        } else if (again != NO_TURN) {
            mShowing.postDelayed(mNextRound, again);
        } else if (asked) {
            mShowing.postDelayed(mNextRound, NotificationImageGate.roundWaitMs(mOwner));
        }
    }

    /** The pixels a set with these images holds: each bitmap once, however many views show it. */
    static long keptPixels(Icon[] made, AppResourceImages files) {
        final Set<Bitmap> bitmaps = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Icon icon : made) {
            if (isImage(icon)) {
                bitmaps.add(icon.getBitmap());
            }
        }
        if (files != null) {
            files.addMade(bitmaps);
        }
        long pixels = 0;
        for (Bitmap bitmap : bitmaps) {
            pixels += VmIcons.pixels(bitmap);
        }
        return pixels;
    }

    // Past the pixels all sets may keep: the images are held by the views that show them only.
    private void letGo() {
        synchronized (mLock) {
            if (!mDone) {
                return;
            }
            mMade = null;
        }
        mShownGate.useRound(null);
    }

    /** Nobody opens a UI with these images any more: what was made is not kept, whoever still holds this. */
    void ended() {
        synchronized (mLock) {
            mEnded = true;
        }
        sKept.remove(this);
        letGo();
    }

    // Under mLock.
    private void keepWeakly(Icon[] made) {
        @SuppressWarnings("unchecked")
        final WeakReference<Bitmap>[] refs = new WeakReference[made.length];
        mMadeAdaptive = new boolean[made.length];
        for (int i = 0; i < made.length; i++) {
            if (isImage(made[i])) {
                refs[i] = new WeakReference<>(made[i].getBitmap());
                mMadeAdaptive[i] = made[i].getType() == Icon.TYPE_ADAPTIVE_BITMAP;
            }
        }
        mMadeRefs = refs;
    }

    // Gives w what was made for it. False when some of it is missing.
    private boolean fill(Waiting w, Icon[] made, AppResourceImages files) {
        if (w.mXmlId != 0) {
            mShownGate.useRound(files);
            reloading(true);
            AppResourceImages.beginTracking();
            try {
                w.fill(w.reloaded());
                return !AppResourceImages.missed();
            } finally {
                reloading(false);
                mShownGate.useRound(null);
            }
        }
        final Drawable image;
        if (w.mKey == null) {
            image = madeIcon(made, w.mIndex);
        } else {
            image = files != null ? files.madeDrawable(w.mRes, w.mKey)
                    : AppResourceImages.cachedDrawable(w.mRes, w.mKey);
        }
        w.fill(image);
        return image != null;
    }

    private void reloading(boolean reloading) {
        synchronized (mLock) {
            mReloading = reloading;
        }
    }

    /**
     * Runs {@code listener} with {@code ui} on the showing thread each time images are filled in (at once, there, when
     * all are already): a UI measured before can measure again. {@code ui} is held weakly and must not be reachable
     * from {@code listener}, as images may take long: a UI that is gone is not told.
     */
    public <T> void whenFilled(T ui, Consumer<T> listener) {
        final Listener<T> told = new Listener<>(ui, listener);
        synchronized (mLock) {
            if (!mDone) {
                mFilledListeners.removeIf(l -> l.mUi.get() == null);
                mFilledListeners.add(told);
                return;
            }
        }
        mShowing.post(() -> Waiters.runSafely(told));
    }

    private static final class Listener<T> implements Runnable {
        final WeakReference<T> mUi;
        private final Consumer<T> mListener;

        Listener(T ui, Consumer<T> listener) {
            mUi = new WeakReference<>(ui);
            mListener = listener;
        }

        @Override
        public void run() {
            final T ui = mUi.get();
            if (ui != null) {
                mListener.accept(ui);
            }
        }
    }

    // Keeps w until its image is made. False when none is made any more, or past the cap. Under mLock.
    private boolean waits(Waiting w) {
        if (mDone) {
            return false;
        }
        if (mWaiting.size() >= MAX_WAITING) {
            mWaiting.removeIf(ref -> ref.get() == null);
            if (mWaiting.size() >= MAX_WAITING) {
                return false;
            }
        }
        mWaiting.add(new WeakReference<>(w));
        return true;
    }

    /**
     * For the gate: an XML drawable of the app that got an empty image file, as a drawable that shows it now and
     * loads it again once the files are made ({@code <bitmap>} and {@code <nine-patch>} elements).
     */
    Drawable waitingXml(Resources res, int id, int density, Drawable shown) {
        synchronized (mLock) {
            if (id == 0 || mReloading) {
                // Loaded again already: the drawable it is loaded for keeps waiting for what is missing.
                return shown;
            }
            final Waiting waiting = new Waiting(this, res, id, density, shown);
            return waits(waiting) ? waiting : shown;
        }
    }

    // A URI or data image of the views made before (a show after the last fill), as a drawable, or null.
    private Drawable cachedIcon(int index) {
        final Drawable made = madeIcon(mMade, index);
        if (made != null) {
            return made;
        }
        final Bitmap kept = mMadeRefs == null || index >= mMadeRefs.length || mMadeRefs[index] == null
                ? null : mMadeRefs[index].get();
        if (kept != null && (kept.getWidth() > 1 || kept.getHeight() > 1)) {
            return (mMadeAdaptive[index] ? Icon.createWithAdaptiveBitmap(kept) : Icon.createWithBitmap(kept))
                    .loadDrawable(mContext);
        }
        final Icon original = mOriginals.get(index);
        if (mUserContext == null) {
            try {
                mUserContext = mContext.getUserId() == mUserId ? mContext
                        : mContext.createContextAsUser(UserHandle.of(mUserId), 0);
            } catch (RuntimeException e) {
                return null;
            }
        }
        final Icon cached = VmIcons.cachedSafeIcon(original, mUserContext, mOwner, mPictureWidth, mPictureHeight);
        return cached == null ? null : cached.loadDrawable(mContext);
    }

    private Drawable madeIcon(Icon[] made, int index) {
        final Icon icon = made == null || index >= made.length ? null : made[index];
        // Pixels from the VM: nothing is decoded here.
        return isImage(icon) ? icon.loadDrawable(mContext) : null;
    }

    // True for pixels, false for nothing and for the empty image of what could not be made.
    private static boolean isImage(Icon icon) {
        if (icon == null
                || (icon.getType() != Icon.TYPE_BITMAP && icon.getType() != Icon.TYPE_ADAPTIVE_BITMAP)) {
            return false;
        }
        final Bitmap bitmap = icon.getBitmap();
        return bitmap != null && (bitmap.getWidth() > 1 || bitmap.getHeight() > 1);
    }

    // The drawable a placeholder icon loads as: what was made, or one that waits for it.
    private Drawable placeholder(int index) {
        synchronized (mLock) {
            if (index < 0 || index >= mOriginals.size()) {
                return AppResourceImages.empty();
            }
            final Drawable made = mDone ? cachedIcon(index) : madeIcon(mMade, index);
            if (made != null) {
                return made;
            }
            final Waiting waiting = new Waiting(this, index, null, null);
            return waits(waiting) ? waiting : AppResourceImages.empty();
        }
    }

    /** For the gate: a bitmap file of the app that is not made, as a drawable that waits for it (or empty). */
    Drawable waitingFile(Resources res, String key) {
        synchronized (mLock) {
            final Waiting waiting = key == null ? null : new Waiting(this, -1, res, key);
            return waiting != null && waits(waiting) ? waiting : AppResourceImages.empty();
        }
    }

    /** For the gate: the resources the placeholder icons load from. */
    Resources placeholders() {
        return mPlaceholders;
    }

    // URI and data images become placeholders, the originals are kept (as copies: the walker changes the icon object
    // in place) for the image thread. Past the cap, an empty image.
    private final RemoteViewsImages.Images mToPlaceholders = new RemoteViewsImages.Images() {
        @Override
        public boolean needsWork(Icon icon) {
            return VmIcons.needsVm(icon);
        }

        @Override
        public Icon convert(Icon icon) {
            final Icon original = Icon.createWithData(new byte[0], 0, 0);
            original.setTo(icon);
            return placeholderFor(original);
        }

        @Override
        public Icon convert(Uri uri) {
            return placeholderFor(Icon.createWithContentUri(uri));
        }
    };

    private Icon placeholderFor(Icon original) {
        synchronized (mLock) {
            if (mStarted || mOriginals.size() >= MAX_ICONS) {
                return VmIcons.emptyIcon();
            }
            mOriginals.add(original);
            return Icon.createWithResource(PACKAGE, mOriginals.size());
        }
    }

    // The resources a placeholder icon loads from: resource N is the Nth image kept.
    private final class Placeholders extends Resources {
        Placeholders() {
            super((ClassLoader) null);
        }

        // Icon sizes a bitmap it gets here with these. Without them an image that is made already throws, and the UI
        // leaves the whole row out.
        @Override
        public DisplayMetrics getDisplayMetrics() {
            return mContext.getResources().getDisplayMetrics();
        }

        @Override
        public Drawable getDrawable(int id) {
            return placeholder(id - 1);
        }

        @Override
        public Drawable getDrawable(int id, Resources.Theme theme) {
            return placeholder(id - 1);
        }

        @Override
        public Drawable getDrawableForDensity(int id, int density) {
            return placeholder(id - 1);
        }

        @Override
        public Drawable getDrawableForDensity(int id, int density, Resources.Theme theme) {
            return placeholder(id - 1);
        }
    }

    /**
     * An empty drawable that takes the pixels of its image once they are made, with the tint, filter and alpha its
     * view gave it, and asks its view to lay out again (the image may have a size now).
     */
    private static final class Waiting extends DrawableWrapper {
        // Whoever shows this drawable keeps the set, and so its next round.
        private final LateImages mSet;
        final int mIndex;
        final Resources mRes;
        final String mKey;
        private ColorStateList mTint;
        private boolean mTinted;
        private BlendMode mBlendMode;
        private ColorFilter mFilter;
        private boolean mFiltered;
        private int mAlpha = 255;

        // An XML drawable of the app that loads again once its files are made (0: not one).
        final int mXmlId;
        final int mXmlDensity;
        private Resources.Theme mTheme;

        Waiting(LateImages set, int index, Resources res, String key) {
            super(null);
            mSet = set;
            mIndex = index;
            mRes = res;
            mKey = key;
            mXmlId = 0;
            mXmlDensity = 0;
        }

        Waiting(LateImages set, Resources res, int xmlId, int density, Drawable shown) {
            super(shown);
            mSet = set;
            mIndex = -1;
            mRes = res;
            mKey = null;
            mXmlId = xmlId;
            mXmlDensity = density;
        }

        @Override
        public void applyTheme(Resources.Theme theme) {
            mTheme = theme;
            super.applyTheme(theme);
        }

        // The XML drawable loaded again, now that its files are made (from the cache), or null.
        Drawable reloaded() {
            try {
                return mRes.getDrawableForDensity(mXmlId, mXmlDensity, mTheme);
            } catch (RuntimeException e) {
                return null;
            }
        }

        void fill(Drawable made) {
            if (made == null) {
                return;
            }
            if (mTinted) {
                made.setTintList(mTint);
            }
            if (mBlendMode != null) {
                made.setTintBlendMode(mBlendMode);
            }
            if (mFiltered) {
                made.setColorFilter(mFilter);
            }
            if (mAlpha != 255) {
                made.setAlpha(mAlpha);
            }
            setDrawable(made);
            invalidateSelf();
            final Callback callback = getCallback();
            if (callback instanceof View) {
                ((View) callback).requestLayout();
            }
        }

        @Override
        public void setTintList(ColorStateList tint) {
            mTint = tint;
            mTinted = true;
            super.setTintList(tint);
        }

        @Override
        public void setTintBlendMode(BlendMode blendMode) {
            mBlendMode = blendMode;
            super.setTintBlendMode(blendMode);
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
            mFilter = filter;
            mFiltered = true;
            super.setColorFilter(filter);
        }

        @Override
        public void setAlpha(int alpha) {
            mAlpha = alpha;
            super.setAlpha(alpha);
        }
    }
}
