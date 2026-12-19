package com.github.seiraneko

import android.content.Context
import com.aliucord.annotations.AliucordPlugin
import com.aliucord.entities.Plugin

// Parent plugin for UI tweaks. Each tweak lives in its own component file
// and is registered from start(); see HorizontalGuilds for the horizontal
// server bar.
@AliucordPlugin(
  requiresRestart = true, // Whether your plugin requires a restart after being installed/updated
)
@Suppress("unused")
class UITweaksV2 : Plugin() {
  init {
    settingsTab = Plugin.SettingsTab(UITweaksSettings::class.java)
    instance = this
  }

  override fun start(context: Context) {
    HorizontalGuilds.register(patcher, settings)
    StickyDms.register(patcher, settings)
    HideDmUsers.register(patcher, settings)
    DmNumberBadges.register(patcher, settings)
    MessageActionGrid.register(patcher, settings)
    MessageBubbles.register(patcher, settings)
  }

  override fun stop(context: Context) {
    // Restore original layouts before removing patches.
    HorizontalGuilds.revertAll()
    StickyDms.revertAll()
    HideDmUsers.revertAll()
    DmNumberBadges.revertAll()
    MessageActionGrid.revertAll()
    MessageBubbles.revertAll()
    patcher.unpatchAll()
  }

  companion object {
    internal lateinit var instance: UITweaksV2
  }
}
