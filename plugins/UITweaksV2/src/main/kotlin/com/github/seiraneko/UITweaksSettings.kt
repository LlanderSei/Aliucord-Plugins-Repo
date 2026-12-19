package com.github.seiraneko

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.aliucord.Utils
import com.aliucord.api.SettingsAPI
import com.aliucord.fragments.SettingsPage
import com.aliucord.utils.DimenUtils
import com.discord.views.CheckedSetting

// Settings page for UITweaks, opened from the cog button next to the
// plugin in Aliucord's plugin list.
class UITweaksSettings : SettingsPage() {
  override fun onViewBound(view: View) {
    super.onViewBound(view)

    setActionBarTitle("UITweaks")
    setActionBarSubtitle("Configure UITweaks behavior")

    val context = view.context
    val prefs: SettingsAPI = UITweaksV2.instance.settings

    addSectionHeader(context, "Guild Layout Options")
    addSwitchRow(
      context = context,
      title = "Horizontal server bar",
      subtitleText = "Move servers above the bottom navigation bar",
      checked = prefs.getBool(HorizontalGuilds.KEY_HORIZONTAL_GUILD_BAR, false),
      onToggle = { checked ->
        prefs.setBool(HorizontalGuilds.KEY_HORIZONTAL_GUILD_BAR, checked)
      },
    )

    addSectionDivider(context)

    addSwitchRow(
      context = context,
      title = "Sticky DMs button",
      subtitleText = "Keep the DM button pinned at the start of the rail/strip; the divider pins too unless DM users are listed",
      checked = prefs.getBool(StickyDms.KEY_STICKY_DMS, false),
      onToggle = { checked ->
        prefs.setBool(StickyDms.KEY_STICKY_DMS, checked)
      },
    )

    addSectionDivider(context)

    addSwitchRow(
      context = context,
      title = "Hide DM users",
      subtitleText = "Hide DM user icons below the divider; the DM button shows a red ping for unread DMs",
      checked = prefs.getBool(HideDmUsers.KEY_HIDE_DM_USERS, false),
      onToggle = { checked ->
        prefs.setBool(HideDmUsers.KEY_HIDE_DM_USERS, checked)
      },
    )

    addSectionDivider(context)

    addSwitchRow(
      context = context,
      title = "DM number badges",
      subtitleText = "Show the total unread mention count on the DM button",
      checked = prefs.getBool(DmNumberBadges.KEY_DM_NUMBER_BADGES, false),
      onToggle = { checked ->
        prefs.setBool(DmNumberBadges.KEY_DM_NUMBER_BADGES, checked)
      },
    )

    addSectionDivider(context)

    addSectionHeader(context, "Message Options")
    addSwitchRow(
      context = context,
      title = "Grid message actions",
      subtitleText = "Show message actions as a grid: five per row, icon above label",
      checked = prefs.getBool(MessageActionGrid.KEY_MESSAGE_ACTION_GRID, false),
      onToggle = { checked ->
        prefs.setBool(MessageActionGrid.KEY_MESSAGE_ACTION_GRID, checked)
      },
    )

    addSectionDivider(context)

    addSwitchRow(
      context = context,
      title = "Message bubbles",
      subtitleText = bubblesSubtitle(),
      cogDescription = "Customize message bubble appearance (corner radius, color, slits)",
      checked = prefs.getBool(MessageBubbles.KEY_MESSAGE_BUBBLES_ENABLED, false),
      onToggle = { checked ->
        prefs.setBool(MessageBubbles.KEY_MESSAGE_BUBBLES_ENABLED, checked)
        if (!checked) MessageBubbles.revertAll()
      },
      onCog = { _ ->
        MessageBubblesSheet(prefs).show(parentFragmentManager, "MessageBubbles")
      },
    )
  }

  private fun addSectionHeader(context: Context, title: String) {
    val header = TextView(context).apply {
      text = title.uppercase()
      textSize = 13f
      setTypeface(Typeface.DEFAULT, Typeface.BOLD)
      val attrId = Utils.getResId("colorHeaderSecondary", "attr")
      if (attrId != 0) {
        val tv = TypedValue()
        if (context.theme.resolveAttribute(attrId, tv, true)) {
          setTextColor(tv.data)
        }
      }
      setPadding(
        DimenUtils.dpToPx(16), DimenUtils.dpToPx(20),
        DimenUtils.dpToPx(16), DimenUtils.dpToPx(8),
      )
    }
    addView(header)
  }

  private fun addSectionDivider(context: Context) {
    val divider = View(context).apply {
      val attrId = Utils.getResId("dividerHorizontal", "attr")
      if (attrId != 0) {
        val tv = TypedValue()
        if (context.theme.resolveAttribute(attrId, tv, true)) {
          setBackgroundColor(tv.data)
        }
      }
      layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 1,
      )
    }
    addView(divider)
  }

  // One settings row: a Discord switch (title + subtitle) with an inline cog
  // icon button on its right. The cog callback receives the switch so it can
  // refresh the subtitle after changing a value.
  private fun addSwitchRow(
    context: Context,
    title: String,
    subtitleText: String,
    cogDescription: String? = null,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
    onCog: ((CheckedSetting) -> Unit)? = null,
  ): CheckedSetting {
    val switch = Utils.createCheckedSetting(
      context,
      CheckedSetting.ViewType.SWITCH,
      title,
      subtitleText,
    )
    switch.setChecked(checked)
    switch.setOnCheckedListener { onToggle(it) }

    if (onCog == null || cogDescription == null) {
      addView(switch)
      return switch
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
    row.addView(createCogButton(context, cogDescription) { onCog(switch) }, LinearLayout.LayoutParams(cogSize, cogSize))
    addView(row)
    return switch
  }

  private fun createCogButton(
    context: Context,
    description: String,
    onClick: () -> Unit,
  ): ImageButton {
    return ImageButton(context).apply {
      contentDescription = description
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
      setOnClickListener { onClick() }
    }
  }

  private fun bubblesSubtitle(): String {
    val enabled = UITweaksV2.instance.settings.getBool(MessageBubbles.KEY_MESSAGE_BUBBLES_ENABLED, false)
    val radiusBits = UITweaksV2.instance.settings.getInt(MessageBubbles.KEY_BUBBLE_CORNER_RADIUS, java.lang.Float.floatToIntBits(16f))
    val radius = java.lang.Float.intBitsToFloat(radiusBits).toInt()
    val slits = UITweaksV2.instance.settings.getBool(MessageBubbles.KEY_BUBBLE_SLITS, false)
    return if (!enabled) {
      "Customize message bubble appearance (corner radius, color, slits)"
    } else {
      "Corner radius: ${radius}dp${if (slits) ", slits: on" else ""}"
    }
  }
}
