package com.github.seiraneko

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.aliucord.Utils
import com.aliucord.annotations.AliucordPlugin
import com.aliucord.entities.Plugin
import com.aliucord.patcher.*
import com.discord.api.activity.Activity
import com.discord.api.application.Application
import com.discord.api.message.MessageReference
import com.discord.api.message.activity.MessageActivity
import com.discord.api.message.allowedmentions.MessageAllowedMentions
import com.discord.models.user.User
import com.discord.stores.StoreMessages
import com.discord.utilities.captcha.CaptchaHelper
import com.discord.widgets.chat.input.AppFlexInputViewModel
import com.lytefast.flexinput.fragment.FlexInputFragment

// Spoofs Latin letters in outgoing messages into lookalike characters
// (mostly Cyrillic homoglyphs), e.g. "AcE" is sent as "АсЕ".
// Optionally inserts zero-width spaces between characters, and can skip
// spoofing entirely for sends where the send button was held briefly
// (see plugin settings). URLs, mentions, emoji and code spans/blocks are
// left untouched.
@AliucordPlugin(
  requiresRestart = false, // Whether your plugin requires a restart after being installed/updated
)
@Suppress("unused")
class SpoofMessages : Plugin() {
  init {
    settingsTab = Plugin.SettingsTab(SpoofMessagesSettings::class.java)
    instance = this
  }

