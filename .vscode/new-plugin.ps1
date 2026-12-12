# Creates a new Aliucord plugin folder under plugins/<PluginName>.
# Invoked by the "Create New Plugin Folder" task in tasks.json.
param(
    [Parameter(Mandatory = $true)]
    [string]$PluginName
)

$ErrorActionPreference = "Stop"

# Package for the generated sources. Keep in sync with the namespace
# configured in plugins/build.gradle.kts.
$Package = "com.github.seiraneko"
$PackagePath = $Package.Replace(".", "/")

$PluginName = $PluginName.Trim()
if ([string]::IsNullOrWhiteSpace($PluginName)) {
    throw "Plugin name is required. Enter a name such as MyPlugin."
}
if ($PluginName -notmatch '^[A-Za-z][A-Za-z0-9_]*$') {
    throw "Invalid plugin name '$PluginName'. Use a PascalCase identifier starting with a letter and containing only letters, digits and underscores (e.g. MyPlugin)."
}

$WorkspaceRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$PluginsDir = Join-Path $WorkspaceRoot "plugins"
$PluginDir = Join-Path $PluginsDir $PluginName

if (Test-Path -LiteralPath $PluginDir) {
    throw "Plugin folder already exists: plugins/$PluginName"
}

$SourceDir = Join-Path $PluginDir "src/main/kotlin/$($PackagePath.Replace('/', [IO.Path]::DirectorySeparatorChar))"
New-Item -ItemType Directory -Path $SourceDir -Force | Out-Null

$BuildGradle = @"
version = "1.0.0" // Plugin version. Increment this to trigger an update
description = "$PluginName plugin!" // Plugin description that will be shown to user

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
"@
# Write UTF-8 without BOM (Set-Content -Encoding UTF8 adds a BOM on Windows PowerShell 5.1)
$Utf8NoBom = New-Object System.Text.UTF8Encoding $false
[System.IO.File]::WriteAllText((Join-Path $PluginDir "build.gradle.kts"), $BuildGradle + "`n", $Utf8NoBom)

$PluginSource = @"
package $Package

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
class $PluginName : Plugin() {
    override fun start(context: Context) {
        // TODO: implement your plugin
        // Learn more: https://github.com/Aliucord/documentation/blob/main/plugin-dev/2_commands.md
    }

    override fun stop(context: Context) {
        // Remove all patches
        patcher.unpatchAll()
    }
}
"@
[System.IO.File]::WriteAllText((Join-Path $SourceDir "$PluginName.kt"), $PluginSource + "`n", $Utf8NoBom)

Write-Host "Created plugin folder: plugins/$PluginName"
Write-Host "  plugins/$PluginName/build.gradle.kts"
Write-Host "  plugins/$PluginName/src/main/kotlin/$PackagePath/$PluginName.kt"
