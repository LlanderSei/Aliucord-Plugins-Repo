package com.github.seiraneko

import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.cardview.widget.CardView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.recyclerview.widget.RecyclerView
import com.aliucord.Utils
import com.aliucord.api.PatcherAPI
import com.aliucord.api.SettingsAPI
import com.aliucord.patcher.*
import com.aliucord.utils.DimenUtils
import com.discord.models.message.Message
import com.discord.widgets.chat.list.InlineMediaView
import com.discord.widgets.chat.list.adapter.WidgetChatListAdapter
import com.discord.widgets.chat.list.adapter.WidgetChatListAdapterItemAttachment
import com.discord.widgets.chat.list.adapter.WidgetChatListAdapterItemEmbed
import com.discord.widgets.chat.list.adapter.WidgetChatListAdapterItemMessage
import com.discord.widgets.chat.list.adapter.WidgetChatListAdapterItemSticker
import com.discord.widgets.chat.list.adapter.WidgetChatListItem
import com.discord.widgets.chat.list.entries.AttachmentEntry
import com.discord.widgets.chat.list.entries.ChatListEntry
import com.discord.widgets.chat.list.entries.EmbedEntry
import com.discord.widgets.chat.list.entries.MessageEntry
import com.discord.widgets.chat.list.entries.StickerEntry
import com.google.android.material.card.MaterialCardView
import com.google.android.material.shape.ShapeAppearanceModel
import java.lang.ref.WeakReference
import java.util.HashMap
import java.util.WeakHashMap
import kotlin.math.abs

/**
 * Messenger-style message bubbles.
 *
 * Discord's chat adapter lists messages newest-first, so list index 0 is the
 * visually BOTTOM row and the visually TOP row is the highest index. Everything
 * below is computed in visual order.
 *
 * Only text rows get a filled bubble. Embeds / attachments / media / stickers
 * keep their own appearance with the same corner-radius scheme (rounded on the
 * right, left rounded only at the visual top/bottom of a stack) but no fill.
 *
 * A stack ends when the author changes, when a message is a reply, when there
 * is a long gap between messages, or after a message that had attachments /
 * embeds (Discord doesn't concat those). Slits insert a small gap between
 * stacks/bubbles when enabled. Header/avatar views are never touched.
 */
object MessageBubbles {
  const val KEY_MESSAGE_BUBBLES_ENABLED = "message_bubbles_enabled"
  const val KEY_BUBBLE_CORNER_RADIUS = "bubble_corner_radius"
  const val KEY_BUBBLE_COLOR = "bubble_color"
  const val KEY_BUBBLE_SLITS = "bubble_slits"
  const val KEY_BUBBLE_SLIT_DISTANCE = "bubble_slit_distance"

  private const val PADDING_H_DP = 10
  private const val PADDING_V_DP = 6
  private const val DEFAULT_SLIT_DISTANCE_DP = 8

  private val idText by lazy { Utils.getResId("chat_list_adapter_item_text", "id") }
  private val idEmbedCard by lazy { Utils.getResId("chat_list_item_embed_container_card", "id") }
  private val idAttachmentCard by lazy { Utils.getResId("chat_list_item_attachment_card", "id") }
  private val idAttachmentMedia by lazy { Utils.getResId("chat_list_item_attachment_inline_media", "id") }

  @Volatile private var prefs: SettingsAPI? = null

  private data class Settings(val radiusPx: Float, val color: Int, val slits: Boolean, val slitDistancePx: Int)

  private data class Margins(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val start: Int,
    val end: Int,
  ) {
    companion object {
      val ZERO = Margins(0, 0, 0, 0, 0, 0)
    }
  }

  private class RowState(
    val content: View,
    val itemView: View,
    val itemViewPadding: IntArray,
    val itemViewMargins: Margins,
    val background: Drawable?,
    val padding: IntArray,
    val width: Int,
    val visibility: Int,
    val margins: Margins,
    val bias: Float?,
    val constrained: Boolean?,
    val cardShape: ShapeAppearanceModel?,
    val cardColor: Int?,
    var hiddenByUs: Boolean = false,
  )

