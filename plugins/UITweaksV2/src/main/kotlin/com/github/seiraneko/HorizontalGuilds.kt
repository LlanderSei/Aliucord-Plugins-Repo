package com.github.seiraneko

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.aliucord.Utils
import com.aliucord.api.PatcherAPI
import com.aliucord.api.SettingsAPI
import com.aliucord.patcher.*
import com.aliucord.utils.DimenUtils
import com.discord.panels.OverlappingPanelsLayout
import com.discord.widgets.channels.list.WidgetChannelListUnreads
import com.discord.widgets.guilds.list.FolderItemDecoration
import com.discord.widgets.guilds.list.GuildListViewHolder
import com.discord.widgets.guilds.list.GuildsDragAndDropCallback
import com.discord.widgets.guilds.contextmenu.WidgetGuildContextMenu
import com.discord.widgets.guilds.contextmenu.WidgetFolderContextMenu
import android.graphics.PointF
import androidx.fragment.app.FragmentActivity
import com.discord.widgets.guilds.list.WidgetGuildListAdapter
import com.discord.widgets.guilds.list.WidgetGuildsList
import com.discord.widgets.tabs.NavigationTab
import com.discord.widgets.tabs.TabsHostBottomNavigationView
import com.discord.widgets.tabs.TabsHostViewModel
import com.discord.widgets.tabs.WidgetTabsHost
import java.util.WeakHashMap
import kotlin.math.abs

/**
 * Moves Discord's guild rail (DM button, servers, folders and any other
 * items other plugins add to the same list) out of the left panel into a
 * horizontal bar directly above the bottom navigation bar.
 *
 * Everything questionable about the current vertical layout is adapted:
 *  - the guilds RecyclerView becomes horizontally scrolling,
 *  - drag-and-drop moves/drag targets work along X instead of Y,
 *  - opened folders expand horizontally with a horizontal capsule decoration,
 *  - the white selected pill and unread dot rotate to the bottom edge,
 *  - the divider between the DM button and servers rotates too,
 *  - the trailing bottom-nav spacer becomes a trailing end spacer,
 *  - the strip sits directly above the footer (bottom margin synced to
 *    the footer's laid-out height, inner views forced to the exact strip
 *    height so items are never clipped by a shrunken RecyclerView), and
 *    the channel/DM panel is pushed
 *    up by footer + bar height so nothing ends up hidden underneath it,
 *  - the guilds unreads pill becomes a vertical bar at the strip edge
 *    the unread items are on: left edge when scrolled right (unreads
 *    behind), right edge at the start (unreads ahead), mirroring the
 *    stock top/bottom pill of the vertical lists. The channels pill
 *    keeps its stock top/bottom placement.
 *
 * Toggling the setting off restores every saved original layout value.
 */
object HorizontalGuilds {
  private const val TAG = "UITweaks"

  const val KEY_HORIZONTAL_GUILD_BAR = "horizontal_guild_bar"

  // GuildListItem view type for the divider between the DM button and guilds
  // (see WidgetGuildListAdapter.onCreateViewHolder).
  private const val DIVIDER_VIEW_TYPE = 1

  @Volatile private var prefs: SettingsAPI? = null

  // Snapshot taken at register(): the setting requires a restart to apply.
  @Volatile private var enabledSnapshot = false

  private val guildListResId by lazy { Utils.getResId("guild_list", "id") }
  private val bottomNavResId by lazy { Utils.getResId("widget_tabs_host_bottom_navigation_view", "id") }
  private val bottomNavHeightDimen by lazy { Utils.getResId("design_bottom_navigation_height", "dimen") }
  private val panelCenterResId by lazy { Utils.getResId("panel_center", "id") }
  private val panelRightResId by lazy { Utils.getResId("panel_right", "id") }
  private val centerChatResId by lazy { Utils.getResId("widget_home_panel_center_chat", "id") }
  private val selectedResId by lazy { Utils.getResId("guilds_item_selected", "id") }
  private val profileSelectedResId by lazy { Utils.getResId("guilds_item_profile_selected", "id") }
  private val unreadResId by lazy { Utils.getResId("guilds_item_unread", "id") }
  private val dmAvatarResId by lazy { Utils.getResId("guilds_item_dm_avatar", "id") }
  private val friendsAvatarResId by lazy { Utils.getResId("guilds_item_profile_avatar", "id") }
  private val guildItemSpacingDimen by lazy { Utils.getResId("guild_item_spacing", "dimen") }
  private val unreadsBgResId by lazy { Utils.getResId("channels_list_unreads_background", "id") }
  private val unreadsTextResId by lazy { Utils.getResId("channels_list_unreads", "id") }
  private val selectedHorizDrawable by lazy { Utils.getResId("drawable_rect_guild_selected_horiz", "drawable") }
  private val selectedVertDrawable by lazy { Utils.getResId("drawable_rect_guild_selected", "drawable") }
  private val unreadHorizDrawable by lazy { Utils.getResId("ic_unread_white_9dp_horiz", "drawable") }
  private val unreadVertDrawable by lazy { Utils.getResId("ic_unread_white_9dp", "drawable") }
  private val guildListSizeDimen by lazy { Utils.getResId("guild_list_size", "dimen") }
  private val guildItemSizeDimen by lazy { Utils.getResId("guild_item_size", "dimen") }
  private val colorBgTertiaryAttr by lazy { Utils.getResId("colorBackgroundTertiary", "attr") }

  // The tabs host ConstraintLayout (widget_tabs_host_container) — found by id
  // rather than by type because WidgetHome's layout also contains ConstraintLayouts,
  // and findAncestorOfType<ConstraintLayout> could return the wrong one.
  private val tabsHostResId by lazy { Utils.getResId("widget_tabs_host_container", "id") }

  private class SavedState(
    val container: ViewGroup,
    val originalParent: ViewGroup,
    val originalParams: ViewGroup.LayoutParams?,
    val originalIndex: Int,
    val fragRootWidth: Int,
    val fragRootHeight: Int,
    val recyclerWidth: Int,
    val recyclerHeight: Int,
    val containerBackground: Drawable?,
    val panelLeft: View?,
    val panelLeftBottomMargin: Int,
    val panelLeftPaddingBottom: Int,
    val centerChat: View?,
    val centerChatPaddingBottom: Int,
    val containerVisibility: Int,
    val panelLayout: OverlappingPanelsLayout?,
    val endPanel: View?,
    val endPanelBottomMargin: Int,
    val endPanelPaddingBottom: Int,
    val centerPanel: View?,
    val stripPx: Int,
    val footerView: View?,
  ) {
    var stripSwipeListener: StripSwipeListener? = null
    var itemsLayoutListener: View.OnLayoutChangeListener? = null
    var navLayoutListener: View.OnLayoutChangeListener? = null
    var containerLayoutListener: View.OnLayoutChangeListener? = null
    var layoutLogHash: Long = Long.MIN_VALUE
    var itemsAdjustPosted = false
    var stripAnimTarget: Boolean? = null
    var detachListener: View.OnAttachStateChangeListener? = null
    var detachCleanupRunnable: Runnable? = null
    var fragRootClipChildren: Boolean = true
    var recyclerClipChildren: Boolean = true
    var containerClipChildren: Boolean = true
    // Original inset-driven offsets: the fragment root carries status-bar
    // top padding (108px on device) which shrinks the RecyclerView inside
    // the 204px strip to 96px, and the RecyclerView carries 6dp top/bottom
    // padding which pushes items down. Both are neutralized/rotated while
    // horizontal and restored verbatim on revert.
    var fragRootPadding: IntArray = IntArray(4)
    var fragRootFitsSystemWindows: Boolean = false
    var recyclerPadding: IntArray = IntArray(4)
    var recyclerFitsSystemWindows: Boolean = false
    var recyclerMargins: IntArray = IntArray(4)
    // Original bottom paddings of center-panel list RecyclerViews (chat,
    // DM/friends lists), padded by the strip height while it is visible.
    var centerListPaddings: WeakHashMap<RecyclerView, Int> = WeakHashMap()
  }

  private data class PillOriginal(
    val pillWidth: Int,
    val pillHeight: Int,
    val pillGravity: Int,
    val pillLeftMargin: Int,
    val pillTopMargin: Int,
    val pillRightMargin: Int,
    val pillBottomMargin: Int,
    val rootWidth: Int,
    val rootHeight: Int,
    val rootGravity: Int,
    val rootAnchorGravity: Int,
    val rootRules: IntArray?,
    val rootLeftMargin: Int,
    val rootTopMargin: Int,
    val rootRightMargin: Int,
    val rootBottomMargin: Int,
    val textRotation: Float,
    val textWidth: Int,
    val textHeight: Int,
    val pillPaddingLeft: Int,
    val pillPaddingTop: Int,
    val pillPaddingRight: Int,
    val pillPaddingBottom: Int,
    val textGravity: Int,
    val textDrawablePadding: Int,
    val textArrowDrawable: Drawable?,
    val textArrowIndex: Int,
    val textSizePx: Float,
  )

  // First-seen layout params of the channels unreads pill, for restoration.
  private val originalPillParams = WeakHashMap<View, PillOriginal>()

  // Guilds containers currently transformed, with everything needed to undo.
  private val states = WeakHashMap<View, SavedState>()

  // First-seen (width, height) of item roots, for exact restoration.
  private val originalItemSizes = WeakHashMap<View, Pair<Int, Int>>()

  private fun enabled(): Boolean {
    return enabledSnapshot
  }

  // Whether the strip is currently shown (applied state, after debounce).
  private var stripVisibleNow = false

  // Latest gate inputs tracked separately: updateView only reports the tab,
  // updateViews reports tab + showBottomNav. Deriving visibility from the
  // combined latest values avoids order-dependent flicker when the two
  // hooks emit back-to-back with partially stale inputs.
  private var gateTabHome: Boolean? = null
  private var gateShowBottomNav: Boolean? = null

  // Debounced visibility application: panel transitions flip the target
  // state repeatedly; coalescing avoids layout thrash (stutter) mid-swipe
  // and flashes during activity recreation (theme changes).
  private var pendingVisibilityRunnable: Runnable? = null
  private var pendingVisibilityView: View? = null

  // Center-panel traversal throttle (known lists update every call).
  private var lastCenterTraversalMs = 0L
  private var lastCenterTraversalVisible: Boolean? = null

  // Pill width measured from the actual rotated text thickness (0 = unset).
  private var customPillWidthPx = 0

  // Text thickness box measured from real font metrics (0 = unset).
  private var customTextThicknessPx = 0

