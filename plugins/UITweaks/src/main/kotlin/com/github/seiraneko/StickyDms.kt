package com.github.seiraneko

import android.graphics.drawable.Drawable
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.RelativeLayout
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.aliucord.Utils
import com.aliucord.api.PatcherAPI
import com.aliucord.api.SettingsAPI
import com.aliucord.patcher.*
import com.aliucord.utils.DimenUtils
import com.discord.widgets.guilds.list.GuildListViewHolder
import com.discord.widgets.guilds.list.WidgetGuildListAdapter
import com.discord.widgets.guilds.list.WidgetGuildsList
import java.util.Collections
import java.util.WeakHashMap

/**
 * Pins the DM button (and, when there are no DM user items, the divider
 * after it) at the start of the guild rail/strip so it never scrolls
 * away. Works in both the stock vertical rail and the horizontal bar
 * from HorizontalGuilds.
 *
 * Mechanism: the real first item(s) are made INVISIBLE inside the
 * RecyclerView — their layout slots are preserved exactly, so the next
 * item starts right after the pinned zone with no overlap and no extra
 * scrollable space. Faithful replicas — avatar wrap background/tint,
 * avatar drawable/tint, selected-indicator params/visibility copied
 * from the real views at bind time, opaque root background copied from
 * the guilds ancestry so scrolled content slides underneath
 * invisibly — are overlaid in that zone. Replica clicks delegate to
 * the real item. The divider only pins while the adapter holds no
 * PrivateChannelItem (DM user) entries; once one exists it scrolls
 * with the users.
 */
object StickyDms {
  private const val TAG = "UITweaks"

  const val KEY_STICKY_DMS = "sticky_dms_button"

  const val TAG_DM_REPLICA = "uitweaks_sticky_dm"
  const val TAG_DM_WRAP = "uitweaks_sticky_dm_wrap"
  const val TAG_DM_AVATAR = "uitweaks_sticky_dm_avatar"
  const val TAG_DM_SELECTED = "uitweaks_sticky_dm_selected"
  const val TAG_DIVIDER_REPLICA = "uitweaks_sticky_divider"
  const val TAG_DIVIDER_LINE = "uitweaks_sticky_divider_line"

  @Volatile private var prefs: SettingsAPI? = null

  // Snapshot taken at register(): the setting requires a restart to apply.
  @Volatile private var enabledSnapshot = false

  // Total pinned extent along the scroll axis (DM button + divider when
  // pinned), published for HorizontalGuilds' pill compensation: the
  // start-edge unreads pill shifts by this much so it sits beside/below
  // the pinned DM button instead of covering it. 0 while inactive.
  internal var pinnedExtentPx = 0

  internal fun isEnabled(): Boolean = enabled()

  private val guildListResId by lazy { Utils.getResId("guild_list", "id") }
  private val friendsAvatarResId by lazy { Utils.getResId("guilds_item_profile_avatar", "id") }
  private val friendsWrapResId by lazy { Utils.getResId("guilds_item_profile_avatar_wrap", "id") }
  private val friendsSelectedResId by lazy { Utils.getResId("guilds_item_profile_selected", "id") }
  private val guildListSizeDimen by lazy { Utils.getResId("guild_list_size", "dimen") }
  private val guildItemSizeDimen by lazy { Utils.getResId("guild_item_size", "dimen") }
  private val unreadsBgResId by lazy { Utils.getResId("channels_list_unreads_background", "id") }

  private class StickyState {
    var replicaDm: ViewGroup? = null
    var replicaDivider: ViewGroup? = null
    var hiddenViews: MutableSet<View> =
      Collections.newSetFromMap(WeakHashMap<View, Boolean>())
    var lastStickyCount = -1
    var lastFriendSelectedVisibility = -1
    var lastRealFriendsItem: View? = null
    var lastFriendsLeftMargin = 0
    var lastFriendsTopMargin = 0
    var lastDmWidth = 0
    var lastDmHeight = 0
    var lastDividerLeftMargin = 0
    var lastDividerTopMargin = 0
    var lastDividerWidth = 0
    var lastDividerHeight = 0
    var originalPillTopMargins: WeakHashMap<View, Int> = WeakHashMap()
    var observedAdapter: RecyclerView.Adapter<*>? = null
    var dataObserver: RecyclerView.AdapterDataObserver? = null
    var scrollListener: RecyclerView.OnScrollListener? = null
    var lastScrollSyncMs = 0L
  }