  private val states = WeakHashMap<View, RowState>()
  private val rowEntries = WeakHashMap<View, ChatListEntry>()
  private val refreshObservers = WeakHashMap<RecyclerView, RecyclerView.AdapterDataObserver>()

  private data class GroupInfo(
    val start: Int,
    val end: Int,
    val firstSegment: Int,
    val lastSegment: Int,
  )

  fun register(patcher: PatcherAPI, pluginPrefs: SettingsAPI) {
    prefs = pluginPrefs

    safePatch("messageBubblesMessage") {
      patcher.after<WidgetChatListAdapterItemMessage>(
        "onConfigure",
        Int::class.javaPrimitiveType!!,
        ChatListEntry::class.java,
      ) { param ->
        if (!enabled()) return@after
        val holder = param.thisObject as? WidgetChatListItem ?: return@after
        val entry = param.args[1] as? ChatListEntry ?: return@after
        applyTo(holder, entry)
      }
    }

    safePatch("messageBubblesEmbed") {
      patcher.after<WidgetChatListAdapterItemEmbed>(
        "onConfigure",
        Int::class.javaPrimitiveType!!,
        ChatListEntry::class.java,
      ) { param ->
        if (!enabled()) return@after
        val holder = param.thisObject as? WidgetChatListItem ?: return@after
        val entry = param.args[1] as? ChatListEntry ?: return@after
        applyTo(holder, entry)
      }
    }

    safePatch("messageBubblesAttachment") {
      patcher.after<WidgetChatListAdapterItemAttachment>(
        "onConfigure",
        Int::class.javaPrimitiveType!!,
        ChatListEntry::class.java,
      ) { param ->
        if (!enabled()) return@after
        val holder = param.thisObject as? WidgetChatListItem ?: return@after
        val entry = param.args[1] as? ChatListEntry ?: return@after
        applyTo(holder, entry)
      }
    }

    safePatch("messageBubblesSticker") {
      patcher.after<WidgetChatListAdapterItemSticker>(
        "onConfigure",
        Int::class.javaPrimitiveType!!,
        ChatListEntry::class.java,
      ) { param ->
        if (!enabled()) return@after
        val holder = param.thisObject as? WidgetChatListItem ?: return@after
        val entry = param.args[1] as? ChatListEntry ?: return@after
        applyTo(holder, entry)
      }
    }
  }

  private fun enabled(): Boolean {
    return prefs?.getBool(KEY_MESSAGE_BUBBLES_ENABLED, false) ?: false
  }

  private fun currentSettings(): Settings {
    val radiusBits = prefs?.getInt(KEY_BUBBLE_CORNER_RADIUS, java.lang.Float.floatToIntBits(16f))
      ?: java.lang.Float.floatToIntBits(16f)
    val color = prefs?.getInt(KEY_BUBBLE_COLOR, 0x80E0E0E0.toInt()) ?: 0x80E0E0E0.toInt()
    val slits = prefs?.getBool(KEY_BUBBLE_SLITS, false) ?: false
    val slitDistance = prefs?.getInt(KEY_BUBBLE_SLIT_DISTANCE, DEFAULT_SLIT_DISTANCE_DP) ?: DEFAULT_SLIT_DISTANCE_DP
    return Settings(
      java.lang.Float.intBitsToFloat(radiusBits),
      color,
      slits,
      slitDistance.coerceAtLeast(0),
    )
  }

  private fun applyTo(holder: WidgetChatListItem, data: ChatListEntry) {
    val adapter = holder.adapter
    val list = adapter.getData().getList()
    val index = list.indexOfFirst { it === data }.takeIf { it >= 0 } ?: list.indexOf(data)
    if (index < 0) return
    if (!isContent(data)) return

    applyRow(holder, data, index, list)

    // Remember this row and re-apply all attached rows after layout so new
    // messages/reactions immediately re-weld and re-corner existing rows.
    rowEntries[holder.itemView] = data
    val view = holder.itemView
    view.post {
      val rv = findRecyclerView(view) ?: return@post
      ensureRefreshObserver(rv)
      scheduleAttachedRefresh(rv)
    }
  }

