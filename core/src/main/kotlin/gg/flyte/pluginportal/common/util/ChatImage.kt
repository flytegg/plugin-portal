package gg.flyte.pluginportal.common.util

import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.types.*
import gg.flyte.pluginportal.common.types.enums.ServerPlatform
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.minimessage.MiniMessage
import java.awt.Color
import java.awt.image.BufferedImage
import java.net.URL
import javax.imageio.ImageIO

object ChatImage {

    private fun getImage(imageURL: String?): BufferedImage = runCatching {
        return ImageIO.read(URL(imageURL))
    }.getOrElse { getImage("https://cdn.internal.flyte.gg/plugin-portal/favicon.png") }


    private fun imageToChat(image: BufferedImage): String {
        val sb = StringBuilder()

        val grid = createImageGrid(image, 12, 12)

        for (row in grid) {
            for (cell in row) {
                val color = getAverageColor(cell)
                val chatColor = String.format("<#%02x%02x%02x>", color.red, color.green, color.blue)
                sb.append(chatColor).append("█")
            }
            sb.append("\n")
        }

        return sb.toString().removeSuffix("\n")
    }

    fun getImageLines(imageURL: String) = imageToChat(
        getImage(imageURL)
    ).split("\n").toMutableList()

    class ImageTextBuilder(imageURL: String) {

        private val originalLines = getImageLines(imageURL).map { translate(it) }

        private val lines = originalLines.toMutableList()

        fun setLine(line: Int, text: Component): ImageTextBuilder {
            lines[line] = originalLines[line].append(Component.space()).append(text)
            return this
        }

        fun appendLine(line: Int, text: Component): ImageTextBuilder {
            lines[line].append(text)
            return this
        }

        fun prependLine(line: Int, text: Component): ImageTextBuilder {
            lines[line] = text.append(lines[line])
            return this
        }

        fun getFullLine(index: Int) = lines[index]
        fun getImageLine(index: Int) = originalLines[index]

        fun build(): Component {
            var component = Component.empty()
            lines.forEachIndexed { index, line ->
                component = component.append(line)
                if (index != lines.size - 1) component = component.append(Component.newline())
            }
            return component
        }

    }

}

/**
 * Gets the average color of the given image.
 *
 * @param image The BufferedImage to get the average color of.
 * @return The average color of the image.
 */
fun getAverageColor(image: BufferedImage): Color {
    val (sumR, sumG, sumB) = image.getRGB(0, 0, image.width, image.height, null, 0, image.width).asSequence()
        .map { Color(it) }.fold(Triple(0, 0, 0)) { (r, g, b), color ->
            Triple(r + color.red, g + color.green, b + color.blue)
        }

    val pixelCount = image.width * image.height
    return Color(sumR / pixelCount, sumG / pixelCount, sumB / pixelCount)
}


/**
 * Creates a grid of images from the given image.
 *
 * @param image The BufferedImage to create a grid from.
 * @param rows The number of rows to create in the grid.
 * @param cols The number of columns to create in the grid.
 * @return A 2D array of BufferedImages.
 */
fun createImageGrid(image: BufferedImage, rows: Int, cols: Int): Array<Array<BufferedImage>> {
    val blackedImage = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
    val graphics = blackedImage.createGraphics()
    graphics.drawImage(image, 0, 0, null)
    graphics.dispose()

    val chunkWidth = image.width / cols
    val chunkHeight = image.height / rows
    val chunks = Array(rows) { Array(cols) { BufferedImage(chunkWidth, chunkHeight, BufferedImage.TYPE_INT_RGB) } }

    for (row in 0 until rows) {
        for (col in 0 until cols) {
            chunks[row][col] = blackedImage.getSubimage(
                col * chunkWidth, row * chunkHeight, chunkWidth, chunkHeight
            )
        }
    }
    return chunks
}

private const val MAX_DESCRIPTION_LINES = 5

private val DATE_FORMAT = java.text.SimpleDateFormat("MMM d, yyyy", java.util.Locale.ENGLISH)
private fun formatDate(date: java.util.Date): String = synchronized(DATE_FORMAT) { DATE_FORMAT.format(date) }

