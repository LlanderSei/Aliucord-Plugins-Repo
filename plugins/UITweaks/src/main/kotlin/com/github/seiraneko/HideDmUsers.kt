package com.github.seiraneko

import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.RelativeLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.aliucord.Utils
import com.aliucord.api.PatcherAPI
import com.aliucord.api.SettingsAPI
import com.aliucord.patcher.*
import com.aliucord.utils.DimenUtils
import com.discord.widgets.guilds.list.GuildListViewHolder
import com.discord.widgets.guilds.list.WidgetGuildListAdapter
import java.util.Collections
import java.util.WeakHashMap

/**
 * Hides the DM user entries (PrivateChannelItems below the divider in
 * the guild rail/strip) by collapsing their item size to zero, while
 * the DM button itself shows a small red ping whenever any DM has
 * unread/mention activity. Works in both orientations; also mirrors
 * the ping onto the StickyDms replica when that component is active.
 */
object HideDmUsers {
  private const val TAG = "UITweaks"

  const val KEY_HIDE_DM_USERS = "hide_dm_users"

  private const val TAG_PING = "uitweaks_dm_ping"
  private const val PING_COLOR = 0xFFF23F43.toInt()

  @Volatile private var prefs: SettingsAPI? = null

  // Snapshot taken at register(): the setting requires a restart to apply.
  @Volatile private var enabledSnapshot = false

  private val guildListResId by lazy { Utils.getResId("guild_list", "id") }
  private val friendsWrapResId by lazy { Utils.getResId("guilds_item_profile_avatar_wrap", "id") }

  private val originalSizes = WeakHashMap<View, Pair<Int, Int>>()

  // Items this component collapsed to zero; HorizontalGuilds skips
  // resizing them so layout-time adjustment does not resurrect the rows.
  internal val zeroHeldViews: MutableSet<View> =
    Collections.newSetFromMap(WeakHashMap<View, Boolean>())

  internal fun isZeroHeld(view: View): Boolean = view in zeroHeldViews
  private val pingRoots: MutableSet<View> =
    Collections.newSetFromMap(WeakHashMap<View, Boolean>())

  private val observedAdapters = WeakHashMap<RecyclerView, RecyclerView.Adapter<*>>()
  private val observers = WeakHashMap<RecyclerView, RecyclerView.AdapterDataObserver>()
  private val detachListeners = WeakHashMap<RecyclerView, View.OnAttachStateChangeListener>()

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
    enabledSnapshot = pluginPrefs.getBool(KEY_HIDE_DM_USERS, false)

