package com.github.seiraneko

import android.content.Context
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import com.aliucord.Utils
import com.aliucord.api.SettingsAPI
import com.aliucord.fragments.InputDialog
import com.aliucord.fragments.SettingsPage
import com.aliucord.utils.DimenUtils
import com.discord.views.CheckedSetting

// Settings page for SpoofMessages, opened from the cog button next to the
// plugin in Aliucord's plugin list.
class SpoofMessagesSettings : SettingsPage() {
  override fun onViewBound(view: View) {
    super.onViewBound(view)

    // SettingsPage sets the action bar subtitle to "Aliucord" by default;
    // replace it with this plugin's title and subtitle.
    setActionBarTitle("SpoofMessages")
    setActionBarSubtitle("Configure SpoofMessages behavior")

    val context = view.context
    val prefs = SpoofMessages.instance.settings

    val spaceCount = prefs.getInt(
      SpoofMessages.KEY_INVISIBLE_SPACE_COUNT,
      SpoofMessages.DEFAULT_INVISIBLE_SPACE_COUNT,
    ).coerceAtLeast(1)
    addSwitchRow(
      context = context,
      title = "Invisible spaces",
      subtitleText = subtitle(spaceCount),
      cogDescription = "Set number of invisible spaces",
      checked = prefs.getBool(SpoofMessages.KEY_INVISIBLE_SPACES_ENABLED, false),
      onToggle = { checked ->
        prefs.setBool(SpoofMessages.KEY_INVISIBLE_SPACES_ENABLED, checked)
      },
    ) { switch ->
      showIntDialog(
        prefs = prefs,
        title = "Invisible space count",
        description = "How many invisible spaces (zero-width) to insert between characters. " +
          "Leave empty to reset to ${SpoofMessages.DEFAULT_INVISIBLE_SPACE_COUNT}.",
        key = SpoofMessages.KEY_INVISIBLE_SPACE_COUNT,
        defaultValue = SpoofMessages.DEFAULT_INVISIBLE_SPACE_COUNT,
      ) { switch.setSubtext(subtitle(it)) }
    }

    addDivider(context)

    val holdThreshold = prefs.getInt(
      SpoofMessages.KEY_HOLD_THRESHOLD_MS,
      SpoofMessages.DEFAULT_HOLD_THRESHOLD_MS,
    ).coerceAtLeast(1)
    addSwitchRow(
      context = context,
      title = "Hold to avoid spoofing",
      subtitleText = holdSubtitle(holdThreshold),
      cogDescription = "Set hold threshold",
      checked = prefs.getBool(SpoofMessages.KEY_HOLD_BYPASS_ENABLED, false),
      onToggle = { checked ->
        prefs.setBool(SpoofMessages.KEY_HOLD_BYPASS_ENABLED, checked)
      },
    ) { switch ->
      showIntDialog(
        prefs = prefs,
        title = "Hold threshold",
        description = "How long (in milliseconds) to hold the send button to send a " +
          "message without spoofing. Leave empty to reset to " +
          "${SpoofMessages.DEFAULT_HOLD_THRESHOLD_MS}.",
        key = SpoofMessages.KEY_HOLD_THRESHOLD_MS,
        defaultValue = SpoofMessages.DEFAULT_HOLD_THRESHOLD_MS,
      ) { switch.setSubtext(holdSubtitle(it)) }
    }
  }

  // One settings row: a Discord switch (title + subtitle) with an inline cog
  // icon button on its right. The cog callback receives the switch so it can
  // refresh the subtitle after changing a value.
  private fun addSwitchRow(
    context: Context,
    title: String,
    subtitleText: String,
    cogDescription: String,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
    onCog: (CheckedSetting) -> Unit,
  ) {
    val switch = Utils.createCheckedSetting(
      context,
      CheckedSetting.ViewType.SWITCH,
      title,
      subtitleText,
    )
    switch.setChecked(checked)
    switch.setOnCheckedListener { onToggle(it) }

    val cog = ImageButton(context).apply {
      contentDescription = cogDescription
      // selectableItemBackgroundBorderless is a theme attribute, not a drawable
      // resource ID: resolve it through the theme first (passing the attr ID
      // directly to setBackgroundResource throws Resources$NotFoundException).
      val selectable = TypedValue()
      if (
        context.theme.resolveAttribute(
          android.R.attr.selectableItemBackgroundBorderless,
          selectable,
          true,
        ) && selectable.resourceId != 0
      ) {
        setBackgroundResource(selectable.resourceId)
      }
      val cogResId = Utils.getResId("ic_settings_24dp", "drawable")
      if (cogResId != 0) {
        val drawable = runCatching { ContextCompat.getDrawable(context, cogResId) }.getOrNull()
        if (drawable != null) {
          setImageDrawable(Utils.tintToTheme(drawable))
        }
      }
      setOnClickListener { onCog(switch) }
    }

    val row = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }
    row.addView(
      switch,
      LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
    )
    val cogSize = DimenUtils.dpToPx(48)
    row.addView(cog, LinearLayout.LayoutParams(cogSize, cogSize))
    addView(row)
  }

  private fun subtitle(count: Int): String {
    val noun = if (count == 1) "space" else "spaces"
    return "Insert $count invisible $noun between characters"
  }

  private fun holdSubtitle(thresholdMs: Int): String {
    return "Hold send for at least $thresholdMs ms to avoid spoofing"
  }

  // Integer prompt: prefilled with the current value. Empty input resets to
  // the default; anything that is not an integer >= 1 is rejected with a
  // toast and the dialog stays open.
  private fun showIntDialog(
    prefs: SettingsAPI,
    title: String,
    description: String,
    key: String,
    defaultValue: Int,
    onSaved: (Int) -> Unit,
  ) {
    val dialog = InputDialog()
    dialog.setTitle(title)
    dialog.setDescription(description)
    dialog.setPlaceholderText(defaultValue.toString())
    dialog.setInputType(InputType.TYPE_CLASS_NUMBER)
    dialog.setOnDialogShownListener {
      val editText = dialog.inputLayout.editText
      val current = prefs.getInt(key, defaultValue).coerceAtLeast(1).toString()
      editText?.setText(current)
      editText?.setSelection(current.length)
    }
    dialog.setOnOkListener {
      val raw = dialog.input.trim()
      val parsed = if (raw.isEmpty()) {
        defaultValue
      } else {
        raw.toIntOrNull()
      }
      if (parsed == null || parsed < 1) {
        Utils.showToast("Enter a whole number of 1 or more, or leave empty for $defaultValue.")
      } else {
        prefs.setInt(key, parsed)
        onSaved(parsed)
        dialog.dismiss()
      }
    }
    dialog.show(parentFragmentManager, null)
  }
}
