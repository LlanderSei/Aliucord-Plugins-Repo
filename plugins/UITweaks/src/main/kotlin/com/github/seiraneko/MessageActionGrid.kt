package com.github.seiraneko

import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.drawable.DrawableCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.RecyclerView
import com.aliucord.Utils
import com.aliucord.api.PatcherAPI
import com.aliucord.api.SettingsAPI
import com.aliucord.patcher.*
import com.aliucord.utils.DimenUtils
import com.discord.widgets.chat.list.actions.WidgetChatListActions
import java.util.WeakHashMap

/**
 * Lays out the message actions sheet (long-press a message) as a grid:
 * five action cells per row, icon on top with its label centered below
 * it (multi-word labels wrap onto stacked lines). The emoji reaction
 * row at the top is left untouched. Original children/params/text
 * states are saved per container and restored on revert.
 */
object MessageActionGrid {
  private const val TAG = "UITweaks"

  const val KEY_MESSAGE_ACTION_GRID = "message_action_grid"

  private const val TAG_GRID_ROW = "uitweaks_message_action_grid_row"
  private const val TAG_GRID_DIVIDER = "uitweaks_message_action_grid_divider"
  private const val COLUMNS = 5

  @Volatile private var prefs: SettingsAPI? = null

  // Snapshot taken at register(): the setting requires a restart to apply.
  @Volatile private var enabledSnapshot = false

  private val actionsContainerResId by lazy { Utils.getResId("dialog_chat_actions_container", "id") }
  private val dividerColorAttr by lazy { Utils.getResId("dividerColor", "attr") }

  private class TextState(
    val drawablesRelative: Array<Drawable?>?,
    val compoundDrawablePadding: Int,
    val gravity: Int,
    val textAlignment: Int,
    val maxLines: Int,
    val singleLine: Boolean,
    val ellipsize: TextUtils.TruncateAt?,
    val paddingStart: Int,
    val paddingTop: Int,
    val paddingEnd: Int,
    val paddingBottom: Int,
  )

  private class WrapperRecord(
    val wrapper: ViewGroup,
    val children: List<Pair<View, ViewGroup.LayoutParams>>,
  )

  private class SavedGrid(
    val children: List<Pair<View, ViewGroup.LayoutParams>>,
    val textStates: WeakHashMap<TextView, TextState>,
    val wrappers: List<WrapperRecord>,
  )

  private val savedContainers = WeakHashMap<LinearLayout, SavedGrid>()
  private val listeningContainers: MutableSet<View> =
    java.util.Collections.newSetFromMap(WeakHashMap<View, Boolean>())
  private val childSignatures = WeakHashMap<LinearLayout, Long>()
  private var transforming = false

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
    enabledSnapshot = pluginPrefs.getBool(KEY_MESSAGE_ACTION_GRID, false)

