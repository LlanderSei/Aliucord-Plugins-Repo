package com.github.seiraneko

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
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
 * Shows a mention-count badge on the DM button totalling the unread
 * mention counts of every DM channel entry in the guild list. Mirrors
 * onto the StickyDms replica when that component is active. Works in
 * both orientations.
 */
object DmNumberBadges {
  private const val TAG = "UITweaks"

  const val KEY_DM_NUMBER_BADGES = "dm_number_badges"

  private const val TAG_BADGE = "uitweaks_dm_badge"
  private const val BADGE_COLOR = 0xFFF23F43.toInt()

  @Volatile private var prefs: SettingsAPI? = null

  // Snapshot taken at register(): the setting requires a restart to apply.
  @Volatile private var enabledSnapshot = false

  private val guildListResId by lazy { Utils.getResId("guild_list", "id") }
  private val friendsWrapResId by lazy { Utils.getResId("guilds_item_profile_avatar_wrap", "id") }
  private val mentionsResId by lazy { Utils.getResId("guilds_item_mentions", "id") }
  private val fontPrimaryBoldAttr by lazy { Utils.getResId("font_primary_bold", "attr") }

  private val badgeRoots: MutableSet<View> =
    Collections.newSetFromMap(WeakHashMap<View, Boolean>())

  private val observedAdapters = WeakHashMap<RecyclerView, RecyclerView.Adapter<*>>()
  private val observers = WeakHashMap<RecyclerView, RecyclerView.AdapterDataObserver>()
  private val detachListeners = WeakHashMap<RecyclerView, View.OnAttachStateChangeListener>()

  private fun enabled(): Boolean {
    return enabledSnapshot
  }

  internal fun isEnabled(): Boolean = enabled()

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
    enabledSnapshot = pluginPrefs.getBool(KEY_DM_NUMBER_BADGES, false)

    safePatch("dmBadgesBind") {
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
          if (
            holder is GuildListViewHolder.FriendsViewHolder ||
            holder is GuildListViewHolder.PrivateChannelViewHolder
          ) {
            sync(recycler, holder)
          }
        }
      }
    }
  }

  /** Applies or removes the badge for the guild list under [root]. */
  fun setEnabled(root: View, enabledNow: Boolean) {
    val recycler = root.findViewById<RecyclerView>(guildListResId) ?: return
    if (enabledNow) {
      sync(recycler, null)
    } else {
      hideAllBadges()
    }
  }

  /** Hides every DM count badge. */
  fun revertAll() {
    hideAllBadges()
  }

  private fun hideAllBadges() {
    for (rootView in badgeRoots) {
      rootView.findViewWithTag<View>(TAG_BADGE)?.visibility = View.GONE
    }
  }

  private fun sync(recycler: RecyclerView, boundHolder: RecyclerView.ViewHolder?) {
    try {
      registerObserver(recycler)
      val count = totalMentionCount(recycler)
      val showBadge = enabled() && count > 0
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
        badgeRoots.add(rootView)
        val badge = ensureBadge(rootView, isReplica, mentionsSample(recycler))
        badge.text = if (count > 99) "99+" else count.toString()
        badge.visibility = if (showBadge) View.VISIBLE else View.GONE
      }
    } catch (e: Exception) {
      Log.e(TAG, "Failed DM badge sync", e)
    }
  }

  private fun ensureBadge(rootView: View, isReplica: Boolean, sample: TextView?): TextView {
    val existing = rootView.findViewWithTag<View>(TAG_BADGE) as? TextView
    // Bottom-end corner (like guild mention badges), -4dp offsets.
    val desired = badgeParams(rootView, isReplica)
    if (existing != null) {
      val cur = existing.layoutParams as? RelativeLayout.LayoutParams
      val same = cur != null &&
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
      // Same font as stock guild/user mention badges.
      if (sample != null &&
        (existing.typeface != sample.typeface || existing.textSize != sample.textSize)
      ) {
        existing.typeface = sample.typeface
        existing.setTextSize(TypedValue.COMPLEX_UNIT_PX, sample.textSize)
      }
      return existing
    }
    val context = rootView.context
    val badge = TextView(context).apply {
      tag = TAG_BADGE
      setTextColor(Color.WHITE)
      // Same font as stock guild/user mention badges (gg sans bold,
      // 10dp via UiKit.GuildsListMentions): copy from a live sample when
      // available, else resolve the theme font attr at stock size.
      if (sample != null) {
        typeface = sample.typeface
        setTextSize(TypedValue.COMPLEX_UNIT_PX, sample.textSize)
      } else {
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10f)
        typeface = fallbackTypeface(context)
      }
      gravity = Gravity.CENTER
      includeFontPadding = false
      maxLines = 1
      minWidth = DimenUtils.dpToPx(18)
      setPadding(
        DimenUtils.dpToPx(5), DimenUtils.dpToPx(1),
        DimenUtils.dpToPx(5), DimenUtils.dpToPx(1),
      )
      background = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = DimenUtils.dpToPx(9).toFloat()
        setColor(BADGE_COLOR)
      }
      importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    val group = rootView as? ViewGroup ?: return badge
    group.addView(badge, desired)
    return badge
  }

  private fun badgeParams(rootView: View, isReplica: Boolean): RelativeLayout.LayoutParams {
    val wrapId = wrapViewId(rootView, isReplica)
    return RelativeLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT,
      ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply {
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

  // Any bound guild/user mention badge TextView to copy font metrics from.
  private fun mentionsSample(recycler: RecyclerView): TextView? {
    if (mentionsResId == 0) return null
    for (i in 0 until recycler.childCount) {
      findMentionsSample(recycler.getChildAt(i))?.let { return it }
    }
    return null
  }

  private fun findMentionsSample(root: View): TextView? {
    if (root.id == mentionsResId && root is TextView) {
      return root
    }
    if (root is ViewGroup) {
      for (i in 0 until root.childCount) {
        findMentionsSample(root.getChildAt(i))?.let { return it }
      }
    }
    return null
  }

  // ?attr/font_primary_bold (gg sans bold) resolved against the theme.
  private fun fallbackTypeface(context: android.content.Context): Typeface {
    val attrId = fontPrimaryBoldAttr
    if (attrId != 0) {
      val tv = TypedValue()
      if (context.theme.resolveAttribute(attrId, tv, true) && tv.resourceId != 0) {
        try {
          val font = ResourcesCompat.getFont(context, tv.resourceId)
          if (font != null) {
            return font
          }
        } catch (e: Exception) {
          // Fall through to the platform bold face.
        }
      }
    }
    return Typeface.DEFAULT_BOLD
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

  private fun totalMentionCount(recycler: RecyclerView): Int {
    var total = 0
    for (item in adapterItems(recycler)) {
      if (item.javaClass.simpleName != "PrivateChannelItem") continue
      total += mentionCountOf(item)
    }
    return total
  }

  // Mention counts change via adapter data updates that may not rebind
  // the Friends holder; resync (posted) on every data change so the
  // badge clears/updates instantly when a DM is opened.
  private fun registerObserver(recycler: RecyclerView) {
    val adapter = recycler.adapter ?: return
    if (observedAdapters[recycler] === adapter) return
    observedAdapters[recycler]?.let { old ->
      observers[recycler]?.let { old.unregisterAdapterDataObserver(it) }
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

      override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
        postSync(recycler)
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

  private fun postSync(recycler: RecyclerView) {
    recycler.post { sync(recycler, null) }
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
}
