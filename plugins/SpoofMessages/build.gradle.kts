version = "1.0.2"
description = "SpoofMessages that spoofs your characters into similar characters (ex. AcE != АсЕ). URLs, angle-bracket tokens, mentions, shortcode emojis and email addresses are not spoofed. This plugin is intended for fun and harmless purposes only. Please use responsibly."

aliucord {
    changelog.set(
        """
        # 1.0.2
        * Added a wordlist setting to ignore certain words from being spoofed, including options if the wordlist is blacklisted or whitelisted.

        # 1.0.1
        * Added a setting to ignore certain characters from being spoofed. (ex. "AcE" with "АcE" if "A" is ignored)

        # 1.0.0
        SpoofMessages initial plugin release!
        Spoofs your characters into similar characters (ex. AcE != АсЕ).
        
        * Settings included invisible spaces between characters, and to toggle hold send messages for unspoof threshold.
        
        # User disclaimer: This plugin is intended for fun and harmless purposes only. Please use responsibly.
        """.trimIndent(),
    )
    // Image or Gif that will be shown at the top of your changelog page
    // changelogMedia.set("https://cool.png")

    // Excludes this plugin from publishing and global plugin repositories.
    // Set this to false if the plugin is unfinished
    deploy.set(true)

    // Builds and deploys this plugin but excludes this plugin from global plugin repositories.
    // Set this if the plugin has reached EOL but a last update should still occur.
    // deployHidden.set(true)
}