    safePatch("messageActionGrid") {
      patcher.after<WidgetChatListActions>(
        "configureUI",
        WidgetChatListActions.Model::class.java,
      ) { param ->
        if (!enabled()) return@after
        val fragment = param.thisObject as? Fragment ?: return@after
        val container = fragment.view?.findViewById<LinearLayout>(actionsContainerResId)
          ?: return@after
        // Defer one frame so other plugins' configureUI hooks (which may
        // add their own action items) have run before we restructure.
        container.post { transform(container) }
      }
    }
  }

  /** Applies or removes the grid for the actions sheet under [root]. */
  fun setEnabled(root: View, enabledNow: Boolean) {
    val container = root.findViewById<LinearLayout>(actionsContainerResId) ?: return
    if (enabledNow) {
      transform(container)
    } else {
      revert(container)
    }
  }

  /** Restores every transformed actions container. */
  fun revertAll() {
    for (container in savedContainers.keys.toList()) {
      revert(container)
    }
  }

  private fun transform(container: LinearLayout) {
    if (transforming) return
    transforming = true
    try {
      if (!enabled()) return
      if (!savedContainers.containsKey(container)) {
        savedContainers[container] = saveContainer(container)
      }
      registerChildAttachListener(container)
      val actions = mutableListOf<TextView>()
      val iconOverrides = mutableMapOf<TextView, Pair<Drawable?, ColorStateList?>>()
      var emojiChild: View? = null
      for (i in 0 until container.childCount) {
        val child = container.getChildAt(i)
        when {
          child.tag == TAG_GRID_ROW && child is LinearLayout -> {
            for (j in 0 until child.childCount) {
              (child.getChildAt(j) as? TextView)?.let { actions.add(it) }
            }
          }
          child.tag == TAG_GRID_DIVIDER -> {
            // Recreated below.
          }
          child is TextView -> actions.add(child)
          child is RecyclerView -> {
            if (emojiChild == null) emojiChild = child
          }
          child is ViewGroup -> {
            // Wrapper-shaped actions added by other plugins: an icon
            // ImageView next to a label TextView. Extract the label and
            // promote the icon to its top compound drawable.
            val tv = firstTextView(child)
            val iv = firstImageView(child)
            if (tv != null) {
              actions.add(tv)
              if (iv != null) {
                iconOverrides[tv] = Pair(iv.drawable, iv.imageTintList)
              }
            }
          }
        }
      }
      // Detach every action, wrapper child, previous row and divider.
      for (child in childrenOf(container)) {
        if (
          child.tag == TAG_GRID_ROW || child.tag == TAG_GRID_DIVIDER ||
          child is TextView
        ) {
          if (child is TextView) {
            (child.parent as? ViewGroup)?.removeView(child)
          }
          container.removeView(child)
        }
      }
      for (tv in actions) {
        (tv.parent as? ViewGroup)?.removeView(tv)
      }
      val visible = actions.filter { it.visibility != View.GONE }
      val gone = actions.filter { it.visibility == View.GONE }
      visible.forEach { cell ->
        val resource = iconOverrides[cell]
        restyleCell(cell, resource?.first, resource?.second)
      }
      var rowIndex = (emojiChild?.let { container.indexOfChild(it) + 1 } ?: 0)
        .coerceIn(0, container.childCount)
      // Divider between the emoji row and the actions grid.
      if (emojiChild != null && emojiChild.visibility != View.GONE) {
        val divider = createDivider(container)
        container.addView(divider, rowIndex++, dividerParams())
      }
      visible.chunked(COLUMNS).forEach { chunk ->
        val row = LinearLayout(container.context).apply {
          tag = TAG_GRID_ROW
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_HORIZONTAL
        }
        chunk.forEach { cell ->
          (cell.parent as? ViewGroup)?.removeView(cell)
          cell.layoutParams = LinearLayout.LayoutParams(
            0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            1f,
          )
          row.addView(cell)
        }
        container.addView(
          row,
          rowIndex++,
          LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
          ),
        )
      }
      for (item in gone) {
        (item.parent as? ViewGroup)?.removeView(item)
        if (item.parent == null) {
          container.addView(item)
        }
      }
    } catch (e: Exception) {
      Log.e(TAG, "Failed message action grid transform", e)
    } finally {
      childSignatures[container] = childSignature(container)
      transforming = false
    }
  }

  private fun firstTextView(group: ViewGroup): TextView? {
    for (i in 0 until group.childCount) {
      val child = group.getChildAt(i)
      if (child is TextView) return child
    }
    return null
  }

  private fun firstImageView(group: ViewGroup): android.widget.ImageView? {
    for (i in 0 until group.childCount) {
      val child = group.getChildAt(i)
      if (child is android.widget.ImageView) return child
    }
    return null
  }

  private fun createDivider(container: LinearLayout): View {
    return View(container.context).apply {
      tag = TAG_GRID_DIVIDER
      background = android.graphics.drawable.ColorDrawable(dividerColor(container.context))
    }
  }

  private fun dividerParams(): LinearLayout.LayoutParams {
    return LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT,
      DimenUtils.dpToPx(1),
    ).apply {
      marginStart = DimenUtils.dpToPx(16)
      marginEnd = DimenUtils.dpToPx(16)
      topMargin = DimenUtils.dpToPx(8)
      bottomMargin = DimenUtils.dpToPx(12)
    }
  }

  private fun dividerColor(context: android.content.Context): Int {
    val attrId = dividerColorAttr
    if (attrId != 0) {
      val tv = TypedValue()
      if (context.theme.resolveAttribute(attrId, tv, true)) {
        return tv.data
      }
    }
    return 0xFF2E2F34.toInt()
  }

  // Other plugins may add action items after our transform ran (async
  // store emissions); re-transform when the direct-child structure
  // changes (new items from other plugins), tracked via a cheap signature.
  private fun registerChildAttachListener(container: LinearLayout) {
    if (!listeningContainers.add(container)) return
    container.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
      if (transforming) return@addOnLayoutChangeListener
      if (!savedContainers.containsKey(container)) return@addOnLayoutChangeListener
      val signature = childSignature(container)
      if (signature != childSignatures[container]) {
        childSignatures[container] = signature
        container.post { transform(container) }
      }
    }
  }

  private fun childSignature(container: LinearLayout): Long {
    var hash = container.childCount.toLong()
    fun visit(view: View) {
      hash = hash * 31 + System.identityHashCode(view)
      if (view is TextView) {
        // Another plugin re-applying its start drawable to an action cell
        // (top becomes null) must retrigger the transform, even though
        // the direct-child identities are unchanged.
        val top = view.compoundDrawablesRelative.getOrNull(1)
          ?: view.compoundDrawables.getOrNull(1)
        hash = hash * 31 + (if (top != null) 1 else 0)
      }
      if (view is ViewGroup) {
        for (i in 0 until view.childCount) {
          visit(view.getChildAt(i))
        }
      }
    }
    for (i in 0 until container.childCount) {
      visit(container.getChildAt(i))
    }
    return hash
  }

  private fun restyleCell(
    text: TextView,
    overrideDrawable: Drawable?,
    overrideTint: ColorStateList?,
  ) {
    var topDrawable: Drawable? = overrideDrawable
    if (topDrawable != null) {
      val w = if (topDrawable.intrinsicWidth > 0) {
        topDrawable.intrinsicWidth
      } else {
        DimenUtils.dpToPx(24)
      }
      val h = if (topDrawable.intrinsicHeight > 0) {
        topDrawable.intrinsicHeight
      } else {
        DimenUtils.dpToPx(24)
      }
      topDrawable.setBounds(0, 0, w, h)
      if (overrideTint != null) {
        try {
          DrawableCompat.setTintList(topDrawable.mutate(), overrideTint)
        } catch (e: Exception) {
          // Keep the untinted drawable.
        }
      }
    } else {
      topDrawable = text.compoundDrawablesRelative.getOrNull(0)
        ?: text.compoundDrawables.getOrNull(0)
        ?: text.compoundDrawablesRelative.getOrNull(2)
        ?: text.compoundDrawables.getOrNull(2)
        ?: text.compoundDrawablesRelative.getOrNull(1)
        ?: text.compoundDrawables.getOrNull(1)
        ?: text.compoundDrawablesRelative.getOrNull(3)
        ?: text.compoundDrawables.getOrNull(3)
    }
    if (topDrawable != null) {
      text.setCompoundDrawablesRelative(null, topDrawable, null, null)
    }
    text.compoundDrawablePadding = DimenUtils.dpToPx(4)
    text.gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
    text.textAlignment = View.TEXT_ALIGNMENT_CENTER
    text.setSingleLine(false)
    text.maxLines = 3
    text.ellipsize = null
    text.setPadding(
      DimenUtils.dpToPx(4), DimenUtils.dpToPx(8),
      DimenUtils.dpToPx(4), DimenUtils.dpToPx(8),
    )
  }

  private fun saveContainer(container: LinearLayout): SavedGrid {
    val children = mutableListOf<Pair<View, ViewGroup.LayoutParams>>()
    val textStates = WeakHashMap<TextView, TextState>()
    val wrappers = mutableListOf<WrapperRecord>()
    for (i in 0 until container.childCount) {
      val child = container.getChildAt(i)
      val lp = child.layoutParams ?: continue
      children.add(Pair(child, copyParams(lp)))
      if (child is TextView) {
        textStates[child] = saveTextState(child)
      } else if (child is ViewGroup && child !is RecyclerView) {
        val inner = mutableListOf<Pair<View, ViewGroup.LayoutParams>>()
        for (j in 0 until child.childCount) {
          val innerChild = child.getChildAt(j)
          val innerLp = innerChild.layoutParams ?: continue
          inner.add(Pair(innerChild, copyParams(innerLp)))
          if (innerChild is TextView) {
            textStates[innerChild] = saveTextState(innerChild)
          }
        }
        wrappers.add(WrapperRecord(child, inner))
      }
    }
    return SavedGrid(children, textStates, wrappers)
  }

  private fun copyParams(lp: ViewGroup.LayoutParams): ViewGroup.LayoutParams {
    return try {
      LinearLayout.LayoutParams(lp)
    } catch (e: Exception) {
      ViewGroup.LayoutParams(lp.width, lp.height)
    }
  }

  private fun saveTextState(text: TextView): TextState {
    return TextState(
      drawablesRelative = text.compoundDrawablesRelative?.copyOf(),
      compoundDrawablePadding = text.compoundDrawablePadding,
      gravity = text.gravity,
      textAlignment = text.textAlignment,
      maxLines = text.maxLines,
      singleLine = text.isSingleLine,
      ellipsize = text.ellipsize,
      paddingStart = text.paddingStart,
      paddingTop = text.paddingTop,
      paddingEnd = text.paddingEnd,
      paddingBottom = text.paddingBottom,
    )
  }

  private fun revert(container: LinearLayout) {
    val saved = savedContainers.remove(container) ?: return
    try {
      for (child in childrenOf(container)) {
        container.removeView(child)
      }
      for ((view, params) in saved.children) {
        (view.parent as? ViewGroup)?.removeView(view)
        view.layoutParams = params
        container.addView(view)
      }
      for ((text, state) in saved.textStates) {
        restoreTextState(text, state)
      }
      for (record in saved.wrappers) {
        val wrapper = record.wrapper
        for (child in childrenOf(wrapper)) {
          wrapper.removeView(child)
        }
        for ((innerView, innerParams) in record.children) {
          (innerView.parent as? ViewGroup)?.removeView(innerView)
          innerView.layoutParams = innerParams
          wrapper.addView(innerView)
        }
      }
    } catch (e: Exception) {
      Log.e(TAG, "Failed message action grid revert", e)
    }
  }

  private fun restoreTextState(text: TextView, state: TextState) {
    val d = state.drawablesRelative
    text.setCompoundDrawablesRelative(
      d?.getOrNull(0), d?.getOrNull(1), d?.getOrNull(2), d?.getOrNull(3),
    )
    text.compoundDrawablePadding = state.compoundDrawablePadding
    text.gravity = state.gravity
    text.textAlignment = state.textAlignment
    text.setSingleLine(state.singleLine)
    text.maxLines = state.maxLines
    text.ellipsize = state.ellipsize
    text.setPaddingRelative(
      state.paddingStart, state.paddingTop, state.paddingEnd, state.paddingBottom,
    )
  }

  private fun childrenOf(container: ViewGroup): List<View> {
    val out = mutableListOf<View>()
    for (i in 0 until container.childCount) {
      out.add(container.getChildAt(i))
    }
    return out
  }
}
