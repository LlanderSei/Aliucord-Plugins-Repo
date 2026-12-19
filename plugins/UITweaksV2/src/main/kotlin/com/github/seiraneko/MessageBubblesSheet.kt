package com.github.seiraneko

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.aliucord.Utils
import com.aliucord.api.SettingsAPI
import com.aliucord.fragments.InputDialog
import com.aliucord.utils.DimenUtils
import com.aliucord.widgets.BottomSheet
import com.discord.utilities.colors.ColorPickerUtils
import com.discord.views.CheckedSetting
import com.lytefast.flexinput.R
import b.k.a.a.f as ColorPicked

/**
 * Message bubbles customization sheet, following Discord's Account settings
 * row pattern. Rows:
 * - "Corner radius (dp)" with the current value as subtitle and a chevron,
 *   opens an integer InputDialog
 * - "Color (ARGB hex)" with the current hex as subtitle and a color swatch
 *   anchored right, opens Discord's color picker (with alpha)
 * - "Slits between consecutive bubbles" switch: adds a small gap between
   *   consecutive messages from the same user while keeping one bubble width.
 */
internal class MessageBubblesSheet(private val prefs: SettingsAPI) : BottomSheet() {
  private var radiusSub: TextView? = null
  private var colorSub: TextView? = null
  private var swatch: View? = null
  private var slitSub: TextView? = null

  override fun onViewCreated(view: View, bundle: Bundle?) {
    super.onViewCreated(view, bundle)
    val context = requireContext()
    addView(header(context))
    addView(radiusRow(context))
    addView(colorRow(context))
    addView(slitDistanceRow(context))
    addView(slitsSwitch(context))
  }

  override fun onDestroyView() {
    radiusSub = null
    colorSub = null
    swatch = null
    slitSub = null
    super.onDestroyView()
  }

  private fun header(context: android.content.Context): TextView =
    TextView(context, null, 0, R.i.UiKit_Settings_Item_Header).apply {
      text = "Message Bubbles"
      setPaddingRelative(paddingStart, paddingTop, paddingEnd, 0)
    }

  private fun radiusRow(context: android.content.Context): View {
    val sub = TextView(context, null, 0, R.i.UiKit_Settings_Item_SubText).apply {
      text = currentRadius()
      setPadding(0, dp(4), 0, 0)
    }
    radiusSub = sub
    return settingRow(
      context,
      title = "Corner radius (dp)",
      sub = sub,
      trailing = chevron(context),
      onClick = { openRadiusDialog() },
    )
  }