  private fun ensureRefreshObserver(rv: RecyclerView) {
    if (refreshObservers.containsKey(rv)) return
    val adapter = rv.adapter ?: return
    val obs = object : RecyclerView.AdapterDataObserver() {
      override fun onChanged() = scheduleAttachedRefresh(rv)
      override fun onItemRangeChanged(positionStart: Int, itemCount: Int) = scheduleAttachedRefresh(rv)
      override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) = scheduleAttachedRefresh(rv)
      override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = scheduleAttachedRefresh(rv)
      override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = scheduleAttachedRefresh(rv)
      override fun onItemRangeMoved(positionFrom: Int, positionTo: Int, itemCount: Int) = scheduleAttachedRefresh(rv)
    }
    refreshObservers[rv] = obs
    adapter.registerAdapterDataObserver(obs)
  }

  private fun scheduleAttachedRefresh(rv: RecyclerView) {
    rv.post { refreshAttached(rv) }
    rv.postDelayed({ refreshAttached(rv) }, 100)
    rv.postDelayed({ refreshAttached(rv) }, 300)
    // Late-load rebinds / direct media updates that skip onConfigure heal here
    // without requiring a scroll.
    rv.postDelayed({ refreshAttached(rv) }, 1500)
  }

  /** Re-apply every currently attached content row from the live list, so
   * newly inserted/reaction-updated rows re-weld and re-corner immediately. */
  private fun refreshAttached(rv: RecyclerView) {
    val adapter = rv.adapter as? WidgetChatListAdapter ?: return
    val list = adapter.getData().getList()
    if (list.isEmpty()) return
    for (i in 0 until rv.childCount) {
      val child = rv.getChildAt(i) ?: continue
      val holder = rv.getChildViewHolder(child) as? WidgetChatListItem ?: continue
      val pos = rv.getChildAdapterPosition(child)
      if (pos == RecyclerView.NO_POSITION) continue
      val entry = list.getOrNull(pos) ?: continue
      if (!isContent(entry)) continue
      try { applyRow(holder, entry, pos, list) } catch (t: Throwable) { /* skip one bad row */ }
    }
  }

  private fun findRecyclerView(view: View): RecyclerView? {
    var current: View? = view
    while (current != null) {
      if (current is RecyclerView) return current
      current = current.parent as? View
    }
    return null
  }

  private fun applyRow(
    holder: WidgetChatListItem,
    data: ChatListEntry,
    index: Int,
    list: List<ChatListEntry>,
  ) {
    val settings = currentSettings()
    val itemView = holder.itemView

    // Corners always follow the merged continuity run (same as slits off):
    // top message TL rounded/BL sharp, middles TL&BL sharp, bottom BL rounded/TL sharp.
    val merged = contentRange(list, index, data, false)
    // Layout/welding/slit: split into one bubble per message when slits are on.
    val layout = if (settings.slits) contentRange(list, index, data, true) else merged

    // Visual order: list end is the top, list start is the bottom.
    val visFirst = index == layout.end
    val visLast = index == layout.start
    val firstSegment = index == merged.lastSegment
    val lastSegment = index == merged.firstSegment
    val slit = slitBefore(settings, list, layout, index, data)
    val allRounded = false

    when (data) {
      is MessageEntry -> applyText(
        itemView, data, settings, visFirst, visLast, firstSegment, lastSegment, slit, allRounded,
      )
      is EmbedEntry -> applyEmbed(
        itemView, settings, visFirst, visLast, firstSegment, lastSegment, slit, allRounded,
      )
      is AttachmentEntry -> applyAttachment(
        itemView, settings, visFirst, visLast, firstSegment, lastSegment, slit, allRounded,
      )
      is StickerEntry -> applySticker(
        itemView, settings, visFirst, visLast, firstSegment, lastSegment, slit, allRounded,
      )
    }
  }

  private fun isContent(entry: ChatListEntry): Boolean =
    entry is MessageEntry || entry is EmbedEntry || entry is AttachmentEntry || entry is StickerEntry

  private fun isBlankTextEntry(entry: ChatListEntry): Boolean =
    entry is MessageEntry && entry.message.content.isNullOrBlank()

