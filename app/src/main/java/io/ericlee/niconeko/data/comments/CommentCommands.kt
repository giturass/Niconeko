package io.ericlee.niconeko.data.comments

import java.io.IOException
import java.util.Locale

class CommentCommandException(message: String) : IOException(message)

/** niconico mail commands. Extended colors remain subject to the service's account permissions. */
val COMMENT_COLOR_COMMANDS: Map<String, Int> = mapOf(
    "white" to 0xFFFFFF, "red" to 0xFF0000, "pink" to 0xFF8080, "orange" to 0xFFC000,
    "yellow" to 0xFFFF00, "green" to 0x00FF00, "cyan" to 0x00FFFF, "blue" to 0x0000FF,
    "purple" to 0xC000FF, "black" to 0x000000,
    "white2" to 0xCCCC99, "niconicowhite" to 0xCCCC99,
    "red2" to 0xCC0033, "truered" to 0xCC0033, "pink2" to 0xFF33CC,
    "orange2" to 0xFF6600, "passionorange" to 0xFF6600,
    "yellow2" to 0x999900, "madyellow" to 0x999900,
    "green2" to 0x00CC66, "elementalgreen" to 0x00CC66, "cyan2" to 0x00CCCC,
    "blue2" to 0x3399FF, "marineblue" to 0x3399FF,
    "purple2" to 0x6633CC, "nobleviolet" to 0x6633CC, "black2" to 0x666666,
)
val COMMENT_POSITION_COMMANDS = setOf("naka", "ue", "shita")
val COMMENT_SIZE_COMMANDS = setOf("medium", "big", "small")
val COMMENT_FONT_COMMANDS = setOf("defont", "mincho", "gothic")

/** Commands are separate from the original comment text; unsupported names are never discarded. */
fun parseCommentCommands(input: String): List<String> {
    if (input.length > MAX_COMMAND_INPUT_LENGTH) throw CommentCommandException("弹幕命令最多可输入 $MAX_COMMAND_INPUT_LENGTH 个字符。")
    if (input.isBlank()) return emptyList()
    return validateCommentCommands(input.trim().split(WHITESPACE_REGEX))
}

fun validateCommentCommands(commands: List<String>): List<String> {
    if (commands.size > MAX_COMMENT_COMMANDS) throw CommentCommandException("弹幕命令最多可设置 $MAX_COMMENT_COMMANDS 项。")
    commands.forEach { command ->
        if (command.isEmpty() || command.length > 32 ||
            (!HEX_COLOR.matches(command) && !command.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' })) {
            throw CommentCommandException("弹幕命令格式无效。")
        }
        val normalized = command.lowercase(Locale.ROOT)
        if (normalized !in COMMENT_COLOR_COMMANDS && normalized !in COMMENT_POSITION_COMMANDS &&
            normalized !in COMMENT_SIZE_COMMANDS && normalized !in COMMENT_FONT_COMMANDS && normalized != "184" &&
            !HEX_COLOR.matches(command)) {
            throw CommentCommandException("不支持的弹幕命令：$command")
        }
    }
    return commands.distinct()
}

/** ARGB value; received premium hexadecimal colors are rendered without changing the comment. */
fun commentCommandColor(commands: List<String>): Int {
    if (commands.isEmpty()) return 0xFFFFFFFF.toInt()
    for (i in commands.indices) {
        val command = commands[i]
        if (command.isEmpty()) continue
        if (command[0] == '#') {
            if (command.length == 7 && HEX_COLOR.matches(command)) {
                val parsed = command.substring(1).toIntOrNull(16)
                if (parsed != null) return 0xFF000000.toInt() or parsed
            }
            continue
        }
        val mapped = COMMENT_COLOR_COMMANDS[command] ?: COMMENT_COLOR_COMMANDS[command.lowercase(Locale.ROOT)]
        if (mapped != null) return 0xFF000000.toInt() or mapped
    }
    return 0xFFFFFFFF.toInt()
}

/** Client typography scales relative to medium 24px: big 39px and small 15px. */
fun commentCommandSizeScale(commands: List<String>): Float {
    for (i in commands.indices) {
        val command = commands[i]
        when {
            command.equals("big", ignoreCase = true) -> return 39f / 24f
            command.equals("small", ignoreCase = true) -> return 15f / 24f
            command.equals("medium", ignoreCase = true) -> return 1f
        }
    }
    return 1f
}

fun commentCommandPosition(commands: List<String>): String {
    for (i in commands.indices) {
        val command = commands[i]
        when {
            command.equals("ue", ignoreCase = true) -> return "ue"
            command.equals("shita", ignoreCase = true) -> return "shita"
            command.equals("naka", ignoreCase = true) -> return "naka"
        }
    }
    return "naka"
}

fun commentCommandFont(commands: List<String>): String {
    for (i in commands.indices) {
        val command = commands[i]
        when {
            command.equals("mincho", ignoreCase = true) -> return "mincho"
            command.equals("gothic", ignoreCase = true) -> return "gothic"
            command.equals("defont", ignoreCase = true) -> return "defont"
        }
    }
    return "defont"
}

private const val MAX_COMMAND_INPUT_LENGTH = 256
private const val MAX_COMMENT_COMMANDS = 16
private val HEX_COLOR = Regex("#[0-9A-Fa-f]{6}")
private val WHITESPACE_REGEX = Regex("\\s+")
