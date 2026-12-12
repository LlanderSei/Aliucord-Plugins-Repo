#!/usr/bin/env bash
# Creates a new Aliucord plugin folder under plugins/<PluginName>.
# Invoked by the "Create New Plugin Folder" task in tasks.json.
set -euo pipefail

# Package for the generated sources. Keep in sync with the namespace
# configured in plugins/build.gradle.kts.
PACKAGE="com.github.seiraneko"
PACKAGE_PATH="${PACKAGE//.//}"

PLUGIN_NAME="${1:-}"
PLUGIN_NAME="$(printf '%s' "$PLUGIN_NAME" | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//')"

if [ -z "$PLUGIN_NAME" ]; then
    echo "Plugin name is required. Enter a name such as MyPlugin." >&2
    exit 1
fi
if ! printf '%s' "$PLUGIN_NAME" | grep -Eq '^[A-Za-z][A-Za-z0-9_]*$'; then
    echo "Invalid plugin name '$PLUGIN_NAME'. Use a PascalCase identifier starting with a letter and containing only letters, digits and underscores (e.g. MyPlugin)." >&2
    exit 1
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
WORKSPACE_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
PLUGIN_DIR="$WORKSPACE_ROOT/plugins/$PLUGIN_NAME"

if [ -e "$PLUGIN_DIR" ]; then
    echo "Plugin folder already exists: plugins/$PLUGIN_NAME" >&2
    exit 1
fi

SOURCE_DIR="$PLUGIN_DIR/src/main/kotlin/$PACKAGE_PATH"
mkdir -p "$SOURCE_DIR"

cat > "$PLUGIN_DIR/build.gradle.kts" <<EOF
version = "1.0.0" // Plugin version. Increment this to trigger an update
description = "$PLUGIN_NAME plugin!" // Plugin description that will be shown to user

aliucord {
    // Changelog of your plugin
    changelog.set(
        """
        # 1.0.0
        * Initial plugin release!
        """.trimIndent(),
    )
    // Image or Gif that will be shown at the top of your changelog page
    // changelogMedia.set("https://cool.png")

    // Add additional authors to this plugin
    // author("Name", 0L, hyperlink = true)
    // author("Name", 0L, hyperlink = true)

    // Excludes this plugin from publishing and global plugin repositories.
    // Set this to false if the plugin is unfinished
    deploy.set(false)

    // Builds and deploys this plugin but excludes this plugin from global plugin repositories.
    // Set this if the plugin has reached EOL but a last update should still occur.
    // deployHidden.set(true)
}
EOF

cat > "$SOURCE_DIR/$PLUGIN_NAME.kt" <<EOF
package $PACKAGE

import android.content.Context
import com.aliucord.annotations.AliucordPlugin
import com.aliucord.entities.Plugin

// Aliucord Plugin annotation. Must be present on the main class of your plugin
// Plugin class. Must extend Plugin and override start and stop
// Learn more: https://github.com/Aliucord/documentation/blob/main/plugin-dev/1_introduction.md#basic-plugin-structure
@AliucordPlugin(
    requiresRestart = false, // Whether your plugin requires a restart after being installed/updated
)
@Suppress("unused")
class $PLUGIN_NAME : Plugin() {
    override fun start(context: Context) {
        // TODO: implement your plugin
        // Learn more: https://github.com/Aliucord/documentation/blob/main/plugin-dev/2_commands.md
    }

    override fun stop(context: Context) {
        // Remove all patches
        patcher.unpatchAll()
    }
}
EOF

echo "Created plugin folder: plugins/$PLUGIN_NAME"
echo "  plugins/$PLUGIN_NAME/build.gradle.kts"
echo "  plugins/$PLUGIN_NAME/src/main/kotlin/$PACKAGE_PATH/$PLUGIN_NAME.kt"