fun Plugin.buildMoreTooltip(): Component {
    var tooltip: Component = Component.empty().append(textPrimary("Marketplaces"))

    platforms.asList().forEach { platform ->
        tooltip = tooltip.append(Component.newline()).append(Component.newline())
            .append(textPrimary(platform.platform.displayName)).append(Component.newline())
            .append(textSecondary("Author: ")).append(text(platform.author)).append(Component.newline())
            .append(textSecondary("Downloads: ")).append(text(platform.downloads.format()))

        // Add platform-specific data
        when (platform) {
            is ModrinthPlatformEntry -> {
                tooltip = tooltip.append(Component.newline()).append(textSecondary("Followers: "))
                    .append(text(platform.followers.format()))
            }

            is SpigotMCPlatformEntry -> {
                platform.rating.let { rating ->
                    tooltip = tooltip.append(Component.newline()).append(textSecondary("Rating: "))
                        .append(text("${rating.average}/5.0 (${rating.count} reviews)"))
                }
            }

            is HangarPlatformEntry -> {
                tooltip = tooltip.append(Component.newline()).append(textSecondary("Stars: "))
                    .append(text(platform.stars.format()))
            }

            is PolymartPlatformEntry -> {
                platform.reviews.let { reviews ->
                    tooltip = tooltip.append(Component.newline()).append(textSecondary("Reviews: "))
                        .append(text("${reviews.stars}/5.0 (${reviews.count} reviews)"))
                }
                
                platform.premium?.let { premium ->
                    tooltip = tooltip.append(Component.newline()).append(textSecondary("Price: ")).append(
                        text(
                            "${premium.price} ${premium.currency}",
                            NamedTextColor.GOLD
                        )
                    ).clickEvent(ClickEvent.openUrl(platform.webpageURL))
                }
            }
        }

        tooltip = tooltip.append(Component.newline()).append(textSecondary("Last Updated: "))
            .append(text(platform.lastModified?.let(::formatDate) ?: "Unknown"))

        // Add version info with Folia support
        platform.newestCompatibleVersion(null, currentServerTypePreference(), currentMinecraftVersion())?.let { version ->
            tooltip = tooltip.append(Component.newline()).append(textSecondary("Latest Version: ")).append(text(version.versionNumber))

            tooltip = tooltip.append(Component.newline()).append(textSecondary("Supports Folia: "))
            tooltip = tooltip.append(if (ServerPlatform.FOLIA in version.serverPlatforms) text("Yes", NamedTextColor.GREEN) else text("No", NamedTextColor.RED))

            tooltip = tooltip.append(Component.newline()).append(textSecondary("Supports: ${version.supportLabel}"))
        } ?: run {
            tooltip = tooltip.append(Component.newline()).append(textSecondary("Latest Version: ")).append(text("No compatible version"))
        }
    }

    return tooltip
}

fun Plugin.getImageComponent(): Component {
    val description = splitDescriptionIntoLines(sanitisedDescription ?: "", 160, MAX_DESCRIPTION_LINES)
    val localPlugin = LocalPluginCache.fromPlugin(this)
    val installed = localPlugin != null
    val selectedVersion = platforms.best
        ?.newestCompatibleVersion(null, currentServerTypePreference(), currentMinecraftVersion())
    val supportedVersions = selectedVersion?.supportLabel ?: "Unknown"

    val image = ChatImage.ImageTextBuilder(iconURL ?: "").setLine(
            0, centerComponentLine(
                textPrimary(name.shortenToLine(80, true)).bold()
                    .clickEvent(ClickEvent.openUrl(platforms.best?.webpageURL ?: "https://pluginportal.link")), 160
            )
        ).apply {
            description.forEachIndexed { index, line ->
                setLine(index + 2, textSecondary(line).showOnHover(sanitisedDescription ?: ""))
            }
        }.setLine(description.size + 3, textSecondary("Downloads: ${totalDownloads.format()}"))
        .setLine(description.size + 4, textSecondary("Platforms: ${platforms.available.joinToString()}"))
        .setLine(description.size + 5, textSecondary("Versions: $supportedVersions")
            .showOnHover(selectedVersion?.supportDetails ?: "Unknown")).setLine(
            11, centerComponentLine(
                text("").let {
                    if (localPlugin != null) it.append(SharedComponents.getUpdateButton(localPlugin)).append(text(" "))
                    else it.append(text("    "))
                }.append(
                    SharedComponents.getInstallButton(this, installed)
                ).append(text("  ")).append(
                    textSecondary("[More]")
//                        .showOnHover(buildMoreTooltip())
                        .hoverEvent(HoverEvent.showText(buildMoreTooltip()))
                ), 160
            )
        ).build()
    return image
}

internal val Version.supportLabel: String
    get() {
        val versions = supportedMinecraftVersions.sortedWith(compareBy(
            { it.split('.')[0].toInt() },
            { it.split('.')[1].toInt() },
            { it.split('.').getOrNull(2)?.toInt() ?: 0 },
        ))
        return when (versions.size) {
            0 -> supportDetails
            1 -> versions.single()
            else -> "${versions.first()} - ${versions.last()}"
        }
    }

internal val Version.supportDetails: String
    get() = supportedMinecraftVersions.takeIf { it.isNotEmpty() }?.joinToString(", ")
        ?: serverTypes.joinToString(", ") { it.name.lowercase() }.takeIf { it.isNotBlank() }
        ?: "Unknown"


private fun splitDescriptionIntoLines(description: String, maxLineLengthPixels: Int, maxLines: Int): List<String> {
    val words = description.split(" ")
    val lines = mutableListOf<String>()
    var currentLine = StringBuilder()

    for (word in words) {
        if (currentLine.toString().pixelLength() + word.pixelLength() >= maxLineLengthPixels) {
            lines.add(currentLine.toString())

            if (lines.size == maxLines) { // Enforce max line count.
                lines[maxLines - 1] = currentLine.append("...").toString()
                currentLine.clear()
                break
            }

            currentLine = StringBuilder()
        }
        if (currentLine.isNotEmpty()) {
            currentLine.append(" ")
        }
        currentLine.append(word)
    }

    if (currentLine.isNotEmpty()) {
        lines.add(currentLine.toString())
    }
    return lines
}

fun translate(text: String) = MiniMessage.miniMessage().deserialize(text)
