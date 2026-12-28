package org.agentos.nshgenui

/**
 * Writes React's `className` attribute as the `class` NSH reads. Models write `className` out of habit,
 * and NSH drops an attribute it does not know without failing the build, so the card compiles and loses
 * every style it has.
 *
 * Only an attribute of a JSX opening tag is renamed. The source is scanned by token, so strings,
 * templates, comments, regular expressions, `node.className` and `{ className: "x" }` stay as they are,
 * and a tag that already has a `class` keeps both.
 */
internal object JsxSourceNormalizer {
    private val JSX_FILE = Regex(""".*\.[jt]sx$""", RegexOption.IGNORE_CASE)

    fun normalize(path: String, source: String): String {
        if (!JSX_FILE.matches(path) || REACT_NAME !in source) return source
        val renamed = JsxScanner(source).reactClassAttributes()
        if (renamed.isEmpty()) return source
        val out = StringBuilder(source.length)
        var copied = 0
        for (start in renamed.sorted()) {
            out.append(source, copied, start).append(NSH_NAME)
            copied = start + REACT_NAME.length
        }
        return out.append(source, copied, source.length).toString()
    }

    const val REACT_NAME = "className"
    const val NSH_NAME = "class"
}

/** Finds where the attributes to rename start. The nesting is a list, so a deep source cannot exhaust the thread's stack. */
private class JsxScanner(private val source: String) {
    private sealed interface Scope
    /** Script, up to the brace that closes it. */
    private class Script(var openBraces: Int = 0) : Scope
    private data object Template : Scope
    /** An opening tag after its name. */
    private class Tag(val reactClasses: MutableList<Int> = ArrayList(), var hasClass: Boolean = false) : Scope
    /** What is between an opening tag and its closing one. */
    private data object Children : Scope

    private val scopes = ArrayDeque<Scope>().apply { add(Script()) }
    private val found = ArrayList<Int>()
    private var at = 0
    /** Whether a value may start here in script, which tells a tag from "less than" and a regular expression from a division. */
    private var valueExpected = true

    fun reactClassAttributes(): List<Int> {
        while (at < source.length) {
            when (val scope = scopes.last()) {
                is Script -> script(scope)
                Template -> template()
                is Tag -> tag(scope)
                Children -> children()
            }
        }
        return found
    }

    private fun script(scope: Script) {
        val char = source[at]
        when {
            char.isWhitespace() -> at++
            skipComment() -> Unit
            char == '"' || char == '\'' -> {
                skipString(char, escapes = true)
                valueExpected = false
            }
            char == '`' -> {
                at++
                scopes.add(Template)
            }
            char == '{' -> {
                at++
                scope.openBraces++
                valueExpected = true
            }
            char == '}' -> {
                at++
                if (scope.openBraces > 0) scope.openBraces-- else if (scopes.size > 1) scopes.removeLast()
                valueExpected = true
            }
            char == '/' && valueExpected && skipRegularExpression() -> valueExpected = false
            char == '<' && valueExpected && opensElement() -> openTag()
            isNamePart(char) -> valueExpected = readName(isAttribute = false) in WORDS_BEFORE_A_VALUE
            // Written after a value they belong to it: `i++ < n`, `row! / 2`.
            source.startsWith("++", at) || source.startsWith("--", at) -> at += 2
            char == '!' && !valueExpected && source.getOrNull(at + 1) != '=' -> at++
            else -> {
                at++
                valueExpected = char != ')' && char != ']'
            }
        }
    }

    private fun template() {
        when {
            source[at] == '\\' -> at += 2
            source[at] == '`' -> {
                at++
                scopes.removeLast()
                valueExpected = false
            }
            source.startsWith("\${", at) -> {
                at += 2
                enterScript()
            }
            else -> at++
        }
    }

