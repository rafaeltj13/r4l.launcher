/*
 * Copyright (C) 2015 The Android Open Source Project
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
package com.android.launcher3.allapps.search;

import static com.android.launcher3.allapps.BaseAllAppsAdapter.VIEW_TYPE_EMPTY_SEARCH;
import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;

import android.content.Context;
import android.os.Handler;
import android.os.UserHandle;
import android.os.UserManager;

import androidx.annotation.AnyThread;

import com.android.launcher3.LauncherAppState;
import com.android.launcher3.allapps.BaseAllAppsAdapter.AdapterItem;
import com.android.launcher3.model.data.AppInfo;
import com.android.launcher3.pm.UserCache;
import com.android.launcher3.search.FuzzyAppMatcher;
import com.android.launcher3.search.SearchAlgorithm;
import com.android.launcher3.search.SearchCallback;
import com.android.launcher3.search.StringMatcherUtility;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * The default search implementation.
 */
public class DefaultAppSearchAlgorithm implements SearchAlgorithm<AdapterItem> {
    private final LauncherAppState mAppState;
    private final Handler mResultHandler;
    private final boolean mAddNoResultsMessage;

    public DefaultAppSearchAlgorithm(Context context) {
        this(context, false);
    }

    public DefaultAppSearchAlgorithm(Context context, boolean addNoResultsMessage) {
        mAppState = LauncherAppState.getInstance(context);
        mResultHandler = new Handler(MAIN_EXECUTOR.getLooper());
        mAddNoResultsMessage = addNoResultsMessage;
    }

    @Override
    public void cancel(boolean interruptActiveRequests) {
        if (interruptActiveRequests) {
            mResultHandler.removeCallbacksAndMessages(null);
        }
    }

    @Override
    public void doSearch(String query, SearchCallback<AdapterItem> callback) {
        mAppState.getModel().enqueueModelUpdateTask((taskController, dataModel, apps) ->  {
            ArrayList<AdapterItem> result = getTitleMatchResult(mAppState.getContext(), apps.data, query);
            if (mAddNoResultsMessage && result.isEmpty()) {
                result.add(getEmptyMessageAdapterItem(query));
            }
            mResultHandler.post(() -> callback.onSearchResult(query, result));
        });
    }

    private static AdapterItem getEmptyMessageAdapterItem(String query) {
        AdapterItem item = new AdapterItem(VIEW_TYPE_EMPTY_SEARCH);
        // Add a place holder info to propagate the query
        AppInfo placeHolder = new AppInfo();
        placeHolder.title = query;
        item.itemInfo = placeHolder;
        return item;
    }

    private static final Comparator<ScoredApp> SCORED_APP_COMPARATOR =
            Comparator.comparingInt(entry -> entry.score);

    private static final class ScoredApp {
        final AppInfo app;
        final int score;

        ScoredApp(AppInfo app, int score) {
            this.app = app;
            this.score = score;
        }
    }

    /**
     * Filters and ranks {@link AppInfo}s by fuzzy title match quality without stream boxing.
     * @see #getTitleMatchResult for pre-wrapped {@link AdapterItem} list.
     */
    @AnyThread
    public static List<AppInfo> getTitleMatchAppList(
            Context context, List<AppInfo> apps, String query) {
        final String queryTextLower = query.trim().toLowerCase(Locale.ROOT);
        final FuzzyAppMatcher fuzzyMatcher = new FuzzyAppMatcher(query);
        final StringMatcherUtility.StringMatcher matcher = StringMatcherUtility.StringMatcher.getInstance();
        final UserManager userManager = context.getSystemService(UserManager.class);
        final UserCache userCache = UserCache.INSTANCE.get(context);
        final HashMap<UserHandle, Boolean> hiddenUsers = new HashMap<>();

        final ArrayList<ScoredApp> matches = new ArrayList<>();
        for (int i = 0, size = apps.size(); i < size; i++) {
            AppInfo info = apps.get(i);
            Boolean isHiddenUser = hiddenUsers.get(info.user);
            if (isHiddenUser == null) {
                isHiddenUser = userCache.getUserInfo(info.user).isPrivate()
                        && userManager.isQuietModeEnabled(info.user);
                hiddenUsers.put(info.user, isHiddenUser);
            }
            if (isHiddenUser) continue;

            String title = info.title.toString();
            int score = fuzzyMatcher.score(title);
            // Preserve locale-sensitive matches, including Korean initial consonants.
            if ((score < 0 || score > 200)
                    && StringMatcherUtility.matches(queryTextLower, title, matcher)) {
                score = 200;
            }
            if (score >= 0) {
                matches.add(new ScoredApp(info, score));
            }
        }
        // List.sort is stable: equally good matches retain the app list's order.
        matches.sort(SCORED_APP_COMPARATOR);
        final ArrayList<AppInfo> result = new ArrayList<>(matches.size());
        for (int i = 0, size = matches.size(); i < size; i++) {
            result.add(matches.get(i).app);
        }
        return result;
    }

    /**
     * Filters and ranks {@link AppInfo}s by fuzzy title match quality.
     * @see #getTitleMatchResult for pre-wrapped {@link AdapterItem} list.
     */
    @AnyThread
    public static Stream<AppInfo> getTitleMatchApps(Context context, List<AppInfo> apps, String query) {
        return getTitleMatchAppList(context, apps, query).stream();
    }

    /**
     * {@link #getTitleMatchAppList} wrapped as all-apps {@link AdapterItem}s.
     */
    @AnyThread
    public static ArrayList<AdapterItem> getTitleMatchResult(Context context, List<AppInfo> apps, String query) {
        List<AppInfo> matched = getTitleMatchAppList(context, apps, query);
        ArrayList<AdapterItem> result = new ArrayList<>(matched.size());
        for (int i = 0, size = matched.size(); i < size; i++) {
            result.add(AdapterItem.asApp(matched.get(i)));
        }
        return result;
    }
}
