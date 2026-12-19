version = "1.0.3"
description = "Certain UI Tweaks such as: Horizontal Guild Rails, Sticky DM button, Hide User DMs, Number Badge on DMs button, and other stuff can be added in the future, idk."

aliucord {
    changelog.set(
        """
        # 1.0.3
        * Added Message bubbles option under Message Options
        * Message bubbles customization: Corner radius, color (ARGB), slit distance and slit toggle for bubbles

        # 1.0.2
        * Update the plugin's setting to show grouped options for better organization.
        * Added an option for message action to be displayed in a grid instead of a list.

        # 1.0.1
        * Added an animation for the Horizontal server bar.
        * Fixed Sticky DMs button having a stale state.
        * Fixed Horizontal server bar not restoring in rare cases such as theme changing or account switching.
        * Fixed long pressing Sticky DMs button that leads to crash.

        # 1.0.0
        Initial release for UITweaks.
        Allows you to tweak certain UI, this release has the following tweaks:
        - Horizontal Guild Rails 
        - Sticky DM button
        - Hide User DMs
        - Number Badge on DMs button
        """.trimIndent(),
    )
    // Image or Gif that will be shown at the top of your changelog page
    // changelogMedia.set("https://cool.png")

    // Add additional authors to this plugin
    // author("Name", 0L, hyperlink = true)
    // author("Name", 0L, hyperlink = true)

    // Excludes this plugin from publishing and global plugin repositories.
    // Set this to false if the plugin is unfinished
    deploy.set(true)

    // Builds and deploys this plugin but excludes this plugin from global plugin repositories.
    // Set this if the plugin has reached EOL but a last update should still occur.
    // deployHidden.set(true)
}