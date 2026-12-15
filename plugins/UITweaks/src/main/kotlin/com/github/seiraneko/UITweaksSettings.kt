package com.github.seiraneko

import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import android.widget.TextView
import com.aliucord.Utils
import com.aliucord.fragments.SettingsPage
import com.aliucord.utils.DimenUtils
import com.discord.views.CheckedSetting

// Settings page for UITweaks, opened from the cog button next to the
// plugin in Aliucord's plugin list.
class UITweaksSettings : SettingsPage() {
  override fun onViewBound(view: View) {
    super.onViewBound(view)

    // SettingsPage sets the action bar subtitle to "Aliucord" by default;
    // replace it with this plugin's title and subtitle.
    setActionBarTitle("UITweaks")
    setActionBarSubtitle("Configure UITweaks behavior")

    val context = view.context
    val prefs = UITweaks.instance.settings

    // Every option requires a restart: components snapshot their pref at
    // register() time, so toggling here only saves the preference (the
    // subtitle flag tells the user a restart is needed to apply it).
    fun addSwitch(title: String, subtitle: String, key: String) {
      val switch = Utils.createCheckedSetting(
        context,
        CheckedSetting.ViewType.SWITCH,
        title,
        "$subtitle • Requires restart",
      )
      switch.setChecked(prefs.getBool(key, false))
      switch.setOnCheckedListener { checked ->
        prefs.setBool(key, checked)
      }
      addView(switch)
    }

    // Section header in Discord's settings style (semibold, all caps,
    // header-secondary color) grouping related options.
    fun addHeader(title: String) {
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

    addHeader("Guild Layout Options")
    addSwitch(
      "Horizontal server bar",
      "Move servers above the bottom navigation bar",
      HorizontalGuilds.KEY_HORIZONTAL_GUILD_BAR,
    )
    addSwitch(
      "Sticky DMs button",
      "Keep the DM button pinned at the start of the rail/strip; the divider pins too unless DM users are listed",
      StickyDms.KEY_STICKY_DMS,
    )
    addSwitch(
      "Hide DM users",
      "Hide DM user icons below the divider; the DM button shows a red ping for unread DMs",
      HideDmUsers.KEY_HIDE_DM_USERS,
    )
    addSwitch(
      "DM number badges",
      "Show the total unread mention count on the DM button",
      DmNumberBadges.KEY_DM_NUMBER_BADGES,
    )
    addHeader("Message Options")
    addSwitch(
      "Grid message actions",
      "Show message actions as a grid: five per row, icon above label",
      MessageActionGrid.KEY_MESSAGE_ACTION_GRID,
    )
  }
}
