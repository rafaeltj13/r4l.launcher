/*
 * Copyright 2026 r4l.launcher contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND.
 */
package app.murinelauncher.drawer

import android.app.Application
import android.content.Context
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.savedstate.SavedStateRegistry
import com.android.launcher3.BubbleTextView
import com.android.launcher3.DeviceProfile
import com.android.launcher3.DropTarget
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.allapps.ActivityAllAppsContainerView
import com.android.launcher3.dragndrop.DragController
import com.android.launcher3.dragndrop.DragOptions
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.popup.PopupContainerWithArrow
import com.android.launcher3.util.ViewCache
import com.android.launcher3.util.WeakCleanupSet
import com.android.launcher3.views.ActivityContext
import com.android.launcher3.views.BaseDragLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CategorySearchPopupTest {
    @Test
    fun categorySearchOnlyAutoClosesOnImeHideWhenEmptyAndIdle() {
        assertTrue(ActivityAllAppsContainerView.shouldCloseCategorySearchOnImeHide(
            true, false, null, false, false))
        assertTrue(ActivityAllAppsContainerView.shouldCloseCategorySearchOnImeHide(
            true, false, "", false, false))
        assertFalse(ActivityAllAppsContainerView.shouldCloseCategorySearchOnImeHide(
            false, false, "", false, false))
        assertFalse(ActivityAllAppsContainerView.shouldCloseCategorySearchOnImeHide(
            true, true, "", false, false))
        assertFalse(ActivityAllAppsContainerView.shouldCloseCategorySearchOnImeHide(
            true, false, "fb", false, false))
        assertFalse(ActivityAllAppsContainerView.shouldCloseCategorySearchOnImeHide(
            true, false, "", true, false))
        assertFalse(ActivityAllAppsContainerView.shouldCloseCategorySearchOnImeHide(
            true, false, "", false, true))
    }

    @Test
    fun categorySearchImeGapOnlyAppliesWhileImeClearanceExists() {
        assertEquals(0, ActivityAllAppsContainerView.computeCategorySearchImeGap(
            false, true, true, 900, 100, 24))
        assertEquals(24, ActivityAllAppsContainerView.computeCategorySearchImeGap(
            true, true, true, 900, 100, 24))
        assertEquals(10, ActivityAllAppsContainerView.computeCategorySearchImeGap(
            true, true, true, 110, 100, 24))
        assertEquals(0, ActivityAllAppsContainerView.computeCategorySearchImeGap(
            true, true, false, 100, 100, 24))
        assertEquals(0, ActivityAllAppsContainerView.computeCategorySearchImeGap(
            true, true, false, 0, 100, 24))
        assertEquals(24, ActivityAllAppsContainerView.computeCategorySearchImeGap(
            true, false, true, 0, 100, 24))
        assertEquals(0, ActivityAllAppsContainerView.computeCategorySearchImeGap(
            true, false, false, 0, 100, 24))
    }

    @Test
    fun dismissPopupInContainerOnlyClosesMatchingOrDetachedAnchorPopups() {
        val app = RuntimeEnvironment.getApplication()
        val dragLayer = mock(BaseDragLayer::class.java)
        val activity = TestActivityContext(app, dragLayer)
        val searchContainer = FrameLayout(activity)
        val appsContainer = FrameLayout(activity)
        val icon = mock(BubbleTextView::class.java)
        `when`(icon.isAttachedToWindow).thenReturn(true)
        `when`(icon.parent).thenReturn(searchContainer)

        val popup = TestPopup(activity, icon)
        `when`(dragLayer.childCount).thenReturn(1)
        `when`(dragLayer.getChildAt(0)).thenReturn(popup)

        PopupContainerWithArrow.dismissPopupInContainer(activity, appsContainer)
        assertEquals(0, popup.closeCount)
        assertTrue(popup.isOpen)

        PopupContainerWithArrow.dismissPopupInContainer(activity, searchContainer)
        assertEquals(1, popup.closeCount)
        assertFalse(popup.isOpen)

        val detachedPopup = TestPopup(activity, icon)
        `when`(dragLayer.getChildAt(0)).thenReturn(detachedPopup)
        `when`(icon.isAttachedToWindow).thenReturn(false)
        PopupContainerWithArrow.dismissPopupInContainer(activity, appsContainer)
        assertEquals(1, detachedPopup.closeCount)
        assertFalse(detachedPopup.isOpen)
    }

    @Test
    fun preDragEndDoesNotRevealSearchActionOrTouchDragState() {
        val app = RuntimeEnvironment.getApplication()
        val launcher = mock(Launcher::class.java)
        @Suppress("UNCHECKED_CAST")
        val dragController = mock(DragController::class.java) as DragController<Launcher>
        val host = mock(ActivityAllAppsContainerView::class.java)
        val tabs = mock(DrawerCategoryBar::class.java)
        val repository = mock(CategoryRepository::class.java)
        val categories = mock(DrawerCategoriesController::class.java)
        val materialContext = DrawerCategoryTheme.wrap(ContextThemeWrapper(app, R.style.LauncherTheme))
        val searchAction = View(materialContext).apply { alpha = 0f }
        val appInfo = AppInfo()

        `when`(host.context).thenReturn(launcher)
        `when`(launcher.resources).thenReturn(app.resources)
        `when`(launcher.dragController).thenReturn(dragController)
        `when`(repository.key(appInfo)).thenReturn("personal/com.example.app")

        val drag = DrawerCategoryDrag(host, materialContext, tabs, searchAction, repository, categories)
        drag.hold(appInfo)
        drag.onDragEnd()

        verify(dragController).removeDragListener(drag)
        verify(dragController).setExclusiveDropTarget(null)
        assertEquals(0f, searchAction.alpha, 0f)
        verify(host, never()).setCategoryDragIcon(any())
    }

    @Test
    fun startingDragFromCategorySearchClosesSearchAndRestoresSearchActionOnEnd() {
        val app = RuntimeEnvironment.getApplication()
        val launcher = mock(Launcher::class.java)
        @Suppress("UNCHECKED_CAST")
        val dragController = mock(DragController::class.java) as DragController<Launcher>
        val host = mock(ActivityAllAppsContainerView::class.java)
        val tabs = mock(DrawerCategoryBar::class.java)
        val repository = mock(CategoryRepository::class.java)
        val categories = mock(DrawerCategoriesController::class.java)
        val materialContext = DrawerCategoryTheme.wrap(ContextThemeWrapper(app, R.style.LauncherTheme))
        val searchAction = View(materialContext).apply { alpha = 1f }
        val appInfo = AppInfo()

        `when`(host.context).thenReturn(launcher)
        `when`(launcher.resources).thenReturn(app.resources)
        `when`(launcher.dragController).thenReturn(dragController)
        `when`(repository.key(appInfo)).thenReturn("personal/com.example.app")
        `when`(host.closeSearchForCategoryDrag()).thenReturn(true)

        val drag = DrawerCategoryDrag(host, materialContext, tabs, searchAction, repository, categories)
        drag.hold(appInfo)
        drag.onDragStart(mock(DropTarget.DragObject::class.java), DragOptions())

        verify(host).closeSearchForCategoryDrag()
        assertEquals(0f, searchAction.alpha, 0f)

        drag.onDragEnd()
        verify(dragController).removeDragListener(drag)
        verify(dragController).setExclusiveDropTarget(null)
        verify(host).setCategoryDragIcon(null)
    }

    private class TestActivityContext(
        base: Context,
        private val dragLayer: BaseDragLayer<*>,
    ) : ContextThemeWrapper(base, R.style.LauncherTheme), ActivityContext {
        private val listeners = mutableListOf<DeviceProfile.OnDeviceProfileChangeListener>()
        private val viewCache = ViewCache()
        private val cleanupSet = mock(WeakCleanupSet::class.java)
        private val deviceProfile = mock(DeviceProfile::class.java)
        private val testLifecycle = mock(Lifecycle::class.java)
        private val testSavedStateRegistry = mock(SavedStateRegistry::class.java)

        override fun getDragLayer(): BaseDragLayer<*> = dragLayer
        override fun getDeviceProfile(): DeviceProfile = deviceProfile
        override fun getOnDeviceProfileChangeListeners(): MutableList<DeviceProfile.OnDeviceProfileChangeListener> =
            listeners
        override fun getViewCache(): ViewCache = viewCache
        override fun getOwnerCleanupSet(): WeakCleanupSet = cleanupSet
        override val lifecycle: Lifecycle get() = testLifecycle
        override val savedStateRegistry: SavedStateRegistry get() = testSavedStateRegistry
    }

    private class TestPopup(
        context: TestActivityContext,
        icon: BubbleTextView,
    ) : PopupContainerWithArrow<TestActivityContext>(context) {
        var closeCount = 0

        init {
            mIsOpen = true
            PopupContainerWithArrow::class.java.getDeclaredField("mOriginalIcon").apply {
                isAccessible = true
                set(this@TestPopup, icon)
            }
        }

        override fun animateClose() {
            closeCount++
            mIsOpen = false
        }
    }
}