  private fun colorRow(context: android.content.Context): View {
    val sub = TextView(context, null, 0, R.i.UiKit_Settings_Item_SubText).apply {
      text = currentColorHex()
      setPadding(0, dp(4), 0, 0)
    }
    colorSub = sub
    val swatch = swatchView(context, currentColor()).apply {
      layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(16) }
    }
    this.swatch = swatch
    return settingRow(
      context,
      title = "Color (ARGB hex)",
      sub = sub,
      trailing = swatch,
      onClick = { openColorPicker() },
    )
  }

  private fun slitDistanceRow(context: android.content.Context): View {
    val sub = TextView(context, null, 0, R.i.UiKit_Settings_Item_SubText).apply {
      text = currentSlitDistance().toString()
      setPadding(0, dp(4), 0, 0)
    }
    slitSub = sub
    return settingRow(
      context,
      title = "Slit distance (dp)",
      sub = sub,
      trailing = chevron(context),
      onClick = { openSlitDistanceDialog() },
    )
  }

  private fun slitsSwitch(context: android.content.Context): View =
    Utils.createCheckedSetting(
      context,
      CheckedSetting.ViewType.SWITCH,
      "Slits between consecutive bubbles",
      "Small gap between consecutive messages from the same user",
    ).apply {
      isChecked = prefs.getBool(MessageBubbles.KEY_BUBBLE_SLITS, false)
      setOnCheckedListener { checked -> prefs.setBool(MessageBubbles.KEY_BUBBLE_SLITS, checked) }
    }

  /** Discord's account-style row: a label with a subtitle under it, and a trailing view on the right. */
  private fun settingRow(
    context: android.content.Context,
    title: String,
    sub: TextView,
    trailing: View,
    onClick: () -> Unit,
  ): LinearLayout {
    val row = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(dp(16), dp(12), dp(16), dp(12))
      ripple(context, this)
    }
    val texts = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }
    texts.addView(
      TextView(context, null, 0, R.i.UiKit_Settings_Item_Label).apply {
        text = title
        setPadding(0, 0, 0, 0)
      },
    )
    texts.addView(sub)
    row.addView(texts)
    row.addView(trailing)
    row.setOnClickListener { onClick() }
    return row
  }

  private fun ripple(context: android.content.Context, view: View) {
    val value = TypedValue()
    if (
      context.theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true) &&
      value.resourceId != 0
    ) {
      view.setBackgroundResource(value.resourceId)
    }
  }

  private fun chevron(context: android.content.Context): ImageView {
    val value = TypedValue()
    val attribute = Utils.getResId("ic_navigate_next", "attr")
    val drawable = if (
      attribute != 0 && context.theme.resolveAttribute(attribute, value, true) && value.resourceId != 0
    ) {
      ContextCompat.getDrawable(context, value.resourceId)
    } else {
      null
    }
    return ImageView(context).apply {
      setImageDrawable(drawable)
      layoutParams = ViewGroup.LayoutParams(dp(24), dp(24))
    }
  }

  private fun swatchView(context: android.content.Context, color: Int): View =
    View(context).apply {
      background = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
        setStroke(dp(1), outlineColor(color))
      }
    }

  private fun outlineColor(color: Int): Int {
    return if (ColorUtils.calculateLuminance(color) > 0.5) Color.BLACK else Color.WHITE
  }

  private fun dp(value: Int): Int = DimenUtils.dpToPx(value)

  private fun currentRadius(): String {
    val radiusBits = prefs.getInt(MessageBubbles.KEY_BUBBLE_CORNER_RADIUS, java.lang.Float.floatToIntBits(16f))
    return java.lang.Float.intBitsToFloat(radiusBits).toInt().toString()
  }

  private fun currentSlitDistance(): Int =
    prefs.getInt(MessageBubbles.KEY_BUBBLE_SLIT_DISTANCE, 8)

  private fun currentColor(): Int =
    prefs.getInt(MessageBubbles.KEY_BUBBLE_COLOR, 0x80E0E0E0.toInt())

  private fun currentColorHex(): String = String.format("#%08X", currentColor())

  // Corner radius input dialog (integer).
  private fun openRadiusDialog() {
    val dialog = InputDialog()
    dialog.setTitle("Corner radius")
    dialog.setDescription("Corner radius of message bubbles, in dp.")
    dialog.setPlaceholderText("16")
    dialog.setInputType(InputType.TYPE_CLASS_NUMBER)
    dialog.setOnDialogShownListener {
      val editText = dialog.inputLayout.editText
      val radiusBits = prefs.getInt(MessageBubbles.KEY_BUBBLE_CORNER_RADIUS, java.lang.Float.floatToIntBits(16f))
      val radius = java.lang.Float.intBitsToFloat(radiusBits).toInt()
      editText?.setText(radius.toString())
      editText?.setSelection(editText.text.length)
    }
    dialog.setOnOkListener {
      val raw = dialog.input.trim()
      val parsed = if (raw.isEmpty()) {
        null // empty -> default, handled below
      } else {
        raw.toIntOrNull()
      }
      if (parsed != null && parsed < 0) {
        Utils.showToast("Enter a whole number of 0 or more, or leave empty for the default.")
      } else {
        val value = parsed ?: 16
        prefs.setInt(MessageBubbles.KEY_BUBBLE_CORNER_RADIUS, java.lang.Float.floatToIntBits(value.toFloat()))
        radiusSub?.text = currentRadius()
        dialog.dismiss()
      }
    }
    dialog.show(parentFragmentManager, null)
  }

  // Slit distance input dialog (integer dp). Empty uses the default (8).
  private fun openSlitDistanceDialog() {
    val dialog = InputDialog()
    dialog.setTitle("Slit distance")
    dialog.setDescription("Gap between bubbles when slits are on, in dp.")
    dialog.setPlaceholderText("8")
    dialog.setInputType(InputType.TYPE_CLASS_NUMBER)
    dialog.setOnDialogShownListener {
      val editText = dialog.inputLayout.editText
      val current = prefs.getInt(MessageBubbles.KEY_BUBBLE_SLIT_DISTANCE, 8)
      editText?.setText(current.toString())
      editText?.setSelection(editText.text.length)
    }
    dialog.setOnOkListener {
      val raw = dialog.input.trim()
      val parsed = if (raw.isEmpty()) {
        null // empty -> default
      } else {
        raw.toIntOrNull()
      }
      if (parsed != null && parsed < 0) {
        Utils.showToast("Enter a whole number of 0 or more, or leave empty for the default.")
      } else {
        val value = parsed ?: 8
        prefs.setInt(MessageBubbles.KEY_BUBBLE_SLIT_DISTANCE, value)
        slitSub?.text = currentSlitDistance().toString()
        dialog.dismiss()
      }
    }
    dialog.show(parentFragmentManager, null)
  }

  // Discord's own color picker, with the transparency slider, as in the Themes plugin.
  private fun openColorPicker() {
    val context = requireContext()
    val title = Utils.getResId("custom_color", "string")
    val picker = ColorPickerUtils.INSTANCE.buildColorPickerDialog(context, title, currentColor())
    picker.arguments?.putBoolean("alpha", true)
    picker.k = object : ColorPicked {
      override fun onColorReset(dialogId: Int) {}

      override fun onColorSelected(dialogId: Int, color: Int) {
        prefs.setInt(MessageBubbles.KEY_BUBBLE_COLOR, color)
        colorSub?.text = currentColorHex()
        swatch?.background = swatchBackground(currentColor())
      }

      override fun onDialogDismissed(dialogId: Int) {}
    }
    picker.show(parentFragmentManager, "MessageBubblesColorPicker")
  }

  private fun swatchBackground(color: Int): GradientDrawable =
    GradientDrawable().apply {
      shape = GradientDrawable.OVAL
      setColor(color)
      setStroke(dp(1), outlineColor(color))
    }
}