  override fun start(context: Context) {
    val prefs = settings
    // Patch StoreMessages.sendMessage(long, User, String content, ...).
    // The content string (args[2]) is used both for the local optimistic
    // message and for the API request, so replacing it here spoofs the
    // message everywhere it appears.
    patcher.before<StoreMessages>(
      "sendMessage",
      Long::class.java,
      User::class.java,
      String::class.java,
      List::class.java,
      List::class.java,
      List::class.java,
      MessageReference::class.java,
      MessageAllowedMentions::class.java,
      Application::class.java,
      Activity::class.java,
      MessageActivity::class.java,
      Long::class.javaObjectType,
      Long::class.javaObjectType,
      Int::class.javaObjectType,
      CaptchaHelper.CaptchaPayload::class.java,
    ) { param ->
      val content = param.args[2] as? String
      if (content != null) {
        // Read prefs on every send so settings changes apply immediately.
        // A qualifying hold on the send button bypasses spoofing for this
        // one send and is consumed here.
        val bypassed = if (prefs.getBool(KEY_HOLD_BYPASS_ENABLED, false)) {
          consumeBypass()
        } else {
          bypassNextSendUntil = 0L
          false
        }
        if (!bypassed) {
          val invisibleSpaces = if (prefs.getBool(KEY_INVISIBLE_SPACES_ENABLED, false)) {
            prefs.getInt(KEY_INVISIBLE_SPACE_COUNT, DEFAULT_INVISIBLE_SPACE_COUNT).coerceAtLeast(1)
          } else {
            0
          }
          val ignoredCharacters = prefs.getString(KEY_IGNORED_CHARS, "").toSet()
          val wordlistIgnoreCase = prefs.getBool(KEY_WORDLIST_IGNORE_CASE, false)
          val wordlist = if (prefs.getBool(KEY_WORDLIST_ENABLED, false)) {
            parseWordlist(prefs.getString(KEY_WORDLIST, ""), wordlistIgnoreCase)
          } else {
            null
          }
          val blacklist = prefs.getBool(KEY_WORDLIST_BLACKLIST, false)
          val spacesOnly = prefs.getBool(KEY_WORDLIST_SPACES_ONLY, false)
          param.args[2] = spoof(
            content,
            invisibleSpaces,
            ignoredCharacters,
            wordlist,
            blacklist,
            wordlistIgnoreCase,
            spacesOnly,
          )
        }
      }
    }

    val sendBtnContainerResId = Utils.getResId("send_btn_container", "id")

    // Track presses on the composer's send button. Holding it for at least
    // the configured threshold marks the next send as bypassed. The touch
    // listener never consumes events, so normal tap-to-send is unaffected.
    patcher.after<FlexInputFragment>(
      "onViewCreated",
      View::class.java,
      Bundle::class.java,
    ) { param ->
      if (sendBtnContainerResId != 0) {
        val root = param.args[0] as? View
        val sendButton = root?.findViewById<View>(sendBtnContainerResId)
        sendButton?.setOnTouchListener { _, event ->
          when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
              sendPressDownTime = event.downTime
              bypassNextSendUntil = 0L
            }
            MotionEvent.ACTION_UP -> {
              if (
                prefs.getBool(KEY_HOLD_BYPASS_ENABLED, false) &&
                sendPressDownTime != 0L &&
                event.eventTime - event.downTime >=
                  prefs.getInt(KEY_HOLD_THRESHOLD_MS, DEFAULT_HOLD_THRESHOLD_MS).coerceAtLeast(1)
              ) {
                bypassNextSendUntil = event.eventTime + BYPASS_EXPIRY_MS
              }
              sendPressDownTime = 0L
            }
            MotionEvent.ACTION_CANCEL -> {
              sendPressDownTime = 0L
              bypassNextSendUntil = 0L
            }
          }
          false
        }
      }
    }

    // Discord shows a tooltip on long-pressing composer buttons and swallows
    // the click. While hold-to-bypass is enabled, return false for the send
    // button so releasing it still sends the message (the touch listener
    // above decides bypass from the measured hold duration). Without this,
    // any hold past the system long-press timeout (~500ms) would never send,
    // making thresholds at or above that unreachable. The send button's
    // tooltip is suppressed while the feature is on; other buttons keep theirs.
    patcher.after<AppFlexInputViewModel>(
      "onToolTipButtonLongPressed",
      View::class.java,
    ) { param ->
      if (
        sendBtnContainerResId != 0 &&
        prefs.getBool(KEY_HOLD_BYPASS_ENABLED, false) &&
        (param.args[0] as? View)?.id == sendBtnContainerResId
      ) {
        param.result = false
      }
    }
  }

  override fun stop(context: Context) {
    // Remove all patches
    patcher.unpatchAll()
  }

  companion object {
    const val KEY_INVISIBLE_SPACES_ENABLED = "invisible_spaces_enabled"
    const val KEY_INVISIBLE_SPACE_COUNT = "invisible_space_count"
    const val DEFAULT_INVISIBLE_SPACE_COUNT = 1
    const val KEY_HOLD_BYPASS_ENABLED = "hold_to_bypass_enabled"
    const val KEY_HOLD_THRESHOLD_MS = "hold_bypass_threshold_ms"
    const val DEFAULT_HOLD_THRESHOLD_MS = 500
    const val KEY_IGNORED_CHARS = "ignored_characters"
    const val KEY_WORDLIST_ENABLED = "wordlist_spoofing_enabled"
    const val KEY_WORDLIST = "wordlist"
    const val KEY_WORDLIST_BLACKLIST = "wordlist_blacklist"
    const val KEY_WORDLIST_IGNORE_CASE = "wordlist_ignore_case"
    const val KEY_WORDLIST_SPACES_ONLY = "wordlist_spaces_only"
    const val ZWSP = '\u200B' // ZERO WIDTH SPACE

    // How long a completed hold stays valid while waiting to be consumed by
    // the send hook (the click-to-send path reaches it asynchronously).
    private const val BYPASS_EXPIRY_MS = 5_000L

    @Volatile private var sendPressDownTime = 0L

    @Volatile private var bypassNextSendUntil = 0L

    private fun consumeBypass(): Boolean {
      val until = bypassNextSendUntil
      bypassNextSendUntil = 0L
      sendPressDownTime = 0L
      return until != 0L && SystemClock.uptimeMillis() <= until
    }

    internal lateinit var instance: SpoofMessages

    // Latin letter -> visually identical homoglyph (Cyrillic, plus the two
    // Greek capitals that are identical to Latin U and Z). Letters without a
    // convincing lookalike are sent unchanged. All replacements are single
    // BMP chars, so message length never changes.
    private val homoglyphs = mapOf(
      'A' to '\u0410', // CYRILLIC CAPITAL LETTER A
      'B' to '\u0412', // CYRILLIC CAPITAL LETTER VE
      'C' to '\u0421', // CYRILLIC CAPITAL LETTER ES
      'E' to '\u0415', // CYRILLIC CAPITAL LETTER IE
      'H' to '\u041D', // CYRILLIC CAPITAL LETTER EN
      'I' to '\u0406', // CYRILLIC CAPITAL LETTER BYELORUSSIAN-UKRAINIAN I
      'J' to '\u0408', // CYRILLIC CAPITAL LETTER JE
      'K' to '\u041A', // CYRILLIC CAPITAL LETTER KA
      'N' to '\u039D', // GREEK CAPITAL LETTER NU
      'M' to '\u041C', // CYRILLIC CAPITAL LETTER EM
      'O' to '\u041E', // CYRILLIC CAPITAL LETTER O
      'P' to '\u0420', // CYRILLIC CAPITAL LETTER ER
      'S' to '\u0405', // CYRILLIC CAPITAL LETTER DZE
      'T' to '\u0422', // CYRILLIC CAPITAL LETTER TE
      'U' to '\u03A5', // GREEK CAPITAL LETTER UPSILON
      'X' to '\u0425', // CYRILLIC CAPITAL LETTER HA
      'Y' to '\u0423', // CYRILLIC CAPITAL LETTER U
      'Z' to '\u0396', // GREEK CAPITAL LETTER ZETA
      'a' to '\u0430', // CYRILLIC SMALL LETTER A
      'c' to '\u0441', // CYRILLIC SMALL LETTER ES
      'e' to '\u0435', // CYRILLIC SMALL LETTER IE
      'i' to '\u0456', // CYRILLIC SMALL LETTER BYELORUSSIAN-UKRAINIAN I
      'j' to '\u0458', // CYRILLIC SMALL LETTER JE
      'k' to '\u043A', // CYRILLIC SMALL LETTER KA
      'o' to '\u043E', // CYRILLIC SMALL LETTER O
      'p' to '\u0440', // CYRILLIC SMALL LETTER ER
      's' to '\u0455', // CYRILLIC SMALL LETTER DZE
      'u' to '\u03C5', // GREEK SMALL LETTER UPSILON
      'x' to '\u0445', // CYRILLIC SMALL LETTER HA
      'y' to '\u0443', // CYRILLIC SMALL LETTER U
    )

    // Characters that can be spoofed (the homoglyph keys), grouped uppercase
    // then lowercase on separate lines. Used as helper text in settings.
    internal val availableCharacters: String
      get() {
        val keys = homoglyphs.keys
        return keys.filter { it.isUpperCase() }.joinToString("") + "\n" +
          keys.filter { it.isLowerCase() }.joinToString("")
      }

    // Canonical form of an ignored-characters value: duplicate characters
    // collapse to their first occurrence, and characters that cannot be
    // spoofed anyway are dropped.
    internal fun sanitizeIgnoredCharacters(raw: String): String {
      val result = StringBuilder()
      val seen = mutableSetOf<Char>()
      for (c in raw) {
        if (c in homoglyphs && seen.add(c)) {
          result.append(c)
        }
      }
      return result.toString()
    }

    // Canonical form of a wordlist value: whitespace-separated words,
    // empties dropped, duplicates collapsed to their first occurrence,
    // rejoined with single spaces.
    internal fun sanitizeWordlist(raw: String): String {
      val seen = mutableSetOf<String>()
      val words = mutableListOf<String>()
      var current: StringBuilder? = null
      fun flush() {
        val word = current?.toString()
        current = null
        if (!word.isNullOrEmpty() && seen.add(word)) {
          words.add(word)
        }
      }
      // Manual split: Regex.split(CharSequence, Int) is missing from
      // Discord's bundled kotlin-stdlib (NoSuchMethodError at runtime).
      for (c in raw) {
        if (c.isWhitespace()) {
          flush()
        } else {
          val sb = current ?: StringBuilder().also { current = it }
          sb.append(c)
        }
      }
      flush()
      return words.joinToString(" ")
    }

    // Wordlist as a lookup set, normalized for case-insensitive matching
    // when requested.
    internal fun parseWordlist(raw: String, ignoreCase: Boolean): Set<String> {
      val sanitized = sanitizeWordlist(raw)
      if (sanitized.isEmpty()) return emptySet()
      val words = sanitized.split(" ")
      return if (ignoreCase) {
        words.mapTo(mutableSetOf()) { it.lowercase() }
      } else {
        words.toSet()
      }
    }

    // Spans that must not be spoofed, in priority order:
    // code blocks and inline code, URLs (scheme, www and bare domains),
    // Discord angle-bracket tokens (<@123>, <@!123>, <@&123>, <#123>,
    // <:name:123>, <a:name:123>, <t:...>), email addresses, plain
    // @mentions, and :shortcode: emoji (requiring at least one letter so
    // times like 12:30:45 are not matched).
    private val preservedSpans = Regex(
      """```[\s\S]*?```|`[^`\n]+`|https?://[^\s<]+|www\.[^\s<]+|<[^>\s]+>|""" +
        """[^\s<>@]+@[^\s<>@]+\.[^\s<>@]+|[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}(?:/[^\s<]*)?|""" +
        """@[A-Za-z0-9_]+|:(?=[A-Za-z0-9_+\-]*[A-Za-z])[A-Za-z0-9_+\-]+:""",
    )

    private fun spoof(
      content: String,
      invisibleSpaceCount: Int,
      ignoredCharacters: Set<Char>,
      wordlist: Set<String>?,
      blacklist: Boolean,
      ignoreCase: Boolean,
      spacesOnly: Boolean,
    ): String {
      if (content.isEmpty()) return content

      val result = StringBuilder(content.length)
      var last = 0
      for (match in preservedSpans.findAll(content, 0)) {
        appendSpoofed(
          result, content, last, match.range.first, invisibleSpaceCount,
          ignoredCharacters, wordlist, blacklist, ignoreCase, spacesOnly,
        )
        result.append(content, match.range.first, match.range.last + 1)
        last = match.range.last + 1
      }
      appendSpoofed(
        result, content, last, content.length, invisibleSpaceCount,
        ignoredCharacters, wordlist, blacklist, ignoreCase, spacesOnly,
      )
      return result.toString()
    }

    private fun appendSpoofed(
      builder: StringBuilder,
      text: String,
      from: Int,
      to: Int,
      invisibleSpaceCount: Int,
      ignoredCharacters: Set<Char>,
      wordlist: Set<String>?,
      blacklist: Boolean,
      ignoreCase: Boolean,
      spacesOnly: Boolean,
    ) {
      var prevCodePoint = -1
      // Consecutive regional indicators ending at prevCodePoint (for flag pairs).
      var regionalIndicatorRun = 0
      // Wordlist decisions per whitespace-delimited word in [from, to):
      // whitelist spoofs only listed words; blacklist spoofs all but listed.
      val words = mutableListOf<Triple<Int, Int, Boolean>>()
      val wordFlags = if (wordlist != null) IntArray(to - from) else null
      if (wordlist != null) {
        var wordStart = -1
        var j = from
        while (j <= to) {
          val atEnd = j == to
          if (!atEnd && !text[j].isWhitespace()) {
            if (wordStart == -1) wordStart = j
          } else if (wordStart != -1) {
            val rawWord = text.substring(wordStart, j)
            val normalized = if (ignoreCase) rawWord.lowercase() else rawWord
            val inList = normalized in wordlist
            val pass = if (blacklist) !inList else inList
            words.add(Triple(wordStart, j, pass))
            for (k in wordStart until j) wordFlags!![k - from] = if (pass) 1 else -1
            wordStart = -1
          }
          j++
        }
      }
      var i = from
      var prevIdx = from
      while (i < to) {
        // Decode one code point manually (Character.codePointAt's
        // CharSequence overload is not available in the Android stub).
        val first = text[i]
        val codePoint = if (first in '\uD800'..'\uDBFF' && i + 1 < to && text[i + 1] in '\uDC00'..'\uDFFF') {
          0x10000 + ((first.code - 0xD800) shl 10) + (text[i + 1].code - 0xDC00)
        } else {
          first.code
        }
        if (
          prevCodePoint != -1 && invisibleSpaceCount > 0 &&
          shouldInsertBetween(prevCodePoint, codePoint, regionalIndicatorRun)
        ) {
          // Spaces-only mode: only insert inside passing words on both
          // sides of the gap; otherwise every gap in spoofable text gets
          // spaces regardless of wordlist membership.
          val allowSpace = if (spacesOnly) {
            wordFlags!![prevIdx - from] == 1 && wordFlags!![i - from] == 1
          } else true
          if (allowSpace) repeat(invisibleSpaceCount) { builder.append(ZWSP) }
        }
        if (codePoint < 128) {
          val c = codePoint.toChar()
          // Ignored characters are sent exactly as typed; wordlist rules
          // decide whether this word is spoofed at all.
          val spoofWord = if (wordlist != null) {
            wordFlags!![i - from] != -1
          } else true
          builder.append(
            if (c in ignoredCharacters || !spoofWord) c else homoglyphs[c] ?: c,
          )
        } else {
          builder.appendCodePoint(codePoint)
        }
        regionalIndicatorRun = if (isRegionalIndicator(codePoint)) regionalIndicatorRun + 1 else 0
        prevCodePoint = codePoint
        prevIdx = i
        i += Character.charCount(codePoint)
      }
    }

    // Never insert between code points that belong to a single grapheme
    // cluster (combining marks, ZWJ sequences, flag pairs, CRLF, ...),
    // which a stray zero-width space would visibly break apart.
    private fun shouldInsertBetween(prev: Int, current: Int, regionalIndicatorRun: Int): Boolean {
      if (prev == ZWSP.code || current == ZWSP.code) return false
      if (prev == '\r'.code && current == '\n'.code) return false
      if (prev == 0x200D || current == 0x200D) return false // ZERO WIDTH JOINER
      val type = Character.getType(current)
      if (
        type == Character.NON_SPACING_MARK.toInt() ||
        type == Character.COMBINING_SPACING_MARK.toInt() ||
        type == Character.ENCLOSING_MARK.toInt()
      ) {
        return false
      }
      if (current in 0x1F3FB..0x1F3FF) return false // emoji skin tone modifiers
      if (current in 0xE0020..0xE007F || current == 0xE0001) return false // tag characters
      if (isRegionalIndicator(prev) && isRegionalIndicator(current) && regionalIndicatorRun % 2 == 1) {
        return false
      }
      return true
    }

    private fun isRegionalIndicator(codePoint: Int) = codePoint in 0x1F1E6..0x1F1FF
  }
}