/** Emoji-only messages (unicode or Discord custom emoji) render without a bubble. */
private fun isEmojiOnlyEntry(entry: ChatListEntry): Boolean =
    entry is MessageEntry && isEmojiOnlyText(entry.message.content ?: "")

private fun isEmojiOnlyText(text: String): Boolean {
  if (text.isBlank()) return false
  // strip Discord custom emoji tags (<:name:id> / <a:name:id>)
  val stripped = CUSTOM_EMOJI.replace(text, "")
  var i = 0
  while (i < stripped.length) {
    val cp = stripped.codePointAt(i)
    i += Character.charCount(cp)
    if (cp == 0x200D || cp == 0x200C || cp == 0x200B || cp == 0x00AD ||
      cp == 0xFE0E || cp == 0xFE0F || cp == 0x20E3 || Character.isWhitespace(cp)) continue
    if (!isEmojiCodePoint(cp)) return false
  }
  return true
}

private fun isEmojiCodePoint(cp: Int): Boolean =
  cp in 0x1F000..0x1FAFF || cp in 0x1FC00..0x1FFFD || cp in 0x1F1E6..0x1F1FF || cp in 0x2600..0x27BF ||
  cp in 0x2B00..0x2BFF || cp in 0x2190..0x21FF || cp in 0x2300..0x23FF ||
  cp in 0x25A0..0x25FF || cp in 0x2700..0x27BF || cp in 0x3030..0x3030 ||
  cp in 0x3297..0x3299 || cp == 0x00A9 || cp == 0x00AE || cp in 0x203C..0x2049 ||
  cp == 0x2122 || cp == 0x00B0

private val CUSTOM_EMOJI = Regex("""<a?:\w+:\d+>""")

private fun isSegmentRow(entry: ChatListEntry): Boolean =
  !isBlankTextEntry(entry) && !isEmojiOnlyEntry(entry)

  private fun authorId(entry: ChatListEntry): Long? = when (entry) {
    is MessageEntry -> entry.message.author.id
    is EmbedEntry -> entry.message.author.id
    is AttachmentEntry -> entry.message.author.id
    is StickerEntry -> entry.message.author.id
    else -> null
  }