  // Raises/lowers the home panels by the strip height so channel and DM
  // list bottoms clear the strip. The footer itself is already compensated
  // by Discord (nav-host margin + list spacers), so only the strip height
  // is added. The left panel is compensated with always-on bottom PADDING
  // (not margin): the panel background still extends to the screen bottom
  // so no empty band shows in chat/peek states, its bottom bar (profile
  // strip) still clears the strip, and because nothing toggles with strip
  // visibility there is no viewport resize losing scroll-to-bottom state.
  // The right (member list) panel is deliberately not compensated: its
  // padding showed as a visible gap at the member list bottom, and the
  // strip is hidden whenever chat/members are in focus anyway. The center
  // panel only gets bottom padding on its non-chat list RecyclerViews
  // (visibility-toggled), so the composer and header stay put while
  // DM/friends lists scroll clear.
  private fun applyPanelCompensation(state: SavedState) {
    val extra = if (stripVisibleNow) state.stripPx else 0
    var changedAny = false
    fun applyTo(panel: View?, originalMargin: Int, extraAmount: Int) {
      val params = panel?.layoutParams as? ViewGroup.MarginLayoutParams ?: return
      val target = originalMargin + extraAmount
      if (params.bottomMargin != target) {
        params.bottomMargin = target
        panel.layoutParams = params
        changedAny = true
      }
    }
    fun applyToPadding(panel: View?, originalPadding: Int) {
      if (panel == null) return
      val target = originalPadding + state.stripPx
      if (panel.paddingBottom != target) {
        panel.setPadding(panel.paddingLeft, panel.paddingTop, panel.paddingRight, target)
        changedAny = true
      }
    }
    // Margins stay at their originals; left-panel padding carries the
    // compensation. Right panel uncompensated (see above): reset its
    // padding to the saved original in case an older build set it.
    applyTo(state.panelLeft, state.panelLeftBottomMargin, 0)
    applyTo(state.endPanel, state.endPanelBottomMargin, 0)
    applyToPadding(state.panelLeft, state.panelLeftPaddingBottom)
    state.endPanel?.let { panel ->
      if (panel.paddingBottom != state.endPanelPaddingBottom) {
        panel.setPadding(
          panel.paddingLeft, panel.paddingTop, panel.paddingRight,
          state.endPanelPaddingBottom,
        )
        changedAny = true
      }
    }
    var centerListCount = 0
    state.centerPanel?.let { panel ->
      val nowMs = System.currentTimeMillis()
      val shouldTraverse = lastCenterTraversalVisible != stripVisibleNow ||
        nowMs - lastCenterTraversalMs > 1000
      if (shouldTraverse) {
        lastCenterTraversalMs = nowMs
        lastCenterTraversalVisible = stripVisibleNow
        val lists = mutableListOf<RecyclerView>()
        collectRecyclerViews(panel, lists)
        for (rv in lists) {
          // Chat list and chat overlays live under the center-chat root:
          // padding them would gap messages above the composer in
          // peek/chat states, so only directory/DM lists are padded.
          if (state.centerChat != null && isDescendantOf(rv, state.centerChat)) continue
          centerListCount++
          val original = state.centerListPaddings.getOrPut(rv) { rv.paddingBottom }
          val target = original + extra
          if (rv.paddingBottom != target) {
            rv.setPadding(rv.paddingLeft, rv.paddingTop, rv.paddingRight, target)
            changedAny = true
          }
        }
      } else {
        // Known lists only: cheap, no subtree walk during animations.
        for ((rv, original) in state.centerListPaddings.entries.toList()) {
          centerListCount++
          val target = original + extra
          if (rv.paddingBottom != target) {
            rv.setPadding(rv.paddingLeft, rv.paddingTop, rv.paddingRight, target)
            changedAny = true
          }
        }
      }
    }
    if (changedAny) {
      Log.d(
        TAG,
        "panel-comp: visible=$stripVisibleNow extra=$extra " +
          "leftPad=${state.panelLeft?.paddingBottom} " +
          "centerLists=$centerListCount " +
          "rightPad=${state.endPanel?.paddingBottom}",
      )
    }
  }

  private fun isDescendantOf(view: View, ancestor: View): Boolean {
    var current: android.view.ViewParent? = view.parent
    while (current != null) {
      if (current === ancestor) return true
      current = (current as? View)?.parent
    }
    return false
  }