  private val states = WeakHashMap<RecyclerView, StickyState>()

  private fun enabled(): Boolean {
    return enabledSnapshot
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
    enabledSnapshot = pluginPrefs.getBool(KEY_STICKY_DMS, false)

    safePatch("stickySetup") {
      patcher.after<WidgetGuildsList>("setupRecycler") { param ->
        val fragment = param.thisObject as? Fragment ?: return@after
        val recycler = fragment.view?.findViewById<RecyclerView>(guildListResId) ?: return@after
        recycler.post { sync(recycler) }
      }
    }

    safePatch("stickyBind") {
      patcher.after<WidgetGuildListAdapter>(
        "onBindViewHolder",
        GuildListViewHolder::class.java,
        Int::class.java,
      ) { param ->
        val holder = param.args[0] as? RecyclerView.ViewHolder ?: return@after
        // onBindViewHolder runs before the item view is attached, so
        // holder.itemView.parent is still null here; defer until layout
        // attaches it (queued runnables on a detached view run on attach).
        val itemView = holder.itemView
        itemView.post {
          val recycler = itemView.parent as? RecyclerView ?: return@post
          sync(recycler, holder)
        }
      }
    }
  }

  /** Applies or removes the pinning for the guild list under [root]. */
  fun setEnabled(root: View, enabledNow: Boolean) {
    val recycler = root.findViewById<RecyclerView>(guildListResId) ?: return
    if (enabledNow) {
      sync(recycler)
    } else {
      cleanup(recycler)
    }
  }

  /** Removes pinning everywhere it was applied. */
  fun revertAll() {
    for (recycler in states.keys.toList()) {
      cleanup(recycler)
    }
  }

  private fun sync(recycler: RecyclerView, boundHolder: RecyclerView.ViewHolder? = null) {
    try {
      if (!enabled()) {
        cleanup(recycler)
        return
      }
      val lm = recycler.layoutManager as? LinearLayoutManager ?: return
      val horizontal = lm.orientation == LinearLayoutManager.HORIZONTAL
      val state = states.getOrPut(recycler) { StickyState() }
      registerResyncTriggers(recycler, state)

      val items = adapterItems(recycler)
      val firstIsFriends = items.firstOrNull()?.javaClass?.simpleName == "FriendsItem"
      if (!firstIsFriends) {
        clearSticky(recycler, state)
        return
      }
      val hasDmUsers = items.any { it.javaClass.simpleName == "PrivateChannelItem" }
      val secondIsDivider = items.getOrNull(1)?.javaClass?.simpleName == "DividerItem"
      val stickyCount = if (secondIsDivider && !hasDmUsers) 2 else 1

      // Measure extents/sizes (INVISIBLE items keep their laid-out size).
      val friendsView = recycler.findViewHolderForAdapterPosition(0)?.itemView
      val dividerView = recycler.findViewHolderForAdapterPosition(1)?.itemView
      val dmExtent = extentOf(friendsView, horizontal)
        .takeIf { it > 0 } ?: fallbackExtent(0, horizontal, recycler)
      val dividerExtent = extentOf(dividerView, horizontal)
        .takeIf { it > 0 } ?: fallbackExtent(1, horizontal, recycler)
      pinnedExtentPx = dmExtent + if (stickyCount == 2) dividerExtent else 0

      // Hide real sticky items (slots preserved); restore unstuck ones.
      // The bound holder is included because findViewHolderForAdapterPosition
      // may not return it yet during its own bind.
      val candidates = mutableMapOf<Int, View>()
      for (pos in 0..1) {
        recycler.findViewHolderForAdapterPosition(pos)?.let { candidates[pos] = it.itemView }
      }
      boundHolder?.let { bh ->
        val pos = bh.bindingAdapterPosition
        if (pos in 0..1) {
          candidates[pos] = bh.itemView
        }
      }
      for (pos in 0..1) {
        val itemView = candidates[pos] ?: continue
        if (pos < stickyCount) {
          if (itemView.visibility != View.INVISIBLE) {
            itemView.visibility = View.INVISIBLE
          }
          state.hiddenViews.add(itemView)
        } else if (itemView in state.hiddenViews) {
          itemView.visibility = View.VISIBLE
          state.hiddenViews.remove(itemView)
        }
      }
      // Restore anything hidden earlier that is no longer in the sticky
      // zone — e.g. the divider shifted below DM users (position >= 2)
      // when users appear. Without this sweep it stays INVISIBLE forever.
      val stickyNow = candidates.entries
        .filter { it.key < stickyCount }
        .map { it.value }
        .toSet()
      for (view in state.hiddenViews.toList()) {
        if (view !in stickyNow) {
          view.visibility = View.VISIBLE
          state.hiddenViews.remove(view)
        }
      }
      if (state.lastStickyCount != stickyCount) {
        state.lastStickyCount = stickyCount
        Log.d(TAG, "sticky: count=$stickyCount horizontal=$horizontal")
      }

      val parent = recycler.parent as? ViewGroup ?: return
      ensureReplicas(parent, state)
      syncReplicaContent(recycler, state, boundHolder)
      positionReplicas(
        recycler, parent, horizontal, dmExtent, dividerExtent, state, stickyCount,
      )
      // Stock-mode pill compensation (horizontal mode is owned by
      // HorizontalGuilds.restylePillView via pinnedExtentPx).
      if (!horizontal) {
        applyStockPillOffset(recycler, state)
      } else {
        restoreStockPillMargins(state)
      }
    } catch (e: Exception) {
      Log.e(TAG, "Failed sticky DM sync", e)
    }
  }