/** Discord's own concat decision for this message (private field via reflection). */
  private val minimalField by lazy {
    MessageEntry::class.java.getDeclaredField("isMinimal").apply { isAccessible = true }
  }

  private fun isMinimalEntry(entry: MessageEntry): Boolean = try {
    minimalField.getBoolean(entry)
  } catch (t: Throwable) {
    true
  }

  private fun msgTimeMs(msg: Message): Long = try {
    val t = msg.timestamp ?: return 0L
    val f = t.javaClass.getDeclaredField("dateTimeMillis")
    f.isAccessible = true
    f.getLong(t)
  } catch (t2: Throwable) {
    0L
  }

  private fun messageKey(entry: ChatListEntry): Long? = when (entry) {
    is MessageEntry -> entry.message.id
    is EmbedEntry -> entry.message.id
    is AttachmentEntry -> entry.message.id
    is StickerEntry -> entry.message.id
    else -> null
  }

  /**
   * Content rows forming one continuous bubble. List order is newest-first, so a
   * lower index is newer/visual bottom and a higher index is older/visual top.
   *
   * Rows are clustered by message id (one message can span text + embeds +
   * attachments), then messages are chained. When the newer message has a text
   * row we trust Discord's isMinimal/reply flag; when it has no text row
   * (media/embed/sticker only) we fall back to author + recent time, since those
   * entries carry no concat flag.
   */
  private fun contentRange(
    list: List<ChatListEntry>,
    index: Int,
    data: ChatListEntry,
    splitWithSlits: Boolean,
  ): GroupInfo {
    val key = messageKey(data) ?: return GroupInfo(index, index, index, index)
    val n = list.size

    if (splitWithSlits) {
      // Slits ON: one bubble per message (never weld across messages), but keep
      // all rows of the same message (text/embed/attachment) welded together.
      var start = index
      while (start - 1 >= 0 && messageKey(list[start - 1]) == key) start--
      var end = index
      while (end + 1 < n && messageKey(list[end + 1]) == key) end++
      var firstSegment = -1
      var i = start
      while (i <= end) {
        if (isSegmentRow(list[i])) { firstSegment = i; break }
        i++
      }
      var lastSegment = -1
      i = end
      while (i >= start) {
        if (isSegmentRow(list[i])) { lastSegment = i; break }
        i--
      }
      return GroupInfo(start, end, firstSegment, lastSegment)
    }

    val textEntry = HashMap<Long, MessageEntry>()
    val msgByKey = HashMap<Long, Message>()
    for (i in 0 until n) {
      val e = list[i]
      if (!isContent(e)) continue
      val k = messageKey(e) ?: continue
      val msg = when (e) {
        is MessageEntry -> e.message
        is EmbedEntry -> e.message
        is AttachmentEntry -> e.message
        is StickerEntry -> e.message
        else -> null
      } ?: continue
      msgByKey.putIfAbsent(k, msg)
      if (e is MessageEntry) textEntry.putIfAbsent(k, e)
    }

    fun continuesKeys(newerKey: Long, olderKey: Long): Boolean {
      val newerMsg = msgByKey[newerKey] ?: return false
      val olderMsg = msgByKey[olderKey] ?: return false
      if (newerMsg.author.id != olderMsg.author.id) return false
      if (abs(msgTimeMs(newerMsg) - msgTimeMs(olderMsg)) >= 30L * 60L * 1000L) return false
      val newerEntry = textEntry[newerKey]
      if (newerEntry != null) {
        if (newerEntry.replyData != null) return false
        if (!isMinimalEntry(newerEntry)) return false
      }
      return true
    }

    var start = index // newest end (lower index)
    var end = index   // oldest end (higher index)

    // Expand toward newer rows.
    while (start - 1 >= 0) {
      val prev = list[start - 1]
      if (!isContent(prev)) break
      val pk = messageKey(prev) ?: break
      if (pk == key) { start--; continue }
      if (!continuesKeys(pk, key)) break
      start--
    }
    // Expand toward older rows.
    while (end + 1 < n) {
      val next = list[end + 1]
      if (!isContent(next)) break
      val nk = messageKey(next) ?: break
      if (nk == key) { end++; continue }
      if (!continuesKeys(key, nk)) break
      end++
    }

    var firstSegment = -1
    var i = start
    while (i <= end) {
      if (isSegmentRow(list[i])) { firstSegment = i; break }
      i++
    }
    var lastSegment = -1
    i = end
    while (i >= start) {
      if (isSegmentRow(list[i])) { lastSegment = i; break }
      i--
    }
    return GroupInfo(start, end, firstSegment, lastSegment)
  }

  private fun slitBefore(
    settings: Settings,
    list: List<ChatListEntry>,
    group: GroupInfo,
    index: Int,
    data: ChatListEntry,
  ): Boolean {
    if (!settings.slits) return false
    if (index != group.end) return false // visual top (oldest) of the stack
    return group.end < list.size - 1 // there is an older row above
  }

  private fun applyText(
    itemView: View,
    entry: MessageEntry,
    settings: Settings,
    visFirst: Boolean,
    visLast: Boolean,
    firstSegment: Boolean,
    lastSegment: Boolean,
    slit: Boolean,
    allRounded: Boolean,
  ) {
    if (idText == 0) return
    val text = itemView.findViewById<View>(idText) ?: return
    val state = getState(text, itemView)

    if (isBlankTextEntry(entry)) {
      weldItemView(itemView, state, visFirst, visLast, zeroPadding = true)
      if (!state.hiddenByUs) {
        text.visibility = View.GONE
        state.hiddenByUs = true
        text.requestLayout()
      }
      return
    }
    if (state.hiddenByUs) {
      text.visibility = state.visibility
      state.hiddenByUs = false
    }

    weldItemView(itemView, state, visFirst, visLast, zeroPadding = true)

    val lp = text.layoutParams as? ViewGroup.MarginLayoutParams ?: return
    val clp = text.layoutParams as? ConstraintLayout.LayoutParams
    lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
    lp.marginEnd = rightMarginPx(itemView.context)
    lp.topMargin = when {
      slit -> settings.slitDistancePx
      visFirst -> state.margins.top
      else -> 0
    }
    lp.bottomMargin = if (visLast) state.margins.bottom else 0
    clp?.horizontalBias = 0f
    clp?.constrainedWidth = true

    val emojiSolo = isEmojiOnlyEntry(entry) && visFirst && visLast
    val padH = if (emojiSolo) 0 else dp(PADDING_H_DP)
    val padV = if (emojiSolo) 0 else dp(PADDING_V_DP)
    (text as? TextView)?.setPadding(padH, padV, padH, padV)
    if (isEmojiOnlyEntry(entry)) {
      // Emoji-only message: no bubble fill, but still welded into the stack.
      text.background = GradientDrawable().apply {
        setColor(Color.TRANSPARENT)
        cornerRadii = cornerRadii(settings, firstSegment, lastSegment, allRounded)
      }
    } else {
      text.background = GradientDrawable().apply {
        setColor(settings.color)
        cornerRadii = cornerRadii(settings, firstSegment, lastSegment, allRounded)
      }
    }
    text.requestLayout()
  }

  private fun applyEmbed(
    itemView: View,
    settings: Settings,
    visFirst: Boolean,
    visLast: Boolean,
    firstSegment: Boolean,
    lastSegment: Boolean,
    slit: Boolean,
    allRounded: Boolean,
  ) {
    if (idEmbedCard == 0) return
    val card = itemView.findViewById<MaterialCardView>(idEmbedCard) ?: return
    val state = getState(card, itemView)
    weldItemView(itemView, state, visFirst, visLast, zeroPadding = true)

    val lp = card.layoutParams as? ViewGroup.MarginLayoutParams ?: return
    lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
    lp.marginEnd = rightMarginPx(itemView.context)
    lp.topMargin = when {
      slit -> settings.slitDistancePx
      visFirst -> state.margins.top
      else -> 0
    }
    lp.bottomMargin = if (visLast) state.margins.bottom else 0

    // No bubble fill; keep the corner-radius scheme on the card.
    card.setCardBackgroundColor(Color.TRANSPARENT)
    card.shapeAppearanceModel = cardShape(card, settings, firstSegment, lastSegment, allRounded)
    card.requestLayout()
  }

  private fun applyAttachment(
    itemView: View,
    settings: Settings,
    visFirst: Boolean,
    visLast: Boolean,
    firstSegment: Boolean,
    lastSegment: Boolean,
    slit: Boolean,
    allRounded: Boolean,
  ) {
    val card = if (idAttachmentCard != 0) itemView.findViewById<MaterialCardView>(idAttachmentCard) else null
    val media = if (idAttachmentMedia != 0) itemView.findViewById<InlineMediaView>(idAttachmentMedia) else null
    val target: View = when {
      card != null && card.visibility == View.VISIBLE -> card
      media != null -> media
      else -> return
    }

    val state = getState(target, itemView)
    weldItemView(itemView, state, visFirst, visLast, zeroPadding = true)

    val lp = target.layoutParams as? ViewGroup.MarginLayoutParams ?: return
    lp.marginEnd = rightMarginPx(itemView.context)
    lp.topMargin = when {
      slit -> settings.slitDistancePx
      visFirst -> state.margins.top
      else -> 0
    }
    lp.bottomMargin = if (visLast) state.margins.bottom else 0

    // No bubble fill; corner-radius scheme only.
    if (target is MaterialCardView) {
      target.setCardBackgroundColor(Color.TRANSPARENT)
      target.shapeAppearanceModel = cardShape(target, settings, firstSegment, lastSegment, allRounded)
    } else {
      target.background = GradientDrawable().apply {
        setColor(Color.TRANSPARENT)
        cornerRadii = cornerRadii(settings, firstSegment, lastSegment, allRounded)
      }
    }
    target.requestLayout()
  }

  private fun applySticker(
    itemView: View,
    settings: Settings,
    visFirst: Boolean,
    visLast: Boolean,
    firstSegment: Boolean,
    lastSegment: Boolean,
    slit: Boolean,
    allRounded: Boolean,
  ) {
    // Stickers are raw media: no bubble, no added padding, normal position.
    val state = getState(itemView, itemView)
    weldItemView(itemView, state, visFirst, visLast, zeroPadding = false)

    val lp = itemView.layoutParams as? ViewGroup.MarginLayoutParams ?: return
    lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
    if (slit && visFirst) lp.topMargin = settings.slitDistancePx

    // No bubble fill around the sticker.
    itemView.background = GradientDrawable().apply { setColor(Color.TRANSPARENT) }
    itemView.requestLayout()
  }

  /** Weld rows; for rows we weld (zeroPadding) normalize horizontal geometry
   * so every row shares one left edge, and zero vertical row-spacing. Rows
   * that keep their own horizontal layout (stickers) keep position/size. */
  private fun weldItemView(
    itemView: View,
    state: RowState,
    visFirst: Boolean,
    visLast: Boolean,
    zeroPadding: Boolean,
  ) {
    val lp = itemView.layoutParams as? ViewGroup.MarginLayoutParams ?: return
    val single = visFirst && visLast
    if (zeroPadding) {
      // Text/embed/attachment: force a shared left edge, no per-row drift.
      lp.leftMargin = 0
      lp.rightMargin = 0
      lp.marginStart = 0
      lp.marginEnd = 0
    }
    val padH = if (zeroPadding) 0 else state.itemViewPadding[0]
    // Vertical: single keeps its own; top keeps top spacing, bottom keeps
    // bottom spacing; middle is fully welded.
    val padT = if (single || visFirst) state.itemViewPadding[1] else 0
    val padB = if (single || visLast) state.itemViewPadding[3] else 0
    itemView.setPadding(padH, padT, padH, padB)
    lp.topMargin = if (single || visFirst) state.itemViewMargins.top else 0
    lp.bottomMargin = if (single || visLast) state.itemViewMargins.bottom else 0
    itemView.layoutParams = lp
  }

  /**
   * Zero the root's row-spacing padding/margins so stacked rows weld. The
   * content views keep their native 58dp guideline/marginStart alignment.
   */

  private fun getState(content: View, itemView: View): RowState {
    states[content]?.let { return it }
    val lp = content.layoutParams as? ViewGroup.MarginLayoutParams
    val clp = content.layoutParams as? ConstraintLayout.LayoutParams
    val itemLp = itemView.layoutParams as? ViewGroup.MarginLayoutParams
    val state = RowState(
      content = content,
      itemView = itemView,
      itemViewPadding = intArrayOf(
        itemView.paddingLeft,
        itemView.paddingTop,
        itemView.paddingRight,
        itemView.paddingBottom,
      ),
      itemViewMargins = itemLp?.let(::marginsOf) ?: Margins.ZERO,
      background = content.background,
      padding = intArrayOf(
        content.paddingLeft,
        content.paddingTop,
        content.paddingRight,
        content.paddingBottom,
      ),
      width = lp?.width ?: ViewGroup.LayoutParams.WRAP_CONTENT,
      visibility = content.visibility,
      margins = lp?.let(::marginsOf) ?: Margins.ZERO,
      bias = clp?.horizontalBias,
      constrained = clp?.constrainedWidth,
      cardShape = (content as? MaterialCardView)?.shapeAppearanceModel,
      cardColor = (content as? MaterialCardView)?.let { it.cardBackgroundColor.defaultColor },
    )
    states[content] = state
    return state
  }

  private fun restore(state: RowState) {
    val view = state.content
    view.background = state.background
    view.setPadding(
      state.padding[0],
      state.padding[1],
      state.padding[2],
      state.padding[3],
    )
    if (state.hiddenByUs) {
      view.visibility = state.visibility
      state.hiddenByUs = false
    }
    val lp = view.layoutParams as? ViewGroup.MarginLayoutParams
    if (lp != null) {
      lp.width = state.width
      lp.leftMargin = state.margins.left
      lp.topMargin = state.margins.top
      lp.rightMargin = state.margins.right
      lp.bottomMargin = state.margins.bottom
      lp.marginStart = state.margins.start
      lp.marginEnd = state.margins.end
      if (lp is ConstraintLayout.LayoutParams) {
        state.bias?.let { lp.horizontalBias = it }
        state.constrained?.let { lp.constrainedWidth = it }
      }
      view.layoutParams = lp
    }
    val itemLp = state.itemView.layoutParams as? ViewGroup.MarginLayoutParams
    if (itemLp != null) {
      itemLp.leftMargin = state.itemViewMargins.left
      itemLp.topMargin = state.itemViewMargins.top
      itemLp.rightMargin = state.itemViewMargins.right
      itemLp.bottomMargin = state.itemViewMargins.bottom
      itemLp.marginStart = state.itemViewMargins.start
      itemLp.marginEnd = state.itemViewMargins.end
      state.itemView.layoutParams = itemLp
    }
    state.itemView.setPadding(
      state.itemViewPadding[0],
      state.itemViewPadding[1],
      state.itemViewPadding[2],
      state.itemViewPadding[3],
    )
    (view as? MaterialCardView)?.let { card ->
      state.cardShape?.let { card.shapeAppearanceModel = it }
      state.cardColor?.let { card.setCardBackgroundColor(it) }
    }
    view.requestLayout()
  }

  fun revertAll() {
    for (state in states.values) restore(state)
    states.clear()
    rowEntries.clear()
  }

  private fun marginsOf(lp: ViewGroup.MarginLayoutParams): Margins = Margins(
    lp.leftMargin,
    lp.topMargin,
    lp.rightMargin,
    lp.bottomMargin,
    lp.marginStart,
    lp.marginEnd,
  )

  private fun cardShape(
    card: MaterialCardView,
    settings: Settings,
    firstSegment: Boolean,
    lastSegment: Boolean,
    allRounded: Boolean = false,
  ): ShapeAppearanceModel {
    val radii = cornerRadii(settings, firstSegment, lastSegment, allRounded)
    return card.shapeAppearanceModel.toBuilder().apply {
      setTopLeftCornerSize(radii[0])
      setTopRightCornerSize(radii[2])
      setBottomRightCornerSize(radii[4])
      setBottomLeftCornerSize(radii[6])
    }.build()
  }

  private fun cornerRadii(
      settings: Settings,
      first: Boolean,
      last: Boolean,
      allRounded: Boolean = false,
    ): FloatArray {
    val radius = settings.radiusPx
    if (allRounded) {
      // Standalone bubble (slits/split mode): round every corner.
      return floatArrayOf(
        radius, radius, radius, radius, radius, radius, radius, radius,
      )
    }
    val topLeft = if (first) radius else 0f
    val bottomLeft = if (last) radius else 0f
    // TL, TR, BR, BL (each x,y). Welded stacks: round the right side always,
    // and the left side at the stack's top/bottom (messenger-style continuity).
    return floatArrayOf(
      topLeft, topLeft,
      radius, radius,
      radius, radius,
      bottomLeft, bottomLeft,
    )
  }

  private fun rightMarginPx(context: android.content.Context): Int {
    val id = Utils.getResId("chat_cell_horizontal_spacing_total", "dimen")
    return if (id != 0) context.resources.getDimensionPixelSize(id) else dp(12)
  }

  private fun dp(value: Int): Int = DimenUtils.dpToPx(value)

  private fun safePatch(name: String, block: () -> Unit) {
    try {
      block()
    } catch (_: Exception) {
      // Ignore missing/renamed classes so other patches still register.
    }
  }
}