    safePatch("hideDmUsersBind") {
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
          if (holder is GuildListViewHolder.PrivateChannelViewHolder) {
            applyHidden(itemView)
          }
          if (
            holder is GuildListViewHolder.FriendsViewHolder ||
            holder is GuildListViewHolder.PrivateChannelViewHolder
          ) {
            syncPing(recycler, holder)
          }
        }
      }
    }
  }

  /** Applies or removes hiding for the guild list under [root]. */
  fun setEnabled(root: View, enabledNow: Boolean) {
    val recycler = root.findViewById<RecyclerView>(guildListResId) ?: return
    if (enabledNow) {
      for (i in 0 until recycler.childCount) {
        val holder = recycler.getChildViewHolder(recycler.getChildAt(i)) ?: continue
        if (holder is GuildListViewHolder.PrivateChannelViewHolder) {
          applyHidden(holder.itemView)
        }
      }
      syncPing(recycler, null)
    } else {
      restoreAllSizes()
      hideAllPings()
    }
  }

  /** Restores every hidden DM user item and ping. */
  fun revertAll() {
    restoreAllSizes()
    hideAllPings()
  }

  private fun applyHidden(itemView: View) {
    val lp = itemView.layoutParams ?: return
    if (enabled()) {
      originalSizes.getOrPut(itemView) { Pair(lp.width, lp.height) }
      zeroHeldViews.add(itemView)
      if (lp.width != 0 || lp.height != 0) {
        lp.width = 0
        lp.height = 0
        itemView.layoutParams = lp
      }
    } else {
      restoreSize(itemView)
    }
  }

  private fun restoreSize(itemView: View) {
    zeroHeldViews.remove(itemView)
    val original = originalSizes.remove(itemView) ?: return
    val lp = itemView.layoutParams ?: return
    if (lp.width != original.first || lp.height != original.second) {
      lp.width = original.first
      lp.height = original.second
      itemView.layoutParams = lp
    }
  }

  private fun restoreAllSizes() {
    for (view in originalSizes.keys.toList()) {
      restoreSize(view)
    }
  }

  private fun hideAllPings() {
    for (rootView in pingRoots) {
      rootView.findViewWithTag<View>(TAG_PING)?.visibility = View.GONE
    }
  }

  private fun syncPing(recycler: RecyclerView, boundHolder: RecyclerView.ViewHolder?) {
    try {
      registerObserver(recycler)
      val (anyUnread, totalMentions) = dmUnreadStats(recycler)
      // The number badge takes over from the ping when both are active.
      val badgeTakeover = DmNumberBadges.isEnabled() && totalMentions > 0
      val showPing = enabled() && anyUnread && !badgeTakeover
      val targets = mutableListOf<Pair<View, Boolean>>() // root to isReplica
      val realFriends = (boundHolder as? GuildListViewHolder.FriendsViewHolder)?.itemView
        ?: recycler.findViewHolderForAdapterPosition(0)?.takeIf {
          it is GuildListViewHolder.FriendsViewHolder
        }?.itemView
      if (realFriends != null) {
        targets.add(Pair(realFriends, false))
      }
      val fragRoot = recycler.parent as? ViewGroup
      val replica = fragRoot?.findViewWithTag<View>(StickyDms.TAG_DM_REPLICA)
      if (replica != null) {
        targets.add(Pair(replica, true))
      }
      for ((rootView, isReplica) in targets) {
        pingRoots.add(rootView)
        val ping = ensurePing(rootView, isReplica)
        ping.visibility = if (showPing) View.VISIBLE else View.GONE
      }
    } catch (e: Exception) {
      Log.e(TAG, "Failed DM ping sync", e)
    }
  }

  // Opening a DM clears its unread state via adapter data changes that may
  // not rebind any visible holder; resync (posted, after items settle) on
  // every data change so the ping clears instantly while other unread DMs
  // keep it lit.
  private fun registerObserver(recycler: RecyclerView) {
    val adapter = recycler.adapter ?: return
    if (observedAdapters[recycler] === adapter) return
    observedAdapters[recycler]?.let { old ->
      observers[recycler]?.let { old.unregisterAdapterDataObserver(it) }
    }
    val observer = object : RecyclerView.AdapterDataObserver() {
      override fun onChanged() {
        postSyncPing(recycler)
      }

      override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
        postSyncPing(recycler)
      }

      override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
        postSyncPing(recycler)
      }

      override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) {
        postSyncPing(recycler)
      }

      override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
        postSyncPing(recycler)
      }

      override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
        postSyncPing(recycler)
      }
    }
    adapter.registerAdapterDataObserver(observer)
    observedAdapters[recycler] = adapter
    observers[recycler] = observer
    if (detachListeners[recycler] == null) {
      // Unregister on final detach (activity recreation) so dead
      // hierarchies are not retained through the observer (one leak
      // per refresh otherwise).
      val listener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {}
        override fun onViewDetachedFromWindow(v: View) {
          observedAdapters.remove(recycler)?.let { old ->
            observers.remove(recycler)?.let { old.unregisterAdapterDataObserver(it) }
          }
          detachListeners.remove(recycler)
          recycler.removeOnAttachStateChangeListener(this)
        }
      }
      recycler.addOnAttachStateChangeListener(listener)
      detachListeners[recycler] = listener
    }
  }

  private fun postSyncPing(recycler: RecyclerView) {
    recycler.post { syncPing(recycler, null) }
  }

  // Same placement/size as the guild/user mention badges: 18dp circle at
  // the avatar wrap's bottom-end corner, offset -4dp on both axes.
  private fun ensurePing(rootView: View, isReplica: Boolean): ImageView {
    val parent = rootView as? ViewGroup
    val existing = rootView.findViewWithTag<View>(TAG_PING) as? ImageView
    val desired = pingParams(rootView, isReplica)
    if (existing != null && parent != null) {
      val cur = existing.layoutParams as? RelativeLayout.LayoutParams
      val same = cur != null && cur.width == desired.width && cur.height == desired.height &&
        cur.topMargin == desired.topMargin && cur.bottomMargin == desired.bottomMargin &&
        cur.marginEnd == desired.marginEnd &&
        cur.rules[RelativeLayout.ALIGN_BOTTOM] == desired.rules[RelativeLayout.ALIGN_BOTTOM] &&
        cur.rules[RelativeLayout.ALIGN_END] == desired.rules[RelativeLayout.ALIGN_END] &&
        cur.rules[RelativeLayout.ALIGN_PARENT_BOTTOM] ==
        desired.rules[RelativeLayout.ALIGN_PARENT_BOTTOM] &&
        cur.rules[RelativeLayout.ALIGN_PARENT_END] ==
        desired.rules[RelativeLayout.ALIGN_PARENT_END]
      if (!same) {
        existing.layoutParams = desired
      }
      return existing
    }
    val ping = ImageView(rootView.context).apply {
      tag = TAG_PING
      background = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(PING_COLOR)
      }
      importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    val group = parent ?: return ping
    group.addView(ping, desired)
    return ping
  }

  private fun pingParams(rootView: View, isReplica: Boolean): RelativeLayout.LayoutParams {
    val size = DimenUtils.dpToPx(18)
    val wrapId = wrapViewId(rootView, isReplica)
    return RelativeLayout.LayoutParams(size, size).apply {
      if (wrapId != 0) {
        addRule(RelativeLayout.ALIGN_BOTTOM, wrapId)
        addRule(RelativeLayout.ALIGN_END, wrapId)
      } else {
        addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
        addRule(RelativeLayout.ALIGN_PARENT_END)
      }
      bottomMargin = -DimenUtils.dpToPx(4)
      marginEnd = -DimenUtils.dpToPx(4)
    }
  }

  private fun wrapViewId(rootView: View, isReplica: Boolean): Int {
    val wrap = if (isReplica) {
      rootView.findViewWithTag<View>(StickyDms.TAG_DM_WRAP)
    } else if (friendsWrapResId != 0) {
      rootView.findViewById<View>(friendsWrapResId)
    } else {
      null
    } ?: return 0
    if (wrap.id == View.NO_ID) {
      wrap.id = View.generateViewId()
    }
    return wrap.id
  }

  private fun anyUnreadDm(recycler: RecyclerView): Boolean {
    return dmUnreadStats(recycler).first
  }

  // (anyUnreadOrMentioned, totalMentions) across all DM user entries.
  private fun dmUnreadStats(recycler: RecyclerView): Pair<Boolean, Int> {
    var totalMentions = 0
    var anyUnread = false
    for (item in adapterItems(recycler)) {
      if (item.javaClass.simpleName != "PrivateChannelItem") continue
      val mentions = mentionCountOf(item)
      totalMentions += mentions
      if (mentions > 0 || channelUnreadOf(item)) {
        anyUnread = true
      }
    }
    return Pair(anyUnread, totalMentions)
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

  private fun mentionCountOf(item: Any): Int {
    return try {
      item.javaClass.getMethod("getMentionCount").invoke(item) as? Int ?: 0
    } catch (e: Exception) {
      0
    }
  }

  private fun channelUnreadOf(item: Any): Boolean {
    val channel = try {
      item.javaClass.getMethod("getChannel").invoke(item)
    } catch (e: Exception) {
      null
    } ?: return false
    for (name in listOf("isUnread", "getIsUnread")) {
      try {
        val method = channel.javaClass.getMethod(name)
        return (method.invoke(channel) as? Boolean) ?: false
      } catch (e: Exception) {
        // Try the next shape.
      }
    }
    var cls: Class<*>? = channel.javaClass
    while (cls != null) {
      for (fieldName in listOf("unread", "isUnread")) {
        try {
          val field = cls.getDeclaredField(fieldName)
          field.isAccessible = true
          return (field.get(channel) as? Boolean) ?: false
        } catch (e: Exception) {
          // Try the next shape.
        }
      }
      cls = cls.superclass
    }
    return false
  }
}