    private fun tag(scope: Tag) {
        val char = source[at]
        when {
            char.isWhitespace() -> at++
            skipComment() -> Unit
            // A JSX string has no escapes: a backslash before the quote does not keep it open.
            char == '"' || char == '\'' -> skipString(char, escapes = false)
            char == '{' -> {
                at++
                enterScript()
            }
            char == '<' && opensElement() -> openTag()
            char == '>' -> {
                at++
                finish(scope)
                scopes[scopes.lastIndex] = Children
            }
            source.startsWith("/>", at) -> {
                at += 2
                finish(scope)
                closeElement()
            }
            isNamePart(char) -> {
                val start = at
                val name = readName(isAttribute = true)
                if (name == JsxSourceNormalizer.NSH_NAME) scope.hasClass = true
                if (name == JsxSourceNormalizer.REACT_NAME && nextSignificant() == '=') scope.reactClasses += start
            }
            else -> at++
        }
    }

    private fun children() {
        when {
            source[at] == '{' -> {
                at++
                enterScript()
            }
            source.startsWith("</", at) -> {
                at = source.indexOf('>', at).let { if (it < 0) source.length else it + 1 }
                closeElement()
            }
            source[at] == '<' && opensElement() -> openTag()
            else -> at++
        }
    }

    private fun enterScript() {
        scopes.add(Script())
        valueExpected = true
    }

    private fun finish(tag: Tag) {
        if (!tag.hasClass) found += tag.reactClasses
    }

    private fun closeElement() {
        scopes.removeLast()
        valueExpected = false
    }

    /** At `<`: a fragment or an element, and not the type parameters of an arrow function (`<T,>`, `<T extends X>`). */
    private fun opensElement(): Boolean {
        val next = source.getOrNull(at + 1) ?: return false
        if (next == '>') return true
        if (!next.isLetter() && next != '_' && next != '$') return false
        var end = at + 1
        while (end < source.length && isTagNamePart(source[end])) end++
        val afterName = source.substring(end, minOf(source.length, end + 16)).trimStart()
        return !afterName.startsWith(",") && !TYPE_BOUND.containsMatchIn(afterName)
    }

    /** At `<`: enters the tag after its name and the type arguments it may have (`<List<Row> each={rows}>`). */
    private fun openTag() {
        at++
        while (at < source.length && isTagNamePart(source[at])) at++
        if (source.getOrNull(at) == '<') skipTypeArguments()
        scopes.add(Tag())
    }

    private fun skipTypeArguments() {
        var open = 0
        while (at < source.length) {
            when (source[at]) {
                '<' -> open++
                '>' -> if (source[at - 1] != '=') open--
                '"', '\'' -> {
                    skipString(source[at], escapes = true)
                    continue
                }
            }
            at++
            if (open == 0) return
        }
    }

    private fun skipComment(): Boolean {
        val end = when {
            source.startsWith("//", at) -> source.indexOf('\n', at)
            source.startsWith("/*", at) -> source.indexOf("*/", at + 2).let { if (it < 0) it else it + 2 }
            else -> return false
        }
        at = if (end < 0) source.length else end
        return true
    }

    private fun skipString(quote: Char, escapes: Boolean) {
        at++
        while (at < source.length && source[at] != quote) at += if (escapes && source[at] == '\\') 2 else 1
        at++
    }

    /** False, without moving, when the line ends first: then the slash is a division after all. */
    private fun skipRegularExpression(): Boolean {
        var end = at + 1
        var inClass = false
        while (end < source.length && source[end] != '\n') {
            when (source[end]) {
                '\\' -> end++
                '[' -> inClass = true
                ']' -> inClass = false
                '/' -> if (!inClass) {
                    at = end + 1
                    return true
                }
            }
            end++
        }
        return false
    }

    private fun readName(isAttribute: Boolean): String {
        val start = at
        while (at < source.length && (isNamePart(source[at]) || isAttribute && (source[at] == '-' || source[at] == ':'))) at++
        return source.substring(start, at)
    }

    private fun nextSignificant(): Char? {
        var next = at
        while (next < source.length && source[next].isWhitespace()) next++
        return source.getOrNull(next)
    }

    private fun isNamePart(char: Char) = char.isLetterOrDigit() || char == '_' || char == '$'

    private fun isTagNamePart(char: Char) = isNamePart(char) || char == '.' || char == '-' || char == ':'

    private companion object {
        val TYPE_BOUND = Regex("""^extends\s+[^=\s]""")
        val WORDS_BEFORE_A_VALUE = setOf(
            "return", "case", "default", "typeof", "void", "delete", "in", "of", "instanceof", "new", "do", "else", "yield", "await", "throw",
        )
    }
}