  // Guild/folder long-press menus are positioned from the anchor item,
  // which in the strip sits at the screen bottom anywhere across the
  // width: Discord clamps neither X nor the actual menu height, so the
  // menu can overflow the right/bottom edges. After show(), clamp the
  // menu container on screen and lift it above the anchor (the strip).
  private fun fixContextMenuPosition(activity: FragmentActivity, anchorY: Float) {
    val decor = activity.window?.decorView as? ViewGroup ?: return
    val container = decor.findViewWithTag<View>("WidgetGuildContextMenuViewContainer")
      ?: decor.findViewWithTag<View>("WidgetFolderContextMenuViewContainer") ?: return
    val menu = (container as? ViewGroup)?.getChildAt(0) ?: return
    menu.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
      override fun onLayoutChange(
        view: View,
        left: Int, top: Int, right: Int, bottom: Int,
        oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
      ) {
        if (menu.width == 0 || menu.height == 0) return
        menu.removeOnLayoutChangeListener(this)
        val maxX = (decor.width - menu.width).coerceAtLeast(0).toFloat()
        menu.x = menu.x.coerceIn(0f, maxX)
        val aboveY = anchorY - menu.height - DimenUtils.dpToPx(8)
        val maxY = (decor.height - menu.height).coerceAtLeast(0).toFloat()
        menu.y = aboveY.coerceIn(0f, maxY)
        Log.d(
          TAG,
          "context-menu fixed: x=${menu.x} y=${menu.y} size=${menu.width}x${menu.height}",
        )
      }
    })
  }

  private fun collectRecyclerViews(view: View, out: MutableList<RecyclerView>) {
    if (view is RecyclerView) {
      out.add(view)
    }
    if (view is ViewGroup) {
      for (i in 0 until view.childCount) {
        collectRecyclerViews(view.getChildAt(i), out)
      }
    }
  }

  private fun updateGate(tabHome: Boolean?, showBottomNav: Boolean?, reason: String) {
    if (tabHome != null) gateTabHome = tabHome
    if (showBottomNav != null) gateShowBottomNav = showBottomNav
    val visible = gateTabHome == true && gateShowBottomNav != false
    applyStripVisibility(visible, reason)
  }

  private fun applyStripVisibility(visible: Boolean, reason: String) {
    val containers = states.keys.toList()
    if (containers.isEmpty()) {
      stripVisibleNow = visible
      return
    }
    // Coalesce rapid flips during panel animations/recreation: only the
    // settled state is applied, once, avoiding layout thrash and flashes.
    pendingVisibilityView?.removeCallbacks(pendingVisibilityRunnable)
    val runnable = Runnable { applyStripVisibilityNow(visible, reason) }
    pendingVisibilityRunnable = runnable
    pendingVisibilityView = containers.first()
    containers.first().postDelayed(runnable, 250)
    // Start the visual slide immediately so the strip leads/matches the
    // navbar instead of lagging behind the debounce; the debounced apply
    // above only settles compensation + final visibility (animateStrip
    // no-ops when already heading to the requested state).
    for (container in containers) {
      val state = states[container] ?: continue
      if (visible) {
        container.visibility = View.VISIBLE
      }
      animateStrip(container, show = visible, state)
    }
  }

  private fun applyStripVisibilityNow(visible: Boolean, reason: String) {
    stripVisibleNow = visible
    Log.d(TAG, "strip visibility -> $visible ($reason)")
    try {
      for (container in states.keys.toList()) {
        val state = states[container]
        if (visible) {
          container.visibility = View.VISIBLE
          animateStrip(container, show = true, state)
        } else if (state != null) {
          animateStrip(container, show = false, state)
        } else {
          container.visibility = View.GONE
        }
        state?.let { applyPanelCompensation(it) }
      }
    } catch (e: Exception) {
      Log.e(TAG, "Failed to apply strip visibility", e)
    }
  }

  // Slides the strip from behind the bottom navigation bar: the container
  // sits below the footer in z-order, so a down-translation by the strip
  // height hides it behind the footer before it is set GONE. Hiding runs
  // at 150ms (faster than the navbar's own slide) and starts immediately
  // on gate request, so the strip clears before the navbar settles.
  private fun animateStrip(container: View, show: Boolean, state: SavedState?) {
    val stripPx = state?.stripPx ?: return
    if (state.stripAnimTarget == show) {
      if (show && container.visibility != View.VISIBLE) {
        container.visibility = View.VISIBLE
      }
      return
    }
    state.stripAnimTarget = show
    container.animate().cancel()
    if (show) {
      container.translationY = stripPx.toFloat()
      container.animate()
        .translationY(0f)
        .setDuration(200)
        .setInterpolator(DecelerateInterpolator())
        .start()
    } else {
      container.animate()
        .translationY(stripPx.toFloat())
        .setDuration(150)
        .setInterpolator(AccelerateInterpolator())
        .withEndAction {
          if (container.translationY >= stripPx - 1f) {
            container.visibility = View.GONE
          }
        }
        .start()
    }
  }

  // A failed patch lookup must never abort the remaining registrations.
  private fun safePatch(name: String, block: () -> Unit) {
    try {
      block()
    } catch (e: Exception) {
      Log.e(TAG, "Failed to register patch: $name", e)
    }
  }

  fun register(patcher: PatcherAPI, pluginPrefs: SettingsAPI) {
    prefs = pluginPrefs
    enabledSnapshot = pluginPrefs.getBool(KEY_HORIZONTAL_GUILD_BAR, false)

    // Fresh guild lists: lay out horizontally from the start when enabled
    // (only where the bar can actually be reparented into a ConstraintLayout).
    safePatch("setupRecycler") {
      patcher.after<WidgetGuildsList>("setupRecycler") { param ->
      val fragment = param.thisObject as? Fragment ?: return@after
      val recycler = fragment.view?.findViewById<RecyclerView>(guildListResId) ?: return@after
      val canReparent = fragment.view?.let { findAncestorOfType<ConstraintLayout>(it) != null } == true
      setOrientation(recycler, enabled() && canReparent)
      if (enabled()) {
        // Post-layout safety net: applies once the hierarchy is assembled
        // even if onViewBound raced activity recreation.
        recycler.post {
          if (!applyToRecycler(recycler)) {
            scheduleApplyRetry(recycler)
          }
        }
      }
      }
    }

    // (Re)create the guilds view: apply or revert the full transformation.
    safePatch("onViewBound") {
      patcher.after<WidgetGuildsList>("onViewBound", View::class.java) { param ->
        val root = param.args[0] as? View ?: return@after
        val recycler = root.findViewById<RecyclerView>(guildListResId) ?: return@after
        Log.d(TAG, "onViewBound: enabled=${enabled()}")
        try {
          if (enabled()) {
            if (!applyToRecycler(recycler)) {
              scheduleApplyRetry(recycler)
            }
          } else {
            revertRecycler(recycler)
          }
        } catch (e: Exception) {
          Log.e(TAG, "Failed to apply/revert horizontal guilds", e)
        }
      }
    }

    // Dragging reorders along X instead of Y.
    safePatch("getMovementFlags") {
      patcher.after<GuildsDragAndDropCallback>(
        "getMovementFlags",
        RecyclerView::class.java,
        RecyclerView.ViewHolder::class.java,
      ) { param ->
        if (enabled() && ((param.result as? Int) ?: 0) != 0) {
          param.result = ItemTouchHelper.Callback.makeMovementFlags(
            ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT,
            0,
          )
          Log.d(TAG, "drag: movement flags -> horizontal")
        }
      }
    }

    // Drop target selection compares center Y; use center X when horizontal.
    safePatch("chooseDropTarget") {
      patcher.after<WidgetGuildListAdapter>(
        "chooseDropTarget",
      RecyclerView.ViewHolder::class.java,
      List::class.java,
      Int::class.java,
      Int::class.java,
    ) { param ->
      if (enabled()) {
        val selected = param.args[0] as? RecyclerView.ViewHolder
        @Suppress("UNCHECKED_CAST")
        val targets = param.args[1] as? List<RecyclerView.ViewHolder>
        if (selected != null && targets != null) {
          val selectedCenterX = selected.itemView.x + selected.itemView.width / 2f
          var best: RecyclerView.ViewHolder? = null
          var bestCenterX = 0f
          var bestDistance = Float.MAX_VALUE
          for (target in targets) {
            if (target === selected) continue
            val centerX = target.itemView.x + target.itemView.width / 2f
            val distance = abs(centerX - selectedCenterX)
            if (distance < bestDistance) {
              bestDistance = distance
              best = target
              bestCenterX = centerX
            }
          }
          if (best != null) {
            param.result = best
            // onMove derives TOP/CENTER/BOTTOM from the adapter's
            // selectedCenterY/targetCenterY fields, which the stock
            // Y-based chooseDropTarget sets (always equal in the strip,
            // hence always CENTER). Rewrite them with center-X values
            // so reorder resolves above/below along the strip.
            val adapter = param.thisObject
            if (adapter != null) {
              try {
                val selectedField = adapter.javaClass.getDeclaredField("selectedCenterY")
                selectedField.isAccessible = true
                selectedField.setInt(adapter, selectedCenterX.toInt())
                val targetField = adapter.javaClass.getDeclaredField("targetCenterY")
                targetField.isAccessible = true
                targetField.setInt(adapter, bestCenterX.toInt())
              } catch (e: Exception) {
                Log.e(TAG, "Failed to set drag center fields", e)
              }
            }
          }
        }
      }
      }
    }

    // Long-press guild/folder menus must stay on screen above the strip.
    safePatch("guildContextMenuPosition") {
      patcher.after<WidgetGuildContextMenu.Companion>(
        "show",
        FragmentActivity::class.java,
        PointF::class.java,
        java.lang.Long.TYPE,
      ) { param ->
        if (enabled()) {
          val activity = param.args[0] as? FragmentActivity
          val anchor = param.args[1] as? PointF
          if (activity != null && anchor != null) {
            fixContextMenuPosition(activity, anchor.y)
          }
        }
      }
    }
    safePatch("folderContextMenuPosition") {
      patcher.after<WidgetFolderContextMenu.Companion>(
        "show",
        FragmentActivity::class.java,
        PointF::class.java,
        java.lang.Long.TYPE,
      ) { param ->
        if (enabled()) {
          val activity = param.args[0] as? FragmentActivity
          val anchor = param.args[1] as? PointF
          if (activity != null && anchor != null) {
            fixContextMenuPosition(activity, anchor.y)
          }
        }
      }
    }

    // Per-item adaptation: root size, selected pill, unread dot, divider.
    safePatch("onBindViewHolder") {
      patcher.after<WidgetGuildListAdapter>(
        "onBindViewHolder",
        GuildListViewHolder::class.java,
        Int::class.java,
      ) { param ->
        val holder = param.args[0] as? RecyclerView.ViewHolder ?: return@after
        adjustItem(holder, enabled())
      }
    }

    // The trailing spacer reserves bottom-nav height vertically; horizontally
    // it becomes an end spacer of the same width.
    safePatch("SpaceViewHolder.configure") {
      patcher.after<GuildListViewHolder.SpaceViewHolder>("configure", Int::class.java) { param ->
        if (enabled()) {
          val itemView = (param.thisObject as RecyclerView.ViewHolder).itemView
          val layoutParams = itemView.layoutParams ?: return@after
          layoutParams.width = param.args[0] as Int
          layoutParams.height = ViewGroup.LayoutParams.MATCH_PARENT
          itemView.layoutParams = layoutParams
        }
      }
    }

    // Folder capsules: draw them along X (and skip the vertical original).
    safePatch("FolderItemDecoration.onDraw") {
      patcher.before<FolderItemDecoration>(
        "onDraw",
        Canvas::class.java,
        RecyclerView::class.java,
        RecyclerView.State::class.java,
      ) { param ->
        if (enabled()) {
          val canvas = param.args[0] as Canvas
          val parent = param.args[1] as RecyclerView
          drawHorizontalFolderDecoration(
            canvas,
            parent,
            param.thisObject as FolderItemDecoration,
          )
          param.result = null
        }
      }
    }

    // The bar belongs to the home tab only; hide it on other tabs. Hooked on
    // the footer's public updateView (called with the selected tab on every
    // tabs-host state emission) rather than the host's private updateViews.
    safePatch("updateView") {
      patcher.after<TabsHostBottomNavigationView>(
        "updateView",
        NavigationTab::class.java,
        kotlin.jvm.functions.Function1::class.java,
        Boolean::class.java,
        Long::class.java,
        Set::class.java,
        Int::class.java,
        Int::class.java,
        kotlin.jvm.functions.Function0::class.java,
        kotlin.jvm.functions.Function0::class.java,
        kotlin.jvm.functions.Function0::class.java,
      ) { param ->
        val tab = param.args[0] as? NavigationTab ?: return@after
        updateGate(tab == NavigationTab.HOME, null, "updateView tab=$tab")
      }
    }

    // Primary visibility gate, mirroring Discord's own footer logic: show
    // the bar only on the home tab while the footer itself is shown (i.e.
    // the channel panel is open/closing). Runs after updateView's hook
    // because updateViews calls updateView internally.
    safePatch("updateViews") {
      patcher.after<WidgetTabsHost>("updateViews", TabsHostViewModel.ViewState::class.java) { param ->
        val viewState = param.args[0] as? TabsHostViewModel.ViewState ?: return@after
        updateGate(
          viewState.selectedTab == NavigationTab.HOME,
          viewState.showBottomNav,
          "updateViews tab=${viewState.selectedTab} showBottomNav=${viewState.showBottomNav}",
        )
      }
    }

    // The unreads pill is restyled on every visibility update: Discord
    // reconfigures its root in onConfigureView (called from
    // handleVisibleRangeUpdate), and the pill stub inflates lazily, so
    // neither a one-time pass nor a layout listener reliably sees the
    // final params. Only the guilds pill (horizontal strip) is mirrored
    // to the left/right edge; the channels pill keeps Discord's stock
    // top/bottom placement for its vertical list.
    safePatch("unreadsPill") {
      patcher.after<WidgetChannelListUnreads>("handleVisibleRangeUpdate") { param ->
        if (!enabled()) return@after
        try {
          val field = param.thisObject.javaClass.getDeclaredField("recycler")
          field.isAccessible = true
          val recycler = field.get(param.thisObject) as? RecyclerView ?: return@after
          val container = recycler.parent as? ViewGroup ?: return@after
          if (unreadsBgResId == 0) return@after
          val pill = container.findViewById<View>(unreadsBgResId) ?: return@after
          if (guildListResId != 0 && recycler.id == guildListResId) {
            // Discord anchors the pill root to the recycler with
            // ALIGN_TOP when the indicator points up (unreads before the
            // visible range) and ALIGN_BOTTOM when it points down.
            // Horizontally that is the left edge (scrolled right, unreads
            // behind) and the right edge (at the start, unreads ahead).
            val rootLp = (pill.parent as? ViewGroup)?.layoutParams
              as? android.widget.RelativeLayout.LayoutParams
            val upwards = rootLp?.rules?.get(android.widget.RelativeLayout.ALIGN_TOP) != 0
            restylePillView(pill, placeAtStart = upwards)
          } else {
            restorePillView(pill)
          }
        } catch (e: Exception) {
          Log.e(TAG, "Failed to restyle unreads pill", e)
        }
      }
    }
  }

  /** Applies or reverts the transformation for the guild list under [root]. */
  fun setEnabled(root: View, enabledNow: Boolean) {
    val recycler = root.findViewById<RecyclerView>(guildListResId) ?: return
    if (enabledNow) {
      if (!applyToRecycler(recycler)) {
        scheduleApplyRetry(recycler)
      }
    } else {
      revertRecycler(recycler)
    }
  }

  /** Reverts every guilds container that is currently transformed. */
  fun revertAll() {
    for (container in states.keys.toList()) {
      val recycler = findRecycler(container) ?: continue
      revertRecycler(recycler)
    }
  }

  private fun findRecycler(containerView: View): RecyclerView? {
    if (containerView is RecyclerView) return containerView
    if (containerView !is ViewGroup) return null
    for (i in 0 until containerView.childCount) {
      findRecycler(containerView.getChildAt(i))?.let { return it }
    }
    return null
  }

  private fun setOrientation(recycler: RecyclerView, horizontal: Boolean) {
    val layoutManager = recycler.layoutManager as? LinearLayoutManager ?: return
    val orientation = if (horizontal) LinearLayoutManager.HORIZONTAL else LinearLayoutManager.VERTICAL
    if (layoutManager.orientation != orientation) {
      layoutManager.orientation = orientation
      // Drop stale decoration frames (folder capsules are axis-specific).
      recycler.invalidateItemDecorations()
    }
  }

  // Touches starting on the strip belong to the guild list alone: forbid
  // every ancestor (panels layout, tabs host) from intercepting them, so
  // horizontal guild scrolling never swipes the chat drawer/composer.
  // The disallow must target the parent chain, NOT the RecyclerView
  // itself: RecyclerView is a ViewGroup, so calling it on the RecyclerView
  // sets its own disallow-intercept flag and it can never intercept MOVE
  // itself, which breaks scrolling entirely. The listener never
  // intercepts; RecyclerView handles the stream.
  private class StripSwipeListener : RecyclerView.OnItemTouchListener {
    override fun onInterceptTouchEvent(rv: RecyclerView, event: MotionEvent): Boolean {
      if (event.actionMasked == MotionEvent.ACTION_DOWN) {
        disallowAncestorIntercept(rv)
      }
      return false
    }

    override fun onTouchEvent(rv: RecyclerView, event: MotionEvent) {
      if (event.actionMasked == MotionEvent.ACTION_DOWN) {
        disallowAncestorIntercept(rv)
      }
    }

    override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
      // Never intercept: the list itself keeps handling the gesture stream.
    }

    private fun disallowAncestorIntercept(rv: RecyclerView) {
      rv.parent?.requestDisallowInterceptTouchEvent(true)
    }
  }

  private fun designBottomNavMarginPx(recycler: RecyclerView): Int {
    val resId = bottomNavHeightDimen
    return if (resId != 0) {
      recycler.resources.getDimensionPixelSize(resId)
    } else {
      DimenUtils.dpToPx(56)
    }
  }

  // The strip is anchored to the parent bottom with a bottom margin equal
  // to the footer's laid-out height, so its bottom edge sits exactly on
  // the footer's top edge. Re-synced on every footer layout change: the
  // footer measures 0 before its first layout, then reaches its real
  // height (wrap_content + system inset padding).
  private fun syncNavMargin(container: View, footerView: View?) {
    val height = footerView?.measuredHeight ?: 0
    if (height <= 0) return
    val current = container.layoutParams as? ConstraintLayout.LayoutParams ?: return
    if (current.bottomMargin != height) {
      current.bottomMargin = height
      container.layoutParams = current
    }
  }

  // The footer by id when resolvable, otherwise by type: an id lookup
  // failure must not silently fall back to a guessed design height.
  private fun findFooterView(tabsHost: ViewGroup): View? {
    if (bottomNavResId != 0) {
      tabsHost.findViewById<View>(bottomNavResId)?.let { return it }
    }
    return findDescendantFooter(tabsHost)
  }

  private fun findDescendantFooter(group: ViewGroup): View? {
    for (i in 0 until group.childCount) {
      val child = group.getChildAt(i)
      if (child is TabsHostBottomNavigationView) return child
      if (child is ViewGroup) {
        findDescendantFooter(child)?.let { return it }
      }
    }
    return null
  }

  private fun stripHeightPx(recycler: RecyclerView): Int {
    val resId = guildListSizeDimen
    return if (resId != 0) {
      recycler.resources.getDimensionPixelSize(resId)
    } else {
      DimenUtils.dpToPx(72)
    }
  }

  private fun applyToRecycler(recycler: RecyclerView): Boolean {
    val fragRoot = recycler.parent as? ViewGroup ?: run {
      Log.e(TAG, "applyToRecycler: fragRoot is null")
      return false
    }
    val container = fragRoot.parent as? ViewGroup ?: run {
      Log.e(TAG, "applyToRecycler: container is null")
      return false
    }
    val layoutManager = recycler.layoutManager as? LinearLayoutManager ?: run {
      Log.e(TAG, "applyToRecycler: layoutManager is null or not LinearLayoutManager")
      return false
    }

    if (states.containsKey(container)) {
      setOrientation(recycler, true)
      // Retained across recreation (theme/account switch): Discord may
      // have reset visibility; re-assert from the applied gate state.
      container.visibility = if (stripVisibleNow) View.VISIBLE else View.GONE
      states[container]?.let { applyPanelCompensation(it) }
      recycler.requestLayout()
      return true
    }

    val oldParent = container.parent as? ViewGroup ?: run {
      Log.e(TAG, "applyToRecycler: oldParent is null")
      return false
    }

    Log.d(
      TAG,
      "applyToRecycler: recycler=${recycler.id} fragRoot=${fragRoot.id} container=${container.id} " +
        "oldParent=${oldParent.id} oldParentClass=${oldParent.javaClass.simpleName} " +
        "tabsHostResId=$tabsHostResId bottomNavResId=$bottomNavResId guildListResId=$guildListResId",
    )

    // Find tabsHost by walking up ALL ancestors and checking if any ConstraintLayout
    // ancestor has a TabsHostBottomNavigationView (footer) descendant.
    var tabsHost: ConstraintLayout? = null
    var ancestor: View? = oldParent
    var depth = 0
    while (ancestor != null && depth < 50) {
      if (ancestor is ConstraintLayout) {
        val footer = findFooterView(ancestor)
        if (footer != null) {
          tabsHost = ancestor
          Log.d(TAG, "applyToRecycler: tabsHost found at depth $depth, id=${ancestor.id}, footerId=${footer.id}")
          break
        }
      }
      ancestor = (ancestor.parent as? View)
      depth++
    }

    if (tabsHost == null) {
      Log.e(TAG, "applyToRecycler: tabsHost NOT found after walking $depth ancestors")
      // Fallback: try findAncestorOfType<ConstraintLayout> directly on oldParent
      val fallback = findAncestorOfType<ConstraintLayout>(oldParent)
      if (fallback != null) {
        val footer = findFooterView(fallback)
        if (footer != null) {
          tabsHost = fallback
          Log.d(TAG, "applyToRecycler: tabsHost found via findAncestorOfType fallback, footerId=${footer.id}")
        } else {
          Log.e(TAG, "applyToRecycler: fallback tabsHost id=${fallback.id} found but no footer inside")
        }
      }
      if (tabsHost == null) return false
    }

    val footerView = findFooterView(tabsHost)
    Log.d(
      TAG,
      "applyToRecycler: tabsHostId=${tabsHost.id} footerFound=${footerView != null} " +
        "footerId=${footerView?.id} footerClass=${footerView?.javaClass?.simpleName}",
    )

    val stripPx = stripHeightPx(recycler)
    val panelLayout = oldParent.parent as? OverlappingPanelsLayout
    // oldParent IS the left panel root: widget_home_panel_left.xml declares
    // no view id (the include in widget_home.xml assigns @id/panel_left),
    // so it cannot be found by a "widget_home_panel_left" id lookup.
    val panelLeft = if (panelLayout != null) oldParent else null
    val centerChat = if (centerChatResId != 0) tabsHost.findViewById<View>(centerChatResId) else null
    val centerPanel = if (panelCenterResId != 0) {
      panelLayout?.findViewById<View>(panelCenterResId)
    } else {
      null
    }
    val endPanel = if (panelRightResId != 0) {
      panelLayout?.findViewById<View>(panelRightResId)
    } else {
      null
    }
    Log.d(
      TAG,
      "applyToRecycler: panels left=${panelLeft?.id} center=${centerPanel?.id} " +
        "right=${endPanel?.id} layout=${panelLayout?.javaClass?.simpleName}",
    )

    val state = SavedState(
      container = container,
      originalParent = oldParent,
      originalParams = container.layoutParams,
      originalIndex = oldParent.indexOfChild(container),
      fragRootWidth = fragRoot.layoutParams?.width ?: ViewGroup.LayoutParams.WRAP_CONTENT,
      fragRootHeight = fragRoot.layoutParams?.height ?: ViewGroup.LayoutParams.MATCH_PARENT,
      recyclerWidth = recycler.layoutParams?.width ?: ViewGroup.LayoutParams.WRAP_CONTENT,
      recyclerHeight = recycler.layoutParams?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT,
      containerBackground = container.background,
      panelLeft = panelLeft,
      panelLeftBottomMargin = (panelLeft?.layoutParams as? ViewGroup.MarginLayoutParams)
        ?.bottomMargin ?: 0,
      panelLeftPaddingBottom = panelLeft?.paddingBottom ?: 0,
      centerChat = centerChat,
      centerChatPaddingBottom = centerChat?.paddingBottom ?: 0,
      containerVisibility = container.visibility,
      panelLayout = panelLayout,
      endPanel = endPanel,
      endPanelBottomMargin = (endPanel?.layoutParams as? ViewGroup.MarginLayoutParams)
        ?.bottomMargin ?: 0,
      endPanelPaddingBottom = endPanel?.paddingBottom ?: 0,
      centerPanel = centerPanel,
      stripPx = stripPx,
      footerView = footerView,
    )
    states[container] = state
    // Drop the saved state when the hierarchy is detached for good
    // (activity recreation): SavedState references the container
    // hierarchy, so without this each theme/account refresh would leak
    // one full dead hierarchy through the states map. Removal is delayed
    // 1s and cancelled on reattach: retained-view recreations detach and
    // reattach the same hierarchy, and dropping state in between would
    // force a bogus re-apply onto the already-transformed hierarchy.
    val detachCleanup = Runnable { states.remove(container) }
    state.detachCleanupRunnable = detachCleanup
    val detachListener = object : View.OnAttachStateChangeListener {
      override fun onViewAttachedToWindow(v: View) {
        container.removeCallbacks(detachCleanup)
      }

      override fun onViewDetachedFromWindow(v: View) {
        container.postDelayed(detachCleanup, 1000)
      }
    }
    state.detachListener = detachListener
    container.addOnAttachStateChangeListener(detachListener)

    setOrientation(recycler, true)

    state.fragRootClipChildren = fragRoot.clipChildren
    state.recyclerClipChildren = recycler.clipChildren
    fragRoot.clipChildren = false
    recycler.clipChildren = false
    state.containerClipChildren = container.clipChildren
    container.clipChildren = false

    // Neutralize runtime inset offsets (see SavedState): zero the fragment
    // root padding entirely, rotate the RecyclerView's vertical padding to
    // the horizontal axis (mirroring Discord's own Horiz guilds style,
    // which puts guild_item_spacing on left/right), zero its vertical
    // margins, and stop window insets from re-applying padding.
    state.fragRootPadding = intArrayOf(
      fragRoot.paddingLeft, fragRoot.paddingTop, fragRoot.paddingRight, fragRoot.paddingBottom,
    )
    state.fragRootFitsSystemWindows = fragRoot.fitsSystemWindows
    state.recyclerPadding = intArrayOf(
      recycler.paddingLeft, recycler.paddingTop, recycler.paddingRight, recycler.paddingBottom,
    )
    state.recyclerFitsSystemWindows = recycler.fitsSystemWindows
    (recycler.layoutParams as? ViewGroup.MarginLayoutParams)?.let { mp ->
      state.recyclerMargins = intArrayOf(mp.leftMargin, mp.topMargin, mp.rightMargin, mp.bottomMargin)
    }
    Log.d(
      TAG,
      "applyToRecycler: fragPad=${state.fragRootPadding.joinToString()} " +
        "recPad=${state.recyclerPadding.joinToString()} " +
        "recMargins=${state.recyclerMargins.joinToString()} " +
        "fragFits=${state.fragRootFitsSystemWindows} recFits=${state.recyclerFitsSystemWindows}",
    )
    fragRoot.fitsSystemWindows = false
    fragRoot.setPadding(0, 0, 0, 0)
    recycler.fitsSystemWindows = false
    val recStartInset = if (state.recyclerPadding[1] > 0) {
      state.recyclerPadding[1]
    } else {
      state.recyclerPadding[0]
    }
    val recEndInset = if (state.recyclerPadding[3] > 0) {
      state.recyclerPadding[3]
    } else {
      state.recyclerPadding[2]
    }
    recycler.setPadding(recStartInset, 0, recEndInset, 0)
    (recycler.layoutParams as? ViewGroup.MarginLayoutParams)?.let { mp ->
      if (mp.topMargin != 0 || mp.bottomMargin != 0) {
        mp.topMargin = 0
        mp.bottomMargin = 0
        recycler.layoutParams = mp
      }
    }
    fragRoot.layoutParams?.let { params ->
      params.width = ViewGroup.LayoutParams.MATCH_PARENT
      params.height = stripPx
      fragRoot.layoutParams = params
    }
    recycler.layoutParams?.let { params ->
      params.width = ViewGroup.LayoutParams.MATCH_PARENT
      params.height = stripPx
      recycler.layoutParams = params
    }
    container.background = ColorDrawable(resolveThemeColor(recycler.context, colorBgTertiaryAttr))

    oldParent.removeView(container)

    // Hardcoded bottom margin: distance from tabsHost bottom to footer top.
    // Use bottomToTop constraint if footer has an id, otherwise bottom margin
    // computed as tabsHost height minus footer height (hardcoded design value
    // as fallback when footer.top is unavailable).
    val containerParams = ConstraintLayout.LayoutParams(0, stripPx).apply {
      startToStart = ConstraintLayout.LayoutParams.PARENT_ID
      endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
      val footerId = footerView?.id ?: -1
      if (footerId > 0) {
        bottomToTop = footerId
      } else {
        bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
        bottomMargin = designBottomNavMarginPx(recycler)
      }
    }
    // Insert just below the footer in z-order so show/hide slide
    // animations travel behind the bottom navigation bar.
    val footerIndex = footerView?.let { tabsHost.indexOfChild(it) } ?: -1
    if (footerIndex >= 0) {
      tabsHost.addView(container, footerIndex, containerParams)
    } else {
      tabsHost.addView(container, containerParams)
    }
    // Start from the last applied visibility instead of always showing:
    // during recreation (e.g. theme change) the strip must not flash
    // visible on tabs where it does not belong.
    container.visibility = if (stripVisibleNow) View.VISIBLE else View.GONE

    Log.d(
      TAG,
      "apply: stripPx=$stripPx tabsHostId=${tabsHost.id} footerFound=${footerView != null} " +
        "footerId=${footerView?.id} footerTop=${footerView?.top} footerBottom=${footerView?.bottom} " +
        "footerH=${footerView?.measuredHeight} containerAdded=${container.parent === tabsHost} " +
        "containerBottomMargin=${(containerParams as ConstraintLayout.LayoutParams).bottomMargin}",
    )

    // Post-layout fixup: after first layout, read footer.top and tabsHost.height,
    // then set bottomMargin = tabsHost.height - footer.top so strip sits flush
    // above footer. Falls back to hardcoded design height if footer.top <= 0.
    container.post {
      try {
        val actualFooterTop = footerView?.top ?: -1
        val actualTabsHostBottom = tabsHost.height
        val screenH = recycler.resources.displayMetrics.heightPixels
        val designFooterH = designBottomNavMarginPx(recycler)
        Log.d(
          TAG,
          "post-layout-enter: actualFooterTop=$actualFooterTop tabsHostH=$actualTabsHostBottom " +
            "screenH=$screenH designFooterH=$designFooterH stripPx=$stripPx",
        )
        if (actualFooterTop > 0 && actualTabsHostBottom > 0) {
          val lp = container.layoutParams as? ConstraintLayout.LayoutParams ?: return@post
          val targetBottomMargin = actualTabsHostBottom - actualFooterTop
          val currentBottom = lp.bottomToBottom
          val currentMargin = lp.bottomMargin
          Log.d(
            TAG,
            "post-layout-fixup: currentBottom=$currentBottom currentMargin=$currentMargin " +
              "targetBottomMargin=$targetBottomMargin",
          )
          if (currentBottom != ConstraintLayout.LayoutParams.PARENT_ID || currentMargin != targetBottomMargin) {
            lp.bottomToTop = ConstraintLayout.LayoutParams.UNSET
            lp.bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
            lp.bottomMargin = targetBottomMargin
            container.layoutParams = lp
            container.requestLayout()
            Log.d(
              TAG,
              "post-layout-applied: bottomMargin=$targetBottomMargin " +
                "containerBottom=${container.bottom} footerTop=$actualFooterTop",
            )
          }
        } else if (actualFooterTop <= 0 && actualTabsHostBottom > 0) {
          // Footer top not yet known: use hardcoded design footer height
          val lp = container.layoutParams as? ConstraintLayout.LayoutParams ?: return@post
          if (lp.bottomMargin != designFooterH) {
            lp.bottomToTop = ConstraintLayout.LayoutParams.UNSET
            lp.bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
            lp.bottomMargin = designFooterH
            container.layoutParams = lp
            container.requestLayout()
            Log.d(
              TAG,
              "post-layout-hardcode: bottomMargin=$designFooterH containerBottom=${container.bottom}",
            )
          }
        }
        Log.d(
          TAG,
          "post-layout-done: containerBottom=${container.bottom} footerTop=${footerView?.top} " +
            "tabsHostBottom=${tabsHost.height} stripPx=$stripPx",
        )
      } catch (e: Exception) {
        Log.e(TAG, "Failed post-layout strip fixup", e)
      }
    }

    // Panel bottom-margin compensation lives in applyPanelCompensation:
    // panels rise by the strip height while the strip is visible.

    // Re-assert exact inner heights on drift, and keep inset padding
    // neutralized (window insets can re-dispatch after reparenting).
    fun enforceStripHeights() {
      var changed = false
      if (
        fragRoot.paddingLeft != 0 || fragRoot.paddingTop != 0 ||
        fragRoot.paddingRight != 0 || fragRoot.paddingBottom != 0
      ) {
        fragRoot.setPadding(0, 0, 0, 0)
        changed = true
      }
      if (recycler.paddingTop != 0 || recycler.paddingBottom != 0) {
        recycler.setPadding(recycler.paddingLeft, 0, recycler.paddingRight, 0)
        changed = true
      }
      fragRoot.layoutParams?.let { params ->
        if (params.height != stripPx) {
          params.height = stripPx
          fragRoot.layoutParams = params
          changed = true
        }
      }
      recycler.layoutParams?.let { params ->
        if (params.height != stripPx) {
          params.height = stripPx
          recycler.layoutParams = params
          changed = true
        }
      }
      if (changed) {
        container.requestLayout()
      }
    }

    val navListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
      enforceStripHeights()
      applyPanelCompensation(state)
    }
    state.navLayoutListener = navListener
    footerView?.addOnLayoutChangeListener(navListener)
    val containerListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
      enforceStripHeights()
      try {
        val firstItem = if (recycler.childCount > 0) recycler.getChildAt(0) else null
        // Cheap numeric hash instead of building a log string on every
        // layout pass (refresh storms layout repeatedly on the main thread).
        var hash = 1469598103934665603L
        fun mix(v: Int) {
          hash = (hash xor (v.toLong() and 0xffffffffL)) * 1099511628211L
        }
        fun mixFloat(v: Float) {
          mix(java.lang.Float.floatToRawIntBits(v))
        }
        mix(container.top); mix(container.bottom); mix(container.measuredHeight)
        mix(footerView?.top ?: 0); mix(footerView?.bottom ?: 0)
        mix(footerView?.measuredHeight ?: 0)
        mixFloat(footerView?.translationY ?: 0f); mix(recycler.measuredHeight)
        mix(firstItem?.top ?: 0); mix(firstItem?.bottom ?: 0); mix(firstItem?.height ?: 0)
        mix(fragRoot.measuredHeight); mix(fragRoot.layoutParams?.height ?: 0)
        mix(recycler.layoutParams?.height ?: 0); mix(recycler.top); mix(recycler.bottom)
        mix(fragRoot.paddingTop); mix(recycler.paddingTop); mix(recycler.paddingBottom)
        mix(recycler.paddingLeft); mix(recycler.paddingRight)
        if (hash != state.layoutLogHash) {
          state.layoutLogHash = hash
          Log.d(
            TAG,
            "layout: containerTop=${container.top} containerBottom=${container.bottom} " +
              "containerH=${container.measuredHeight} footerTop=${footerView?.top} " +
              "footerBottom=${footerView?.bottom} footerH=${footerView?.measuredHeight} " +
              "footerTransY=${footerView?.translationY} recyclerH=${recycler.measuredHeight} " +
              "recyclerTop=${recycler.top} recyclerBottom=${recycler.bottom} " +
              "recyclerLP=${recycler.layoutParams?.height} " +
              "fragRootH=${fragRoot.measuredHeight} fragRootLP=${fragRoot.layoutParams?.height} " +
              "fragPadT=${fragRoot.paddingTop} recPad=${recycler.paddingLeft}," +
              "${recycler.paddingTop},${recycler.paddingRight},${recycler.paddingBottom} " +
              "recyclerTop=${recycler.top} recyclerBottom=${recycler.bottom} " +
              "firstItemTop=${firstItem?.top} firstItemBottom=${firstItem?.bottom} " +
              "firstItemH=${firstItem?.height}",
          )
        }
      } catch (e: Exception) {
        Log.e(TAG, "Failed layout diagnostic", e)
      }
    }
    state.containerLayoutListener = containerListener
    container.addOnLayoutChangeListener(containerListener)

    val itemsListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
      enforceStripHeights()
      applyPanelCompensation(state)
      // Coalesce: layout passes during refresh/animation fire constantly;
      // adjust items at most once per frame.
      if (!state.itemsAdjustPosted) {
        state.itemsAdjustPosted = true
        recycler.post {
          state.itemsAdjustPosted = false
          adjustAllVisibleItems(recycler)
        }
      }
    }
    state.itemsLayoutListener = itemsListener
    recycler.addOnLayoutChangeListener(itemsListener)
    recycler.post {
      try {
        applyPanelCompensation(state)
        adjustAllVisibleItems(recycler)
        Log.d(
          TAG,
          "applied: container=${container.measuredWidth}x${container.measuredHeight} " +
            "fragRoot=${fragRoot.measuredWidth}x${fragRoot.measuredHeight} " +
            "recycler=${recycler.measuredWidth}x${recycler.measuredHeight} " +
            "children=${recycler.childCount} items=${recycler.adapter?.itemCount} " +
            "containerVis=${container.visibility} recyclerVis=${recycler.visibility} " +
            "parent=${container.parent?.javaClass?.simpleName}",
        )
      } catch (e: Exception) {
        Log.e(TAG, "Failed post-apply item adjustment", e)
      }
    }

    val swipeListener = StripSwipeListener()
    state.stripSwipeListener = swipeListener
    recycler.addOnItemTouchListener(swipeListener)

    applyPanelCompensation(state)
    recycler.requestLayout()
    return true
  }

  // applyToRecycler can race hierarchy assembly during activity recreation
  // (account switch, theme change): parents/tabs host may not exist yet
  // when onViewBound fires, and the strip would never apply for that
  // activity instance. Retry on following frames until it applies.
  private fun scheduleApplyRetry(recycler: RecyclerView, attemptsLeft: Int = 20) {
    recycler.post {
      if (attemptsLeft <= 0 || !enabled() || isApplied(recycler)) return@post
      if (!applyToRecycler(recycler)) {
        scheduleApplyRetry(recycler, attemptsLeft - 1)
      }
    }
  }

  private fun isApplied(recycler: RecyclerView): Boolean {
    val fragRoot = recycler.parent as? ViewGroup ?: return false
    val container = fragRoot.parent as? ViewGroup ?: return false
    return states.containsKey(container)
  }

  private fun revertRecycler(recycler: RecyclerView) {
    val fragRoot = recycler.parent as? ViewGroup ?: return
    val container = fragRoot.parent as? ViewGroup ?: return
    val state = states.remove(container) ?: run {
      setOrientation(recycler, false)
      return
    }

    setOrientation(recycler, false)

    state.itemsLayoutListener?.let { listener ->
      recycler.removeOnLayoutChangeListener(listener)
    }
    state.navLayoutListener?.let { listener ->
      state.footerView?.removeOnLayoutChangeListener(listener)
    }
    state.containerLayoutListener?.let { listener ->
      container.removeOnLayoutChangeListener(listener)
    }
    state.detachListener?.let { listener ->
      container.removeOnAttachStateChangeListener(listener)
    }
    state.detachCleanupRunnable?.let { container.removeCallbacks(it) }
    restoreUnreadsPills()
    state.stripSwipeListener?.let { listener ->
      recycler.removeOnItemTouchListener(listener)
    }
    container.animate().cancel()
    container.translationY = 0f
    container.visibility = state.containerVisibility

    fragRoot.layoutParams?.let { params ->
      params.width = state.fragRootWidth
      params.height = state.fragRootHeight
      fragRoot.layoutParams = params
    }
    recycler.layoutParams?.let { params ->
      params.width = state.recyclerWidth
      params.height = state.recyclerHeight
      recycler.layoutParams = params
    }
    fragRoot.clipChildren = state.fragRootClipChildren
    recycler.clipChildren = state.recyclerClipChildren
    container.clipChildren = state.containerClipChildren
    fragRoot.setPadding(
      state.fragRootPadding[0], state.fragRootPadding[1],
      state.fragRootPadding[2], state.fragRootPadding[3],
    )
    fragRoot.fitsSystemWindows = state.fragRootFitsSystemWindows
    recycler.setPadding(
      state.recyclerPadding[0], state.recyclerPadding[1],
      state.recyclerPadding[2], state.recyclerPadding[3],
    )
    recycler.fitsSystemWindows = state.recyclerFitsSystemWindows
    (recycler.layoutParams as? ViewGroup.MarginLayoutParams)?.let { mp ->
      mp.setMargins(
        state.recyclerMargins[0], state.recyclerMargins[1],
        state.recyclerMargins[2], state.recyclerMargins[3],
      )
      recycler.layoutParams = mp
    }
    container.background = state.containerBackground

    state.panelLeft?.let { panel ->
      val params = panel.layoutParams as? ViewGroup.MarginLayoutParams ?: return@let
      params.bottomMargin = state.panelLeftBottomMargin
      panel.layoutParams = params
    }
    state.endPanel?.let { panel ->
      val params = panel.layoutParams as? ViewGroup.MarginLayoutParams ?: return@let
      params.bottomMargin = state.endPanelBottomMargin
      panel.layoutParams = params
    }
    state.panelLeft?.let { panel ->
      panel.setPadding(
        panel.paddingLeft, panel.paddingTop, panel.paddingRight,
        state.panelLeftPaddingBottom,
      )
    }
    state.endPanel?.let { panel ->
      panel.setPadding(
        panel.paddingLeft, panel.paddingTop, panel.paddingRight,
        state.endPanelPaddingBottom,
      )
    }
    for ((list, originalPadding) in state.centerListPaddings) {
      list.setPadding(list.paddingLeft, list.paddingTop, list.paddingRight, originalPadding)
    }
    state.centerListPaddings.clear()
    state.centerChat?.let { chat ->
      chat.setPadding(
        chat.paddingLeft,
        chat.paddingTop,
        chat.paddingRight,
        state.centerChatPaddingBottom,
      )
    }

    (container.parent as? ViewGroup)?.removeView(container)
    val index = state.originalIndex.coerceIn(0, state.originalParent.childCount)
    if (state.originalParams != null) {
      state.originalParent.addView(container, index, state.originalParams)
    } else {
      state.originalParent.addView(container, index)
    }

    recycler.requestLayout()
  }

  // Turn the guilds unreads pill (NEW ←/→) into a vertical bar spanning
  // the full height of the strip at the edge the unread items are on:
  // the left edge when the list is scrolled right (unreads behind,
  // Discord's upwards indicator) and the right edge at the start
  // (unreads ahead, downwards indicator) — the horizontal mirror of the
  // stock top/bottom pill of the vertical lists. The pill background is
  // a RelativeLayout inside the stub's FrameLayout root; Discord
  // repositions that root on every update with RelativeLayout rules
  // relative to the recycler, so the root is resized here to a narrow
  // full-height strip at the matching parent edge and the text is
  // rotated to read along it (Discord's up/down arrow compound drawable
  // then points left/right). The root keeps Discord's click listener,
  // now covering only the narrow strip.
  private fun restylePillView(pill: View, placeAtStart: Boolean) {
    val root = pill.parent as? ViewGroup ?: return
    val params = pill.layoutParams as? FrameLayout.LayoutParams ?: return
    val text = if (unreadsTextResId != 0) {
      pill.findViewById<View>(unreadsTextResId) as? TextView
    } else {
      null
    } ?: return
    val textParams = text.layoutParams as? android.widget.RelativeLayout.LayoutParams ?: return
    val rootLp = root.layoutParams ?: return
    val rootRelative = rootLp as? android.widget.RelativeLayout.LayoutParams ?: return
    val rootMargins = rootLp as? ViewGroup.MarginLayoutParams

    originalPillParams.getOrPut(pill) {
      val origDrawables = text.compoundDrawables
      val origArrowIndex = when {
        origDrawables.getOrNull(3) != null -> 3
        origDrawables.getOrNull(1) != null -> 1
        else -> -1
      }
      PillOriginal(
        pillWidth = params.width,
        pillHeight = params.height,
        pillGravity = params.gravity,
        pillLeftMargin = params.leftMargin,
        pillTopMargin = params.topMargin,
        pillRightMargin = params.rightMargin,
        pillBottomMargin = params.bottomMargin,
        rootWidth = rootLp.width,
        rootHeight = rootLp.height,
        rootGravity = -1,
        rootAnchorGravity = -1,
        rootRules = rootRelative.rules.clone(),
        rootLeftMargin = rootMargins?.leftMargin ?: 0,
        rootTopMargin = rootMargins?.topMargin ?: 0,
        rootRightMargin = rootMargins?.rightMargin ?: 0,
        rootBottomMargin = rootMargins?.bottomMargin ?: 0,
        textRotation = text.rotation,
        textWidth = textParams.width,
        textHeight = textParams.height,
        pillPaddingLeft = pill.paddingLeft,
        pillPaddingTop = pill.paddingTop,
        pillPaddingRight = pill.paddingRight,
        pillPaddingBottom = pill.paddingBottom,
        textGravity = text.gravity,
        textDrawablePadding = text.compoundDrawablePadding,
        textArrowDrawable = if (origArrowIndex >= 0) {
          origDrawables[origArrowIndex]
        } else {
          null
        },
        textArrowIndex = origArrowIndex,
        textSizePx = text.textSize,
      )
    }

    // Stock pill proportions rotated: ~30dp thick (its native height)
    // by ~64dp long (its native text+arrow length, via end margins).
    val pillWidthPx = DimenUtils.dpToPx(30)
    val rootWidthPx = pillWidthPx + DimenUtils.dpToPx(6)
    val sideMarginPx = (rootWidthPx - pillWidthPx) / 2
    // val sideMarginPx = 0

    // Root: narrow full-height strip at the start (left) or end (right)
    // edge of the guilds list root.
    val sideVerb = if (placeAtStart) {
      android.widget.RelativeLayout.ALIGN_PARENT_START
    } else {
      android.widget.RelativeLayout.ALIGN_PARENT_END
    }
    val otherVerb = if (placeAtStart) {
      android.widget.RelativeLayout.ALIGN_PARENT_END
    } else {
      android.widget.RelativeLayout.ALIGN_PARENT_START
    }
    val rules = rootRelative.rules
    // Sticky DM compensation: the start-edge pill sits beside the pinned
    // DM button (after its zone) instead of covering it.
    val startOffsetPx = if (placeAtStart && StickyDms.isEnabled()) {
      StickyDms.pinnedExtentPx
    } else {
      0
    }
    val rootAlready = rootLp.width == rootWidthPx &&
      rootLp.height == ViewGroup.LayoutParams.MATCH_PARENT &&
      rootLp.marginStart == startOffsetPx &&
      rules[sideVerb] != 0 &&
      rules[otherVerb] == 0 &&
      rules[android.widget.RelativeLayout.ALIGN_PARENT_TOP] != 0
    if (!rootAlready) {
      val fresh = android.widget.RelativeLayout.LayoutParams(
        rootWidthPx,
        ViewGroup.LayoutParams.MATCH_PARENT,
      )
      fresh.addRule(sideVerb)
      fresh.addRule(android.widget.RelativeLayout.ALIGN_PARENT_TOP)
      fresh.marginStart = startOffsetPx
      root.layoutParams = fresh
    }

    // Pill background: fixed 38dp width (the verified no-clip width),
    // segmented height via end margins so widening the pill does not
    // make it span the full strip height, same edge.
    val pillGravity = (if (placeAtStart) Gravity.START else Gravity.END) or
      Gravity.CENTER_VERTICAL
    val endMarginPx = DimenUtils.dpToPx(4)
    if (
      params.width != pillWidthPx ||
      params.height != ViewGroup.LayoutParams.MATCH_PARENT ||
      params.gravity != pillGravity ||
      params.leftMargin != sideMarginPx ||
      params.topMargin != endMarginPx ||
      params.rightMargin != sideMarginPx ||
      params.bottomMargin != endMarginPx
    ) {
      params.width = pillWidthPx
      params.height = ViewGroup.LayoutParams.MATCH_PARENT
      params.gravity = pillGravity
      params.setMargins(sideMarginPx, endMarginPx, sideMarginPx, endMarginPx)
      pill.layoutParams = params
    }

    // Text reads bottom-to-top along the bar. Its laid-out width must span
    // the pill height (known only after layout) so the rotated text fits;
    // gravity is centered, the arrow glyph is dropped (below), and the
    // explicit thickness box keeps the whole "new" unclipped.
    if (
      pill.paddingLeft != 0 || pill.paddingTop != 0 ||
      pill.paddingRight != 0 || pill.paddingBottom != 0
    ) {
      pill.setPadding(0, 0, 0, 0)
    }
    if (text.gravity != Gravity.CENTER) {
      text.gravity = Gravity.CENTER
    }
    // Stock text size kept (no shrink): rotated stock proportions.
    // No arrow glyph in the horizontal bar: its tip is what clips at the
    // pill edge, and the rotated "new" text alone reads clearly. The
    // original drawable and placement are saved in PillOriginal and
    // restored verbatim on toggle-off.
    val drawables = text.compoundDrawables
    if (drawables.any { it != null }) {
      text.setCompoundDrawables(null, null, null, null)
    }
    val drawablePaddingPx = DimenUtils.dpToPx(2)
    if (text.compoundDrawablePadding != drawablePaddingPx) {
      text.compoundDrawablePadding = drawablePaddingPx
    }
    if (text.rotation != -90f) {
      text.rotation = -90f
    }
    // Thickness axis (height before rotation) equals the pill width, so
    // the TextView spans the pill's full thickness (stock's pill padding
    // is zeroed like its 3dp insets): the 16dp line (stock TextView height
    // at 14sp) centers inside the 30dp box with ~7dp slack per side.
    text.includeFontPadding = false
    val textThicknessPx = DimenUtils.dpToPx(30)
    if (textParams.height != textThicknessPx) {
      textParams.height = textThicknessPx
      text.layoutParams = textParams
    }
    // Length axis (width before rotation) = pill length, set here from
    // the fragRoot height (already laid out) instead of relying solely
    // on the post pass below, which can race first layout and leave the
    // width at wrap-content (~30dp measured instead of the pill length).
    val fragRootView = (pill.parent as? View)?.parent as? View
    val designTargetWidth = (fragRootView?.height ?: 0) - endMarginPx * 2 -
      pill.paddingTop - pill.paddingBottom
    if (designTargetWidth > 0 && textParams.width != designTargetWidth) {
      textParams.width = designTargetWidth
      text.layoutParams = textParams
    }
    pill.post {
      try {
        val lp = text.layoutParams as? android.widget.RelativeLayout.LayoutParams ?: return@post
        val targetWidth = pill.height - pill.paddingTop - pill.paddingBottom
        if (targetWidth <= 0) return@post
        if (lp.width != targetWidth) {
          lp.width = targetWidth
          text.layoutParams = lp
        }
      } catch (e: Exception) {
        Log.e(TAG, "Failed to size unreads pill", e)
      }
    }
  }

  private fun restoreUnreadsPills() {
    for (pill in originalPillParams.keys.toList()) {
      restorePillView(pill)
    }
    customPillWidthPx = 0
    customTextThicknessPx = 0
  }

  private fun restorePillView(pill: View) {
    val original = originalPillParams[pill] ?: return
    val params = pill.layoutParams as? FrameLayout.LayoutParams ?: return
    params.width = original.pillWidth
    params.height = original.pillHeight
    params.gravity = original.pillGravity
    params.setMargins(
      original.pillLeftMargin,
      original.pillTopMargin,
      original.pillRightMargin,
      original.pillBottomMargin,
    )
    pill.layoutParams = params
    pill.setPadding(
      original.pillPaddingLeft, original.pillPaddingTop,
      original.pillPaddingRight, original.pillPaddingBottom,
    )

    if (unreadsTextResId != 0) {
      val text = pill.findViewById<View>(unreadsTextResId)
      if (text != null) {
        text.rotation = original.textRotation
        (text as? TextView)?.let { textView ->
          textView.gravity = original.textGravity
          textView.setTextSize(TypedValue.COMPLEX_UNIT_PX, original.textSizePx)
          textView.includeFontPadding = true
          textView.compoundDrawablePadding = original.textDrawablePadding
          val drawables = textView.compoundDrawables
          for (index in intArrayOf(1, 3)) {
            val drawable = drawables.getOrNull(index) ?: continue
            if (drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0) {
              drawable.setBounds(0, 0, drawable.intrinsicWidth, drawable.intrinsicHeight)
            }
          }
          original.textArrowDrawable?.let { arrow ->
            if (arrow.intrinsicWidth > 0 && arrow.intrinsicHeight > 0) {
              arrow.setBounds(0, 0, arrow.intrinsicWidth, arrow.intrinsicHeight)
            }
            when (original.textArrowIndex) {
              1 -> textView.setCompoundDrawables(null, arrow, null, null)
              3 -> textView.setCompoundDrawables(null, null, null, arrow)
              else -> textView.setCompoundDrawables(null, null, null, null)
            }
          }
        }
        val lp = text.layoutParams as? android.widget.RelativeLayout.LayoutParams
        if (lp != null) {
          lp.width = original.textWidth
          lp.height = original.textHeight
          text.layoutParams = lp
        }
      }
    }

    val root = pill.parent as? ViewGroup ?: return
    val rootLp = root.layoutParams ?: return
    val isCoordinator = rootLp.javaClass.name.endsWith("CoordinatorLayout\$LayoutParams")
    if (rootLp is android.widget.RelativeLayout.LayoutParams) {
      val fresh = android.widget.RelativeLayout.LayoutParams(
        original.rootWidth,
        original.rootHeight,
      )
      original.rootRules?.let { saved -> saved.copyInto(fresh.rules) }
      fresh.setMargins(
        original.rootLeftMargin,
        original.rootTopMargin,
        original.rootRightMargin,
        original.rootBottomMargin,
      )
      root.layoutParams = fresh
    } else if (isCoordinator) {
      rootLp.width = original.rootWidth
      rootLp.height = original.rootHeight
      if (original.rootGravity >= 0) {
        setIntField(rootLp, "gravity", original.rootGravity)
      }
      if (original.rootAnchorGravity >= 0) {
        setIntField(rootLp, "anchorGravity", original.rootAnchorGravity)
      }
      (rootLp as? ViewGroup.MarginLayoutParams)?.setMargins(
        original.rootLeftMargin,
        original.rootTopMargin,
        original.rootRightMargin,
        original.rootBottomMargin,
      )
      root.layoutParams = rootLp
    }
  }

  private fun readIntField(target: Any, name: String): Int {
    return try {
      target.javaClass.getField(name).getInt(target)
    } catch (e: Exception) {
      -1
    }
  }

  private fun setIntField(target: Any, name: String, value: Int): Boolean {
    return try {
      target.javaClass.getField(name).setInt(target, value)
      true
    } catch (e: Exception) {
      false
    }
  }

  private inline fun <reified T : View> findAncestorOfType(view: View): T? {
    var current = view.parent
    while (current is View) {
      if (current is T) return current
      current = current.parent
    }
    return null
  }

  // --- Per-item adaptation -------------------------------------------------

  private fun adjustItem(holder: RecyclerView.ViewHolder, horizontal: Boolean) {
    val itemView = holder.itemView
    adjustItemSize(itemView, horizontal)
    if (horizontal) {
      // DM/Friends button: keep its avatar centered in the (now
      // full-height) item so it lines up vertically with the guild icons.
      val avatarId = when {
        friendsAvatarResId != 0 && itemView.findViewById<View>(friendsAvatarResId) != null ->
          friendsAvatarResId
        dmAvatarResId != 0 && itemView.findViewById<View>(dmAvatarResId) != null -> dmAvatarResId
        else -> 0
      }
      if (avatarId != 0) {
        val avatar = itemView.findViewById<View>(avatarId)
        val avatarParams = avatar?.layoutParams as? android.widget.RelativeLayout.LayoutParams
        if (
          avatarParams != null &&
          avatarParams.rules[android.widget.RelativeLayout.CENTER_IN_PARENT] == 0
        ) {
          avatarParams.addRule(
            android.widget.RelativeLayout.CENTER_IN_PARENT,
            android.widget.RelativeLayout.TRUE,
          )
          avatar.layoutParams = avatarParams
        }
      }
    }
    adjustDivider(itemView, horizontal, holder.itemViewType == DIVIDER_VIEW_TYPE)
    adjustIndicator(itemView.findViewById<View>(selectedResId), horizontal, isUnread = false)
    adjustIndicator(itemView.findViewById<View>(profileSelectedResId), horizontal, isUnread = false)
    adjustIndicator(itemView.findViewById<View>(unreadResId), horizontal, isUnread = true)
    if (horizontal) {
      // Stock draws the selected longbar over the unread dot (both white
      // at the same spot, so only the bar reads); in the bar the dot
      // peeks out around the bar instead. Show only one: longbar wins.
      val selectedVisible =
        (selectedResId != 0 &&
          itemView.findViewById<View>(selectedResId)?.visibility == View.VISIBLE) ||
        (profileSelectedResId != 0 &&
          itemView.findViewById<View>(profileSelectedResId)?.visibility == View.VISIBLE)
      if (selectedVisible && unreadResId != 0) {
        val unread = itemView.findViewById<View>(unreadResId)
        if (unread?.visibility == View.VISIBLE) {
          unread.visibility = View.GONE
        }
      }
    }
  }

  private fun adjustAllVisibleItems(recycler: RecyclerView) {
    if (!enabled()) return
    for (i in 0 until recycler.childCount) {
      val child = recycler.getChildAt(i)
      val holder = recycler.getChildViewHolder(child) ?: continue
      adjustItem(holder, true)
    }
  }

  private fun isFriendsOrDmItem(itemView: View): Boolean {
    return (dmAvatarResId != 0 && itemView.findViewById<View>(dmAvatarResId) != null) ||
      (friendsAvatarResId != 0 && itemView.findViewById<View>(friendsAvatarResId) != null)
  }

  private fun adjustItemSize(itemView: View, horizontal: Boolean) {
    val layoutParams = itemView.layoutParams ?: return
    val original = originalItemSizes.getOrPut(itemView) {
      Pair(layoutParams.width, layoutParams.height)
    }
    val context = itemView.context
    val listSize = if (guildListSizeDimen != 0) {
      context.resources.getDimensionPixelSize(guildListSizeDimen)
    } else {
      DimenUtils.dpToPx(72)
    }
    val itemSize = if (guildItemSizeDimen != 0) {
      context.resources.getDimensionPixelSize(guildItemSizeDimen)
    } else {
      DimenUtils.dpToPx(54)
    }
    // HideDmUsers owns the size of items it collapsed to zero;
    // resurrecting them here would undo that component (and loop with
    // their layout-time re-application).
    if (HideDmUsers.isZeroHeld(itemView)) return
    if (horizontal) {
      val isDmItem = isFriendsOrDmItem(itemView)
      val isFriendsItem = friendsAvatarResId != 0 &&
        itemView.findViewById<View>(friendsAvatarResId) != null
      val targetWidth = when {
        // DM button: force the swapped slot size regardless of the size it
        // was first seen with, so its avatar centers in the strip height.
        isDmItem -> itemSize
        original.first == listSize &&
          (original.second == itemSize || original.second == listSize) -> itemSize
        original.first == ViewGroup.LayoutParams.MATCH_PARENT -> itemSize
        else -> return
      }
      // Friends (DM) button root carries a 6dp top margin in the vertical
      // rail; zero it horizontally so the button centers in the strip.
      val marginParams = layoutParams as? ViewGroup.MarginLayoutParams
      val sizeMatches = layoutParams.width == targetWidth && layoutParams.height == listSize
      val marginMatches = !isFriendsItem || marginParams == null || marginParams.topMargin == 0
      if (sizeMatches && marginMatches) return
      layoutParams.width = targetWidth
      layoutParams.height = listSize
      if (isFriendsItem) {
        marginParams?.topMargin = 0
      }
    } else {
      val spacingPx = if (guildItemSpacingDimen != 0) {
        context.resources.getDimensionPixelSize(guildItemSpacingDimen)
      } else {
        DimenUtils.dpToPx(6)
      }
      val isFriendsItem = friendsAvatarResId != 0 &&
        itemView.findViewById<View>(friendsAvatarResId) != null
      val marginParams = layoutParams as? ViewGroup.MarginLayoutParams
      val sizeMatches = layoutParams.width == original.first &&
        layoutParams.height == original.second
      val marginMatches = !isFriendsItem || marginParams == null ||
        marginParams.topMargin == spacingPx
      if (sizeMatches && marginMatches) return
      layoutParams.width = original.first
      layoutParams.height = original.second
      if (isFriendsItem) {
        marginParams?.topMargin = spacingPx
      }
    }
    itemView.layoutParams = layoutParams
  }

  private fun adjustDivider(itemView: View, horizontal: Boolean, isDivider: Boolean) {
    // The divider item (view type 1) is a FrameLayout holding a single line:
    // 32dp x 1px horizontally in the vertical rail, rotated to a 2dp x 32dp
    // vertical line in the horizontal bar (Discord's own Horiz style).
    if (!isDivider || itemView !is ViewGroup || itemView.childCount != 1) return
    val divider = itemView.getChildAt(0)
    val params = divider.layoutParams as? ViewGroup.MarginLayoutParams ?: return
    val itemParams = itemView.layoutParams ?: return
    val original = originalItemSizes.getOrPut(itemView) {
      Pair(itemParams.width, itemParams.height)
    }
    val stripHeight = if (guildListSizeDimen != 0) {
      itemView.resources.getDimensionPixelSize(guildListSizeDimen)
    } else {
      DimenUtils.dpToPx(72)
    }
    // Already adapted: don't reassign params (would re-trigger layout forever
    // when called from the RecyclerView layout listener).
    if (
      horizontal &&
      params.width == DimenUtils.dpToPx(2) &&
      params.height == DimenUtils.dpToPx(32) &&
      itemParams.height == stripHeight &&
      itemParams.width == DimenUtils.dpToPx(10)
    ) {
      return
    }
    if (
      !horizontal &&
      params.width == DimenUtils.dpToPx(32) &&
      params.height == 1 &&
      itemParams.height == original.second &&
      itemParams.width == original.first
    ) {
      return
    }
    if (horizontal) {
      params.width = DimenUtils.dpToPx(2)
      params.height = DimenUtils.dpToPx(32)
      params.setMargins(
        DimenUtils.dpToPx(4),
        0,
        DimenUtils.dpToPx(4),
        0,
      )
      // Full strip height so the centered line sits mid-bar, not at its
      // top; narrow width (2dp line + 4dp margins each side) so the item
      // does not leave a listSize-wide void in the horizontal bar.
      itemParams.width = DimenUtils.dpToPx(10)
      itemParams.height = if (guildListSizeDimen != 0) {
        itemView.resources.getDimensionPixelSize(guildListSizeDimen)
      } else {
        DimenUtils.dpToPx(72)
      }
    } else {
      params.width = DimenUtils.dpToPx(32)
      params.height = 1
      params.setMargins(
        0,
        DimenUtils.dpToPx(4),
        0,
        DimenUtils.dpToPx(4),
      )
      itemParams.width = original.first
      itemParams.height = original.second
    }
    divider.layoutParams = params
    itemView.layoutParams = itemParams
  }

  private fun adjustIndicator(view: View?, horizontal: Boolean, isUnread: Boolean) {
    if (view == null) return
    val oldParams = view.layoutParams as? android.widget.RelativeLayout.LayoutParams ?: return

    // Already adapted for this orientation: skip (avoids layout loops when
    // called from the RecyclerView layout listener). Parent-rule verbs are
    // their own indexes into the rules array.
    val rules = oldParams.rules
    val alreadyHorizontal = rules[android.widget.RelativeLayout.ALIGN_PARENT_BOTTOM] != 0 &&
      rules[android.widget.RelativeLayout.CENTER_HORIZONTAL] != 0
    val alreadyVertical = rules[android.widget.RelativeLayout.ALIGN_PARENT_START] != 0 &&
      rules[android.widget.RelativeLayout.CENTER_VERTICAL] != 0
    if (horizontal && alreadyHorizontal && (isUnread || (oldParams.width == DimenUtils.dpToPx(34) && oldParams.height == DimenUtils.dpToPx(4)))) {
      return
    }
    if (!horizontal && alreadyVertical && (isUnread || (oldParams.width == DimenUtils.dpToPx(4) && oldParams.height == DimenUtils.dpToPx(34)))) {
      return
    }

    // addRule(verb, boolean) is not in the public SDK, so build fresh params
    // carrying only the wanted rules and copy the margins over.
    val width: Int
    val height: Int
    if (isUnread) {
      if (view is ImageView) {
        val resId = if (horizontal) unreadHorizDrawable else unreadVertDrawable
        if (resId != 0) {
          view.setImageResource(resId)
        }
      }
      width = oldParams.width
      height = oldParams.height
    } else if (horizontal) {
      width = DimenUtils.dpToPx(34)
      height = DimenUtils.dpToPx(4)
      applySelectedDrawable(view, selectedHorizDrawable)
    } else {
      // 4.5dp is fractional; truncating dpToPx(4) keeps the restore stable.
      width = DimenUtils.dpToPx(4)
      height = DimenUtils.dpToPx(34)
      if (view is ImageView) {
        applySelectedDrawable(view, selectedVertDrawable)
      } else {
        // Plain Views (folder items) ignore the vertical style's src, so
        // they originally have no background; restore that exactly.
        view.background = null
      }
    }

    val params = android.widget.RelativeLayout.LayoutParams(width, height).apply {
      leftMargin = oldParams.leftMargin
      topMargin = oldParams.topMargin
      rightMargin = oldParams.rightMargin
      bottomMargin = oldParams.bottomMargin
      marginStart = oldParams.marginStart
      marginEnd = oldParams.marginEnd
      if (horizontal) {
        addRule(android.widget.RelativeLayout.ALIGN_PARENT_BOTTOM)
        addRule(android.widget.RelativeLayout.CENTER_HORIZONTAL)
      } else {
        addRule(android.widget.RelativeLayout.ALIGN_PARENT_START)
        addRule(android.widget.RelativeLayout.CENTER_VERTICAL)
      }
    }
    view.layoutParams = params
  }

  private fun applySelectedDrawable(view: View, resId: Int) {
    if (resId == 0) return
    if (view is ImageView) {
      view.setImageResource(resId)
    } else {
      view.setBackgroundResource(resId)
    }
  }

  // --- Folder decoration (horizontal mirror of FolderItemDecoration) -------

  private const val EXTRA_PADDING_PX = 200

  private fun drawHorizontalFolderDecoration(
    canvas: Canvas,
    parent: RecyclerView,
    decoration: FolderItemDecoration,
  ) {
    if (parent.childCount < 1) return
    val drawableNoChildren = drawableField(decoration, "drawableNoChildren")
    val tintableDrawableNoChildren = drawableField(decoration, "tintableDrawableNoChildren")
    val drawableWithChildren = drawableField(decoration, "drawableWithChildren")
    val halfSize = intField(decoration, "halfSize")

    val childCount = parent.childCount
    var index = drawInitialFolderHorizontal(
      canvas,
      parent,
      drawableWithChildren,
      halfSize,
    )
    while (index < childCount) {
      val child = parent.getChildAt(index)
      val holder = parent.getChildViewHolder(child)
      if (holder is GuildListViewHolder.FolderViewHolder && holder.shouldDrawDecoration()) {
        val centerX = (child.left + child.right) / 2
        val centerY = (child.top + child.bottom) / 2
        val numChildren = holder.numChildren
        if (numChildren == 0) {
          val drawable = holder.color?.let { color ->
            DrawableCompat.setTint(tintableDrawableNoChildren, color)
            tintableDrawableNoChildren
          } ?: drawableNoChildren
          drawable.setBounds(centerX - halfSize, centerY - halfSize, centerX + halfSize, centerY + halfSize)
          drawable.draw(canvas)
        } else {
          // Draw in stock vertical orientation rotated -90°: the pocket's
          // rounded end (stock bottom) faces right over the children and
          // the folder-icon side (stock top) faces left, with corner
          // radii oriented exactly like the vertical rail.
          val saveCount = canvas.save()
          canvas.translate(centerX.toFloat(), centerY.toFloat())
          canvas.rotate(-90f)
          drawableWithChildren.setBounds(
            -halfSize, -halfSize,
            halfSize, child.width * numChildren + halfSize,
          )
          drawableWithChildren.draw(canvas)
          canvas.restoreToCount(saveCount)
        }
      }
      if (
        holder is GuildListViewHolder.GuildViewHolder &&
        holder.isTargetedForFolderCreation()
      ) {
        val centerX = (child.left + child.right) / 2
        val centerY = (child.top + child.bottom) / 2
        drawableNoChildren.setBounds(
          centerX - halfSize,
          centerY - halfSize,
          centerX + halfSize,
          centerY + halfSize,
        )
        drawableNoChildren.draw(canvas)
      }
      index++
    }
  }

  private fun drawInitialFolderHorizontal(
    canvas: Canvas,
    parent: RecyclerView,
    drawableWithChildren: Drawable,
    halfSize: Int,
  ): Int {
    var count = 0
    val firstChild = parent.getChildAt(0) ?: return 0
    val firstHolder = parent.getChildViewHolder(firstChild)
    if (firstHolder is GuildListViewHolder.GuildViewHolder) {
      val folderId = firstHolder.folderId
      if (folderId != null) {
        count = 1
        var sameFolder = true
        while (sameFolder && count < parent.childCount) {
          val holder = parent.getChildViewHolder(parent.getChildAt(count))
          if (holder is GuildListViewHolder.GuildViewHolder && holder.folderId == folderId) {
            count++
          } else {
            sameFolder = false
          }
        }
      }
    }
    if (count > 0) {
      val centerX = (firstChild.left + firstChild.right) / 2
      val centerY = (firstChild.top + firstChild.bottom) / 2
      val allConsumed = parent.childCount == count
      val lastHolder = parent.getChildViewHolder(parent.getChildAt(parent.childCount - 1))
      val extra = if (
        allConsumed &&
        lastHolder is GuildListViewHolder.GuildViewHolder &&
        lastHolder.isLastGuildInFolder() == java.lang.Boolean.FALSE
      ) {
        EXTRA_PADDING_PX
      } else {
        0
      }
      // Same rotated-space drawing as the folder-group case (stock
      // vertical bounds relative to the first child's center).
      val saveCount = canvas.save()
      canvas.translate(centerX.toFloat(), centerY.toFloat())
      canvas.rotate(-90f)
      drawableWithChildren.setBounds(
        -halfSize, -halfSize - EXTRA_PADDING_PX,
        halfSize, (count - 1) * firstChild.width + halfSize + extra,
      )
      drawableWithChildren.draw(canvas)
      canvas.restoreToCount(saveCount)
    }
    return count
  }

  private fun resolveThemeColor(context: Context, attrResId: Int): Int {
    if (attrResId == 0) return android.graphics.Color.TRANSPARENT
    val typedValue = TypedValue()
    if (!context.theme.resolveAttribute(attrResId, typedValue, true)) {
      return android.graphics.Color.TRANSPARENT
    }
    return if (typedValue.resourceId != 0) {
      ContextCompat.getColor(context, typedValue.resourceId)
    } else {
      typedValue.data
    }
  }

  private fun drawableField(target: Any, name: String): Drawable {
    val field = target.javaClass.getDeclaredField(name)
    field.isAccessible = true
    return field.get(target) as Drawable
  }

  private fun intField(target: Any, name: String): Int {
    val field = target.javaClass.getDeclaredField(name)
    field.isAccessible = true
    return field.getInt(target)
  }
}