  // Stickiness depends on adapter data (DM users appearing/disappearing),
  // which may change without any position-0/1 rebind. Resync on adapter
  // data changes (posted, after items settle) and throttled during scroll.
  private fun registerResyncTriggers(recycler: RecyclerView, state: StickyState) {
    val adapter = recycler.adapter
    if (adapter != null && state.observedAdapter !== adapter) {
      state.observedAdapter?.let { old ->
        state.dataObserver?.let { old.unregisterAdapterDataObserver(it) }
      }
      val observer = object : RecyclerView.AdapterDataObserver() {
        override fun onChanged() {
          postSync(recycler)
        }

        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
          postSync(recycler)
        }

        override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
          postSync(recycler)
        }

        override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) {
          postSync(recycler)
        }

        override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
          postSync(recycler)
        }

        override fun onItemRangeChanged(
          positionStart: Int,
          itemCount: Int,
          payload: Any?,
        ) {
          postSync(recycler)
        }
      }
      adapter.registerAdapterDataObserver(observer)
      state.observedAdapter = adapter
      state.dataObserver = observer
    }
    if (state.scrollListener == null) {
      val listener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
          val nowMs = System.currentTimeMillis()
          if (nowMs - state.lastScrollSyncMs > 200) {
            state.lastScrollSyncMs = nowMs
            sync(recyclerView)
          }
        }
      }
      recycler.addOnScrollListener(listener)
      state.scrollListener = listener
    }
  }

  private fun postSync(recycler: RecyclerView) {
    recycler.post { sync(recycler) }
  }

  private fun adapterItems(recycler: RecyclerView): List<Any> {
    val adapter = recycler.adapter ?: return emptyList()
    val field = itemsField ?: return emptyList()
    val value = try {
      field.get(adapter) as? List<*>
    } catch (e: Exception) {
      null
    } ?: return emptyList()
    return value.filterNotNull()
  }

  private val itemsField: java.lang.reflect.Field? by lazy {
    try {
      WidgetGuildListAdapter::class.java.getDeclaredField("items").apply { isAccessible = true }
    } catch (e: Exception) {
      null
    }
  }

  private fun extentOf(itemView: View?, horizontal: Boolean): Int {
    if (itemView == null) return 0
    val mp = itemView.layoutParams as? ViewGroup.MarginLayoutParams
    return if (horizontal) {
      itemView.width + (mp?.leftMargin ?: 0) + (mp?.rightMargin ?: 0)
    } else {
      itemView.height + (mp?.topMargin ?: 0) + (mp?.bottomMargin ?: 0)
    }
  }

  private fun fallbackExtent(pos: Int, horizontal: Boolean, recycler: RecyclerView): Int {
    val itemSize = dimenPx(guildItemSizeDimen, recycler, 54)
    return when {
      pos == 0 -> itemSize
      horizontal -> DimenUtils.dpToPx(10)
      else -> DimenUtils.dpToPx(17)
    }
  }

  private fun dimenPx(resId: Int, recycler: RecyclerView, fallbackDp: Int): Int {
    return if (resId != 0) {
      recycler.resources.getDimensionPixelSize(resId)
    } else {
      DimenUtils.dpToPx(fallbackDp)
    }
  }

  private fun ensureReplicas(parent: ViewGroup, state: StickyState) {
    if (state.replicaDm == null) {
      val context = parent.context
      val root = RelativeLayout(context).apply { tag = TAG_DM_REPLICA }
      val wrap = FrameLayout(context).apply {
        tag = TAG_DM_WRAP
        id = View.generateViewId()
      }
      val avatar = ImageView(context).apply { tag = TAG_DM_AVATAR }
      wrap.addView(
        avatar,
        FrameLayout.LayoutParams(
          ViewGroup.LayoutParams.WRAP_CONTENT,
          ViewGroup.LayoutParams.WRAP_CONTENT,
          Gravity.CENTER,
        ),
      )
      val selected = ImageView(context).apply { tag = TAG_DM_SELECTED }
      root.addView(wrap)
      root.addView(selected)
      parent.addView(root)
      state.replicaDm = root
    }
    if (state.replicaDivider == null) {
      val context = parent.context
      val root = FrameLayout(context).apply { tag = TAG_DIVIDER_REPLICA }
      val line = View(context).apply { tag = TAG_DIVIDER_LINE }
      root.addView(line)
      parent.addView(root)
      state.replicaDivider = root
    }
  }

  private fun syncReplicaContent(
    recycler: RecyclerView,
    state: StickyState,
    boundHolder: RecyclerView.ViewHolder?,
  ) {
    val dmRoot = state.replicaDm ?: return
    // Fall back to the last seen real Friends item: when scrolled far the
    // position-0 holder is recycled and findViewHolder returns null, but
    // the retained view still carries the last configured state.
    val realItem = (boundHolder as? GuildListViewHolder.FriendsViewHolder)?.itemView
      ?: recycler.findViewHolderForAdapterPosition(0)?.itemView
      ?: state.lastRealFriendsItem
      ?: return
    state.lastRealFriendsItem = realItem
    // Opaque root background copied from the guilds ancestry so scrolled
    // content slides underneath the replica invisibly.
    dmRoot.background = findOpaqueBackground(dmRoot.parent as? View)
    // Clicks delegate to the real (zero-size) DM button.
    dmRoot.setOnClickListener { realItem.performClick() }
    dmRoot.setOnLongClickListener { realItem.performLongClick() }

    val replicaWrap = dmRoot.findViewWithTag<View>(TAG_DM_WRAP) ?: return
    val realWrap = if (friendsWrapResId != 0) {
      realItem.findViewById<View>(friendsWrapResId)
    } else {
      null
    }
    if (realWrap != null) {
      replicaWrap.background = realWrap.background
      replicaWrap.backgroundTintList = realWrap.backgroundTintList
      (realWrap.layoutParams as? RelativeLayout.LayoutParams)?.let { src ->
        replicaWrap.layoutParams = RelativeLayout.LayoutParams(src)
      }
    }

    val replicaAvatar = dmRoot.findViewWithTag<View>(TAG_DM_AVATAR) as? ImageView
    val realAvatar = if (friendsAvatarResId != 0) {
      realItem.findViewById<View>(friendsAvatarResId) as? ImageView
    } else {
      null
    }
    if (replicaAvatar != null && realAvatar != null) {
      replicaAvatar.setImageDrawable(realAvatar.drawable)
      replicaAvatar.imageTintList = realAvatar.imageTintList
      (realAvatar.layoutParams as? FrameLayout.LayoutParams)?.let { src ->
        replicaAvatar.layoutParams = FrameLayout.LayoutParams(src)
      }
    }

    val replicaSelected = dmRoot.findViewWithTag<View>(TAG_DM_SELECTED)
    val realSelected = if (friendsSelectedResId != 0) {
      realItem.findViewById<View>(friendsSelectedResId)
    } else {
      null
    }
    if (replicaSelected != null && realSelected != null) {
      replicaSelected.visibility = realSelected.visibility
      // Stock style uses src + tint; the horiz style uses background.
      // Copy all three so the indicator renders identically.
      replicaSelected.background = realSelected.background
      if (replicaSelected is ImageView && realSelected is ImageView) {
        replicaSelected.setImageDrawable(realSelected.drawable)
        replicaSelected.imageTintList = realSelected.imageTintList
      }
      (realSelected.layoutParams as? RelativeLayout.LayoutParams)?.let { src ->
        replicaSelected.layoutParams = RelativeLayout.LayoutParams(src)
      }
      if (state.lastFriendSelectedVisibility != realSelected.visibility) {
        state.lastFriendSelectedVisibility = realSelected.visibility
        Log.d(
          TAG,
          "sticky: selected indicator vis=${realSelected.visibility} " +
            "drawable=${(realSelected as? ImageView)?.drawable} " +
            "tint=${(realSelected as? ImageView)?.imageTintList}",
        )
      }
    }

    // Divider line appearance copies the real divider child.
    val dividerRoot = state.replicaDivider ?: return
    val dividerLine = dividerRoot.findViewWithTag<View>(TAG_DIVIDER_LINE) ?: return
    val dividerHolder = recycler.findViewHolderForAdapterPosition(1)
    val realDivider = dividerHolder?.itemView as? ViewGroup
    val realLine = realDivider?.takeIf { it.childCount == 1 }?.getChildAt(0)
    if (realLine != null) {
      dividerLine.background = realLine.background
      (realLine.layoutParams as? FrameLayout.LayoutParams)?.let { src ->
        dividerLine.layoutParams = FrameLayout.LayoutParams(src)
      }
    }
  }

  private fun findOpaqueBackground(from: View?): Drawable? {
    var current: View? = from
    var depth = 0
    while (current != null && depth < 6) {
      val background = current.background
      if (background != null) {
        return background
      }
      current = current.parent as? View
      depth++
    }
    return null
  }

  private fun positionReplicas(
    recycler: RecyclerView,
    parent: ViewGroup,
    horizontal: Boolean,
    dmExtent: Int,
    dividerExtent: Int,
    state: StickyState,
    stickyCount: Int,
  ) {
    val dmRoot = state.replicaDm ?: return
    val friendsView = recycler.findViewHolderForAdapterPosition(0)?.itemView
      ?: state.lastRealFriendsItem
    // Cache last known margins/sizes: when the holder recycles during
    // scroll, margins must not flicker to 0 (replica drifting mid-scroll).
    if (friendsView != null) {
      (friendsView.layoutParams as? ViewGroup.MarginLayoutParams)?.let { mp ->
        state.lastFriendsLeftMargin = mp.leftMargin
        state.lastFriendsTopMargin = mp.topMargin
      }
      if (friendsView.width > 0) state.lastDmWidth = friendsView.width
      if (friendsView.height > 0) state.lastDmHeight = friendsView.height
    }
    val listSize = dimenPx(guildListSizeDimen, recycler, 72)
    val itemSize = dimenPx(guildItemSizeDimen, recycler, 54)
    val dmWidth = state.lastDmWidth.takeIf { it > 0 }
      ?: if (horizontal) itemSize else listSize
    val dmHeight = state.lastDmHeight.takeIf { it > 0 }
      ?: if (horizontal) listSize else itemSize
    val startMargin = if (horizontal) recycler.paddingLeft else recycler.paddingTop
    val dmMarginStart = if (horizontal) startMargin else state.lastFriendsLeftMargin
    val dmTopMargin = if (horizontal) {
      state.lastFriendsTopMargin
    } else {
      startMargin + state.lastFriendsTopMargin
    }
    if (dmRoot.parent == null) {
      parent.addView(dmRoot)
    }
    assignReplicaParams(dmRoot, dmWidth, dmHeight, dmMarginStart, dmTopMargin)
    dmRoot.visibility = View.VISIBLE

    val dividerRoot = state.replicaDivider ?: return
    dividerRoot.visibility = if (stickyCount == 2) View.VISIBLE else View.GONE
    if (stickyCount == 2) {
      val dividerView = recycler.findViewHolderForAdapterPosition(1)?.itemView
      if (dividerView != null) {
        (dividerView.layoutParams as? ViewGroup.MarginLayoutParams)?.let { mp ->
          state.lastDividerLeftMargin = mp.leftMargin
          state.lastDividerTopMargin = mp.topMargin
        }
        if (dividerView.width > 0) state.lastDividerWidth = dividerView.width
        if (dividerView.height > 0) state.lastDividerHeight = dividerView.height
      }
      val dividerWidth = state.lastDividerWidth.takeIf { it > 0 }
        ?: if (horizontal) DimenUtils.dpToPx(10) else listSize
      val dividerHeight = state.lastDividerHeight.takeIf { it > 0 }
        ?: if (horizontal) listSize else DimenUtils.dpToPx(17)
      val dividerMarginStart = if (horizontal) {
        startMargin + dmExtent
      } else {
        state.lastDividerLeftMargin
      }
      val dividerTopMargin = if (horizontal) {
        state.lastDividerTopMargin
      } else {
        startMargin + dmExtent + state.lastDividerTopMargin
      }
      if (dividerRoot.parent == null) {
        parent.addView(dividerRoot)
      }
      assignReplicaParams(
        dividerRoot, dividerWidth, dividerHeight, dividerMarginStart, dividerTopMargin,
      )
    }
  }

  // Assigns replica params only when they actually change, so scroll-time
  // resyncs do not re-layout (and visually jolt) the pinned replicas.
  private fun assignReplicaParams(
    root: View,
    width: Int,
    height: Int,
    marginStart: Int,
    topMargin: Int,
  ) {
    val current = root.layoutParams as? RelativeLayout.LayoutParams
    if (
      current != null && current.width == width && current.height == height &&
      current.marginStart == marginStart && current.topMargin == topMargin
    ) {
      return
    }
    root.layoutParams = RelativeLayout.LayoutParams(width, height).apply {
      addRule(RelativeLayout.ALIGN_PARENT_START)
      addRule(RelativeLayout.ALIGN_PARENT_TOP)
      this.marginStart = marginStart
      this.topMargin = topMargin
    }
  }

  // Stock vertical rail: the top unreads pill would cover the pinned DM
  // button, so shift it below the pinned zone. Bottom pill untouched.
  private fun applyStockPillOffset(recycler: RecyclerView, state: StickyState) {
    val fragRoot = recycler.parent as? ViewGroup ?: return
    val pillRoot = findGuildPillRoot(fragRoot) ?: return
    val params = pillRoot.layoutParams as? RelativeLayout.LayoutParams ?: return
    // LayoutParams.gravity is hidden from the compile stub; read it
    // reflectively (Discord positions the stock pill via gravity).
    val gravityValue: Int = try {
      RelativeLayout.LayoutParams::class.java.getField("gravity").getInt(params)
    } catch (e: Exception) {
      0
    }
    val isBottomPill = params.rules[RelativeLayout.ALIGN_PARENT_BOTTOM] != 0 ||
      (gravityValue and 0x70) == 80 // Gravity.BOTTOM
    if (isBottomPill) return
    val saved = state.originalPillTopMargins.getOrPut(pillRoot) { params.topMargin }
    val target = saved + pinnedExtentPx
    if (params.topMargin != target) {
      params.topMargin = target
      pillRoot.layoutParams = params
      Log.d(TAG, "sticky: stock top pill offset -> $target")
    }
  }

  private fun findGuildPillRoot(fragRoot: ViewGroup): View? {
    if (unreadsBgResId == 0) return null
    val bg = fragRoot.findViewById<View>(unreadsBgResId) ?: return null
    return bg.parent as? View
  }

  private fun restoreStockPillMargins(state: StickyState) {
    for ((pillRoot, originalTopMargin) in state.originalPillTopMargins) {
      val params = pillRoot.layoutParams as? RelativeLayout.LayoutParams ?: continue
      if (params.topMargin != originalTopMargin) {
        params.topMargin = originalTopMargin
        pillRoot.layoutParams = params
      }
    }
    state.originalPillTopMargins.clear()
  }

  private fun clearSticky(recycler: RecyclerView, state: StickyState) {
    pinnedExtentPx = 0
    restoreStockPillMargins(state)
    for (view in state.hiddenViews) {
      view.visibility = View.VISIBLE
    }
    state.hiddenViews.clear()
    detachReplicas(state)
  }

  private fun cleanup(recycler: RecyclerView) {
    val state = states.remove(recycler) ?: return
    state.scrollListener?.let { recycler.removeOnScrollListener(it) }
    state.observedAdapter?.let { adapter ->
      state.dataObserver?.let { adapter.unregisterAdapterDataObserver(it) }
    }
    clearSticky(recycler, state)
  }

  private fun detachReplicas(state: StickyState) {
    state.replicaDm?.let { (it.parent as? ViewGroup)?.removeView(it) }
    state.replicaDivider?.let { (it.parent as? ViewGroup)?.removeView(it) }
    state.replicaDm = null
    state.replicaDivider = null
  }
}
