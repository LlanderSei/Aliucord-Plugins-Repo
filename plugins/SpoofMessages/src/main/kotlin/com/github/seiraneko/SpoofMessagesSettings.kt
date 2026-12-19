package com.github.seiraneko

import android.content.Context
import android.text.InputType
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
    addHeader(context, "Spoofing Options")
    val invisibleSwitch = addSwitchRow(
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

    addDivider(context)

    val ignoredCharacters = SpoofMessages.sanitizeIgnoredCharacters(
      prefs.getString(SpoofMessages.KEY_IGNORED_CHARS, ""),
    )
    // Match the ignored-characters row font to the switch rows above it.
    val switchTexts = switchTextViews(invisibleSwitch)
    addCogRow(
      context = context,
      title = "Ignored characters",
      subtitleText = ignoredSubtitle(ignoredCharacters),
      cogDescription = "Set ignored characters",
      titleSource = switchTexts.getOrNull(0),
      subtitleSource = switchTexts.getOrNull(1),
    ) { subtitleView ->
      showIgnoredCharsDialog(prefs) { subtitleView.text = ignoredSubtitle(it) }
    }

    addHeader(context, "Wordlist Options")

    addSwitchRow(
      context = context,
      title = "Wordlist spoofing",
      subtitleText = "Only spoof words in the wordlist",
      checked = prefs.getBool(SpoofMessages.KEY_WORDLIST_ENABLED, false),
      onToggle = { checked ->
        prefs.setBool(SpoofMessages.KEY_WORDLIST_ENABLED, checked)
      },
    )

    addDivider(context)

    addCogRow(
      context = context,
      title = "Wordlist",
      subtitleText = wordlistSubtitle(prefs.getString(SpoofMessages.KEY_WORDLIST, "")),
      cogDescription = "Edit wordlist",
      titleSource = switchTexts.getOrNull(0),
      subtitleSource = switchTexts.getOrNull(1),
    ) { subtitleView ->
      showWordlistDialog(prefs) { subtitleView.text = wordlistSubtitle(it) }
    }

    addDivider(context)

    addSwitchRow(
      context = context,
      title = "Blacklist wordlist",
      subtitleText = "Spoof every word except the wordlist words",
      checked = prefs.getBool(SpoofMessages.KEY_WORDLIST_BLACKLIST, false),
      onToggle = { checked ->
        prefs.setBool(SpoofMessages.KEY_WORDLIST_BLACKLIST, checked)
      },
    )

    addDivider(context)

    addSwitchRow(
      context = context,
      title = "Case-insensitive matching",
      subtitleText = "Match wordlist words regardless of case",
      checked = prefs.getBool(SpoofMessages.KEY_WORDLIST_IGNORE_CASE, false),
      onToggle = { checked ->
        prefs.setBool(SpoofMessages.KEY_WORDLIST_IGNORE_CASE, checked)
      },
    )

    addSwitchRow(
      context = context,
      title = "Invisible spaces only in wordlist",
      subtitleText = "Insert invisible spaces only inside wordlist words",
      checked = prefs.getBool(SpoofMessages.KEY_WORDLIST_SPACES_ONLY, false),
      onToggle = { checked ->
        prefs.setBool(SpoofMessages.KEY_WORDLIST_SPACES_ONLY, checked)
      },
    )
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

  // A settings row without a switch: title + subtitle text on the left and an
  // inline cog icon button on the right. The cog callback receives the
  // subtitle view so it can refresh the text after changing a value.
  private fun addCogRow(
    context: Context,
    title: String,
    subtitleText: String,
    cogDescription: String,
    titleSource: TextView? = null,
    subtitleSource: TextView? = null,
    onCog: (TextView) -> Unit,
  ) {
    val titleView = TextView(context).apply {
      text = title
      if (titleSource != null) {
        typeface = titleSource.typeface
        setTextSize(TypedValue.COMPLEX_UNIT_PX, titleSource.textSize)
        setTextColor(titleSource.currentTextColor)
      } else {
        textSize = 16f
        setTextColor(resolveThemeColor(context, android.R.attr.textColorPrimary))
      }
    }
    val subtitleView = TextView(context).apply {
      text = subtitleText
      if (subtitleSource != null) {
        typeface = subtitleSource.typeface
        setTextSize(TypedValue.COMPLEX_UNIT_PX, subtitleSource.textSize)
        setTextColor(subtitleSource.currentTextColor)
      } else {
        textSize = 14f
        setTextColor(resolveThemeColor(context, android.R.attr.textColorSecondary))
      }
    }
    val textColumn = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      val horizontalPadding = DimenUtils.dpToPx(16)
      val verticalPadding = DimenUtils.dpToPx(8)
      setPadding(horizontalPadding, verticalPadding, DimenUtils.dpToPx(8), verticalPadding)
    }
    textColumn.addView(titleView)
    textColumn.addView(subtitleView)

    val row = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }
    row.addView(
      textColumn,
      LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
    )
    val cogSize = DimenUtils.dpToPx(48)
    row.addView(
      createCogButton(context, cogDescription) { onCog(subtitleView) },
      LinearLayout.LayoutParams(cogSize, cogSize),
    )
    addView(row)
  }

  // Title/subtitle TextViews of a Discord CheckedSetting switch (in
  // traversal order), used to match custom row fonts to the switch rows.
  private fun switchTextViews(root: View): List<TextView> {
    val out = mutableListOf<TextView>()
    fun walk(v: View) {
      if (v is TextView) out.add(v)
      if (v is ViewGroup) {
        for (i in 0 until v.childCount) walk(v.getChildAt(i))
      }
    }
    walk(root)
    return out.filter { it.text.isNotEmpty() }
  }

  private fun createCogButton(
    context: Context,
    description: String,
    onClick: () -> Unit,
  ): ImageButton {
    return ImageButton(context).apply {
      contentDescription = description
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
      setOnClickListener { onClick() }
    }
  }

  private fun resolveThemeColor(context: Context, attr: Int): Int {
    val typedValue = TypedValue()
    return if (context.theme.resolveAttribute(attr, typedValue, true) && typedValue.resourceId != 0) {
      ContextCompat.getColor(context, typedValue.resourceId)
    } else {
      android.graphics.Color.TRANSPARENT
    }
  }

  private fun subtitle(count: Int): String {
    val noun = if (count == 1) "space" else "spaces"
    return "Insert $count invisible $noun between characters"
  }

  private fun holdSubtitle(thresholdMs: Int): String {
    return "Hold send for at least $thresholdMs ms to avoid spoofing"
  }

  private fun ignoredSubtitle(ignoredCharacters: String): String {
    return if (ignoredCharacters.isEmpty()) {
      "No characters are ignored"
    } else {
      "Ignoring: $ignoredCharacters"
    }
  }

  private fun wordlistSubtitle(raw: String): String {
    val sanitized = SpoofMessages.sanitizeWordlist(raw)
    if (sanitized.isEmpty()) {
      return "No words in the wordlist"
    }
    val words = sanitized.split(" ")
    val noun = if (words.size == 1) "word" else "words"
    val preview = words.take(5).joinToString(" ")
    return "${words.size} $noun: $preview" + if (words.size > 5) " …" else ""
  }

  // Wordlist prompt: space-separated words, prefilled with the saved
  // value. Saving an empty field clears the wordlist.
  private fun showWordlistDialog(prefs: SettingsAPI, onSaved: (String) -> Unit) {
    val dialog = InputDialog()
    dialog.setTitle("Wordlist")
    dialog.setDescription(
      "Words separated by spaces. With wordlist spoofing on, only these words are spoofed " +
        "(with blacklist on, every word except these is spoofed). Leave empty to clear the wordlist.",
    )
    dialog.setPlaceholderText("e.g. hello World")
    dialog.setInputType(
      InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
        InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
    )
    dialog.setOnDialogShownListener {
      val editText = dialog.inputLayout.editText
      val current = prefs.getString(SpoofMessages.KEY_WORDLIST, "")
      editText?.setText(current)
      editText?.setSelection(current.length)
    }
    dialog.setOnOkListener {
      val sanitized = SpoofMessages.sanitizeWordlist(dialog.input)
      prefs.setString(SpoofMessages.KEY_WORDLIST, sanitized)
      onSaved(sanitized)
      dialog.dismiss()
    }
    dialog.show(parentFragmentManager, null)
  }

  // Text prompt for the ignored characters. Prefilled with the saved value
  // (already sanitized). Leaving the field empty keeps the current value
  // unchanged; duplicates are accepted and collapsed to single characters
  // when saved, so reopening the prompt shows the deduped form.
  private fun showIgnoredCharsDialog(prefs: SettingsAPI, onSaved: (String) -> Unit) {
    val dialog = InputDialog()
    dialog.setTitle("Ignored characters")
    dialog.setDescription(
      "Characters to leave unspoofed, exactly as typed. Available characters:\n" +
        "${SpoofMessages.availableCharacters}\n" +
        "Duplicates are removed automatically. Leave empty to keep the current list.",
    )
    dialog.setPlaceholderText("e.g. Uk")
    dialog.setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
    dialog.setOnDialogShownListener {
      val editText = dialog.inputLayout.editText
      val current = SpoofMessages.sanitizeIgnoredCharacters(
        prefs.getString(SpoofMessages.KEY_IGNORED_CHARS, ""),
      )
      editText?.setText(current)
      editText?.setSelection(current.length)
    }
    dialog.setOnOkListener {
      val raw = dialog.input
      if (raw.isBlank()) {
        // Emptying the field keeps the current list as is.
        dialog.dismiss()
      } else {
        val sanitized = SpoofMessages.sanitizeIgnoredCharacters(raw)
        prefs.setString(SpoofMessages.KEY_IGNORED_CHARS, sanitized)
        onSaved(sanitized)
        dialog.dismiss()
      }
    }
    dialog.show(parentFragmentManager, null)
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
