package io.github.yyan115.opentune.core

/**
 * Takes out of a line of the debug log what could name the listener, their files or their account.
 */
object LogCleaner {
    private val mailAddress = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val rules = listOf(
        // Sign-in values, whatever their length. The same word as a part of a path, such as
        // /oauth2/token, has no value after it. A number of up to three digits, as in "Response
        // code: 404", is the status of an answer and no secret.
        Regex(
            "(?i)(?<!/)(bearer|token|code|secret|password|authorization)([=: ]+)(?!\\d{1,3}(?![^\\s&,;).\\]]))[^\\s&,;]+"
        ) to
            "$1$2<removed>",
        mailAddress to "<email>",
        // The files and folders of the listener. A name can hold spaces, quotes and brackets, so
        // everything from the start of a path to the reason that Android adds, or to the end of the
        // line, is taken out.
        Regex("(?i)content:/+[^\\s\"']+") to "<file>",
        // Android's storage also names a file by its volume, such as primary:Music/Name.flac. As
        // above, all of the name goes.
        Regex(
            "(?i)(?<!\\bpages/)\\b(primary|home|raw|[0-9a-f]{4}-[0-9a-f]{4}):(?!//).*?(?=\\s+at\\s+/|\\s+is child of |:\\s+java\\.|$)"
        ) to
            "<file>",
        // A JSON reader quotes the value that it could not read, which is part of an answer of a
        // server.
        Regex("\\bValue .*?(?=( at \\S+)? of type )") to "Value <removed>",
        Regex(
            "(?i)(file:/+|/storage/|/sdcard/|(?<!\\bpages)/data/|/mnt/).*?(?=\\s*:\\s*open failed|\\s*\\(E[A-Z]+\\b|$)"
        ) to
            "<file>",
        // The address of a request keeps its host. Its path and parameters can hold identifiers.
        Regex("(?i)\\b(https?)://([^/\\s\"']+)(/[^\\s\"']*)?") to "$1://$2",
        // Network addresses, with their ports.
        Regex("(?<![\\w.])(\\d{1,3}\\.){3}\\d{1,3}(:\\d+)?(?!\\w|\\.\\d)") to "<address>",
        Regex(
            "(?i)(?<![\\w:.])(([0-9a-f]{1,4}:){7}[0-9a-f]{1,4}|([0-9a-f]{1,4}:){1,6}:([0-9a-f]{1,4}(:[0-9a-f]{1,4}){0,5})?)(%\\w+)?(?![\\w:])"
        ) to
            "<address>",
        // The address of a Bluetooth or Wi-Fi device.
        Regex("(?i)(?<![\\w:])([0-9a-f]{2}:){5}[0-9a-f]{2}(?![\\w:])") to "<address>",
        // The country of the account.
        Regex("(?i)\\b(countryCode|country)([=:]\\s*\"?)[A-Z]{2}\\b") to "$1$2<removed>",
        // Long runs with digits in them are keys and identifiers. The names of error codes have no
        // digits.
        Regex("(?=(?:[A-Za-z_-]*[0-9]){2})[A-Za-z0-9_-]{32,}") to "<removed>"
    )

    fun clean(line: String): String = rules.fold(line) { text, (pattern, replacement) ->
        // The search for a mail address reads the rest of a word again from each of its letters,
        // which took a third of the time of all rules. Most lines have no at sign.
        if (pattern === mailAddress && '@' !in text) text else pattern.replace(text, replacement)
    }
}
