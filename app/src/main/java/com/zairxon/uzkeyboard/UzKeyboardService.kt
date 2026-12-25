package com.zairxon.uzkeyboard

import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import kotlin.math.abs

/** The system keyboard service. Owns language / layer / shift state. */
class UzKeyboardService : InputMethodService(), KeyboardView.Listener {

    private enum class Lang { EN, RU, AR }
    private enum class Layer { ALPHA, SYMBOLS, SYMBOLS2, NUMBERS }

    private lateinit var kbView: KeyboardView
    private var language = Lang.EN
    private var layer = Layer.ALPHA
    private var shifted = false
    private var capsLock = false
    private var lastShiftTime = 0L

    /** «Фантомный» пробел (после подсказки или знака препинания): следующий знак его съедает. */
    private var autoSpacePending = false
    private val attachLeft = ".,!?:;)]}»”…%٪،؛؟" // знаки, которые липнут к слову (без пробела перед ними)
    // После этих знаков ставим пробел. Кавычки « „ “ " ' и открывающие скобки сюда не входят.
    private val spaceAfter = ".,!?:;…)]}»”،؛؟"
    // Апострофы/тутук белгиси — часть слова (узб. лат.): ' ' ʻ ʼ
    private val wordMarks = "'’ʻʼ"

    override fun onCreate() {
        super.onCreate()
        DictStore.load(this) // встроенные словари ru/en/uz — грузятся в фоне
        BigramStore.load(this) // встроенные пары слов — тоже в фоне
    }

    override fun onCreateInputView(): View {
        kbView = KeyboardView(this)
        kbView.listener = this
        kbView.theme = Themes.current(this)
        applyLayout()
        applyWindowColors()
        return kbView
    }

    /** Никогда не открываем полноэкранный режим ввода (в ландшафте он закрывает поле). */
    override fun onEvaluateFullscreenMode(): Boolean = false

    /**
     * Говорим приложению, где верх клавиатуры: контент (например, поле комментария в Instagram)
     * поднимается над ней, а не прячется под ней.
     */
    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        if (!isFullscreenMode) outInsets.contentTopInsets = outInsets.visibleTopInsets
    }

    override fun onWindowShown() {
        super.onWindowShown()
        applyWindowColors()
    }

    /** Красим область системной навигации под клавиатурой в цвет фона — иначе снизу видна белая полоса. */
    private fun applyWindowColors() {
        if (!::kbView.isInitialized) return
        val w = window?.window ?: return
        val bg = kbView.theme.background
        // Без этого флага navigationBarColor игнорируется.
        // Красим системную навигацию под клавиатурой в цвет темы (полностью убрать её
        // нельзя — это системная панель жестов; edge-to-edge перекрывал нижний ряд).
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        w.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
        w.navigationBarColor = bg
        // Тёмный фон → светлые иконки навигации, светлый фон → тёмные.
        val lightBg = ColorUtils.calculateLuminance(bg) > 0.5
        WindowCompat.getInsetsController(w, w.decorView).isAppearanceLightNavigationBars = lightBg
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        learnCurrentWord() // доучить последнее слово + пару перед закрытием
        super.onFinishInputView(finishingInput)
    }

    override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
        super.onStartInput(info, restarting)
        // Числовое поле (number / phone / datetime — так браузер превращает inputmode=decimal|numeric|tel) —
        // сразу открываем цифровую раскладку; в обычном поле — буквы.
        val inputClass = (info?.inputType ?: 0) and InputType.TYPE_MASK_CLASS
        layer = if (inputClass == InputType.TYPE_CLASS_NUMBER || inputClass == InputType.TYPE_CLASS_PHONE ||
            inputClass == InputType.TYPE_CLASS_DATETIME) Layer.NUMBERS else Layer.ALPHA
        shifted = false
        capsLock = false
        autoSpacePending = false
        if (::kbView.isInitialized) {
            kbView.theme = Themes.current(this) // подхватить смену темы из приложения
            applyLayout()
            applyWindowColors()
            maybeAutoCaps() // заглавная в начале ввода
        }
    }

    /** Авто-регистр: заглавная в начале текста и после «. ! ?». */
    private fun maybeAutoCaps() {
        if (!::kbView.isInitialized) return
        if (capsLock || layer != Layer.ALPHA) return
        val caps = currentInputConnection?.getCursorCapsMode(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        ) ?: 0
        shifted = caps != 0
        kbView.isShifted = shifted
        kbView.invalidate()
    }

    private fun currentRows() = when (layer) {
        Layer.ALPHA -> when (language) {
            Lang.EN -> Layouts.enAlpha
            Lang.RU -> Layouts.ruAlpha
            Lang.AR -> Layouts.arAlpha
        }
        Layer.SYMBOLS -> Layouts.symbols
        Layer.SYMBOLS2 -> Layouts.symbols2
        Layer.NUMBERS -> emptyList()
    }

    private fun applyLayout() {
        kbView.isShifted = shifted
        kbView.isCapsLock = capsLock
        if (layer == Layer.NUMBERS) kbView.setGrid(Layouts.numbersGrid)
        else kbView.setRows(currentRows())
        updateSuggestions()
    }

    override fun onCharCommit(text: String) {
        val ic = currentInputConnection ?: return
        // Апостроф — часть слова, а не граница (узб. лат. o'g'li = ўғли — одно слово).
        val isWord = text.length == 1 && isWordChar(text[0])
        // Стоит авто-пробел: если следом идёт знак препинания (или закрывающая кавычка) —
        // убираем пробел, чтобы знак прилип к слову («слово,» а не «слово ,»).
        if (autoSpacePending) {
            if (text.length == 1 && (text[0] in attachLeft || isClosingQuote(ic, text[0])) &&
                ic.getTextBeforeCursor(1, 0) == " ") {
                ic.deleteSurroundingText(1, 0)
            }
            autoSpacePending = false
        }
        // На границе слова (не буква/апостроф) — запоминаем только что набранное слово.
        if (!isWord) learnCurrentWord()
        val addSpace = needsSpaceAfter(ic, text)
        ic.commitText(text, 1)
        if (addSpace) {
            ic.commitText(" ", 1)
            autoSpacePending = true
        }
        // #7: после ввода символа со страницы символов — вернуться на буквы.
        if (layer == Layer.SYMBOLS || layer == Layer.SYMBOLS2) {
            layer = Layer.ALPHA
            applyLayout()
        }
        maybeAutoCaps() // сбрасывает разовый Shift и включает заглавную где нужно
        updateSuggestions()
    }

    /** Прямая кавычка " закрывающая, если до курсора их нечётное число. */
    private fun isClosingQuote(ic: InputConnection, c: Char): Boolean {
        if (c != '"') return false
        val before = ic.getTextBeforeCursor(200, 0) ?: return false
        return before.count { it == '"' } % 2 == 1
    }

    /**
     * Нужен ли пробел после знака [text]: только после слова (не после пробела и не в начале),
     * а после цифры точка, запятая и двоеточие идут без пробела (3.14, 1,5, 12:30).
     * В адресах, e-mail, паролях и на цифровой раскладке пробел не ставим.
     */
    private fun needsSpaceAfter(ic: InputConnection, text: String): Boolean {
        if (layer == Layer.NUMBERS || text.length != 1 || text[0] !in spaceAfter) return false
        if (isTechnicalField()) return false
        if (ic.getTextAfterCursor(1, 0)?.startsWith(" ") == true) return false
        val prev = ic.getTextBeforeCursor(1, 0)?.lastOrNull() ?: return false
        if (prev.isDigit()) return text[0] !in ".,:"
        return isWordChar(prev) || Character.getType(prev) == Character.NON_SPACING_MARK.toInt() ||
            prev in spaceAfter || prev in "\"%"
    }

    /** Поле пароля: ничего не подсказываем и не запоминаем. */
    private fun isPasswordField(): Boolean {
        val type = currentInputEditorInfo?.inputType ?: return false
        val variation = type and InputType.TYPE_MASK_VARIATION
        return when (type and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    /** Пароль или приложение просит не учиться (режим инкогнито) — слова не запоминаем. */
    private fun isPrivateField(): Boolean = isPasswordField() ||
        ((currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0

    private fun isTechnicalField(): Boolean {
        val type = currentInputEditorInfo?.inputType ?: return false
        if (type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return true
        return when (type and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> true
            else -> false
        }
    }

    override fun onCursorMove(steps: Int) {
        val ic = currentInputConnection ?: return
        autoSpacePending = false
        val code = if (steps > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
        repeat(abs(steps)) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
        updateSuggestions()
    }

    override fun onSuggestionPicked(word: String) {
        val ic = currentInputConnection ?: return
        val (prev, cur) = contextWords()
        val out = if (cur.isNotEmpty() && cur[0].isUpperCase())
            word.replaceFirstChar { it.uppercase() } else word
        if (cur.isNotEmpty()) ic.deleteSurroundingText(cur.length, 0)
        ic.commitText("$out ", 1)
        autoSpacePending = true // пробел авто — знак препинания следом его уберёт
        if (!isPrivateField()) {
            WordStore.learn(this, word)
            if (prev.isNotEmpty()) WordStore.learnPair(this, prev, word)
        }
        maybeAutoCaps()
        updateSuggestions() // теперь курсор после слова → предскажет следующее
    }

    /** Апостроф/тутук считаем частью слова: o'g'li, ta'lim и т.п. — цельные слова. */
    private fun isWordChar(c: Char): Boolean = c.isLetter() || c in wordMarks

    /** Пара (предыдущее завершённое слово, текущее незавершённое) перед курсором. */
    private fun contextWords(): Pair<String, String> {
        val before = currentInputConnection?.getTextBeforeCursor(64, 0)?.toString() ?: return "" to ""
        var i = before.length
        while (i > 0 && isWordChar(before[i - 1])) i--
        val cur = before.substring(i)
        var j = i
        while (j > 0 && !isWordChar(before[j - 1])) j-- // пропустить разделители
        var k = j
        while (k > 0 && isWordChar(before[k - 1])) k--
        val prev = before.substring(k, j)
        return prev to cur
    }

    private fun currentWord(): String = contextWords().second

    /** На границе слова: запоминаем слово и пару (пред.слово → это слово). */
    private fun learnCurrentWord() {
        if (isPrivateField()) return
        val (prev, cur) = contextWords()
        // Не запоминаем «слова» без единой буквы (например одинокий апостроф).
        if (cur.isEmpty() || cur.none { it.isLetter() }) return
        WordStore.learn(this, cur)
        if (prev.isNotEmpty() && prev.any { it.isLetter() }) WordStore.learnPair(this, prev, cur)
    }

    private fun updateSuggestions() {
        if (!::kbView.isInitialized) return
        if (layer != Layer.ALPHA || isPasswordField()) { kbView.setSuggestions(emptyList()); return }
        val (prev, cur) = contextWords()
        // Сначала выученные слова (персональные), затем встроенный словарь по префиксу.
        val merged = LinkedHashSet<String>()
        if (cur.isNotEmpty() || prev.isNotEmpty())
            WordStore.suggest(this, prev, cur, 3).forEach { merged.add(it) }
        // Встроенные пары слов: что обычно идёт после предыдущего слова (по префиксу, если он есть).
        BigramStore.next(prev)
            .filter { cur.isEmpty() || (it.startsWith(cur.lowercase()) && it.length > cur.length) }
            .forEach { if (merged.size < 3 && !WordStore.isBlocked(this, it)) merged.add(it) }
        if (cur.isNotEmpty()) {
            // Дополнение по префиксу: из частотных берём те, что чаще идут после предыдущего слова
            // (сортировка устойчивая — при равенстве остаётся порядок по частоте языка).
            DictStore.suggest(cur, 40)
                .sortedByDescending { WordStore.pairCount(this, prev, it) + BigramStore.score(prev, it) }
                .forEach { if (merged.size < 3 && !WordStore.isBlocked(this, it)) merged.add(it) }
            // Правописание: слово незнакомо — предлагаем исправления опечаток, учитывая контекст.
            if (merged.size < 3 && cur.length >= 2 && !DictStore.contains(cur) &&
                !WordStore.isKnown(this, cur)) {
                DictStore.correct(cur, 6) { WordStore.pairCount(this, prev, it) + BigramStore.score(prev, it) }
                    .forEach { if (merged.size < 3 && !WordStore.isBlocked(this, it)) merged.add(it) }
            }
        }
        kbView.setSuggestions(merged.toList())
    }

    /** Кнопка «свернуть»: прячем клавиатуру, поле ввода остаётся в фокусе (тап по полю откроет снова). */
    override fun onHideKeyboard() {
        requestHideSelf(0)
    }

    /** Долгое удержание ⌫ — удаляем по целому слову (вместе с пробелами после него). */
    override fun onDeleteWord() {
        val ic = currentInputConnection ?: return
        autoSpacePending = false
        if (!ic.getSelectedText(0).isNullOrEmpty()) {
            ic.commitText("", 1)
        } else {
            val before = ic.getTextBeforeCursor(64, 0)?.toString() ?: ""
            var i = before.length
            while (i > 0 && before[i - 1].isWhitespace()) i--
            if (i > 0 && isWordOrDigit(before[i - 1])) {
                while (i > 0 && isWordOrDigit(before[i - 1])) i--
            } else {
                while (i > 0 && !before[i - 1].isWhitespace() && !isWordOrDigit(before[i - 1])) i--
            }
            ic.deleteSurroundingText(maxOf(before.length - i, 1), 0)
        }
        maybeAutoCaps()
        updateSuggestions()
    }

    private fun isWordOrDigit(c: Char): Boolean = isWordChar(c) || c.isDigit() ||
        Character.getType(c) == Character.NON_SPACING_MARK.toInt()

    override fun onSuggestionDelete(word: String) {
        WordStore.block(this, word) // long-press по подсказке — скрыть слово навсегда
        updateSuggestions()
    }

    /** Удержание глобуса 3 сек — включить арабскую раскладку. */
    override fun onLanguageLongPress() {
        language = Lang.AR
        layer = Layer.ALPHA
        applyLayout() // в арабском регистра нет — авто-заглавную не трогаем
    }

    override fun onSpecial(code: KeyCode) {
        val ic = currentInputConnection ?: return
        val hadAutoSpace = autoSpacePending
        autoSpacePending = false // любое спец-действие отменяет ожидание фантомного пробела
        when (code) {
            KeyCode.DELETE -> {
                val selected = ic.getSelectedText(0)
                if (selected.isNullOrEmpty()) ic.deleteSurroundingText(1, 0)
                else ic.commitText("", 1)
                maybeAutoCaps()
                updateSuggestions()
            }
            KeyCode.SHIFT -> toggleShift()
            KeyCode.SPACE -> {
                handleSpace(ic, hadAutoSpace)
                maybeAutoCaps()
                updateSuggestions()
            }
            KeyCode.ENTER -> { learnCurrentWord(); handleEnter(ic); maybeAutoCaps(); updateSuggestions() }
            KeyCode.SYMBOLS -> { layer = Layer.SYMBOLS; applyLayout() }
            KeyCode.SYMBOLS2 -> { layer = Layer.SYMBOLS2; applyLayout() }
            KeyCode.NUMBERS -> { layer = Layer.NUMBERS; applyLayout() }
            KeyCode.ALPHA -> { layer = Layer.ALPHA; applyLayout(); maybeAutoCaps() }
            KeyCode.LANGUAGE -> {
                // Короткий тап: англ↔рус. Из арабской возвращаемся на англ.
                language = when (language) {
                    Lang.EN -> Lang.RU
                    Lang.RU -> Lang.EN
                    Lang.AR -> Lang.EN
                }
                layer = Layer.ALPHA
                applyLayout()
                maybeAutoCaps()
            }
            KeyCode.CHAR -> Unit
        }
    }

    private fun toggleShift() {
        val now = System.currentTimeMillis()
        if (now - lastShiftTime < 300) {
            // double tap -> caps lock
            capsLock = !capsLock
            shifted = capsLock
        } else if (capsLock) {
            capsLock = false
            shifted = false
        } else {
            shifted = !shifted
        }
        lastShiftTime = now
        kbView.isShifted = shifted
        kbView.isCapsLock = capsLock
        kbView.invalidate()
    }

    /** Пробел; двойной пробел подряд после слова превращается в «. ». */
    private fun handleSpace(ic: InputConnection, hadAutoSpace: Boolean) {
        // Пробел после знака уже поставлен сам — привычное нажатие пробела не удваивает его.
        if (hadAutoSpace) {
            val tail = ic.getTextBeforeCursor(2, 0)?.toString() ?: ""
            if (tail.length == 2 && tail[1] == ' ' && tail[0] in spaceAfter) return
        }
        learnCurrentWord()
        if (layer == Layer.ALPHA) {
            val before = ic.getTextBeforeCursor(2, 0)?.toString() ?: ""
            if (before.length == 2 && before[1] == ' ' && before[0].isLetterOrDigit()) {
                ic.deleteSurroundingText(1, 0)
                ic.commitText(". ", 1)
                return
            }
        }
        ic.commitText(" ", 1)
    }

    private fun handleEnter(ic: InputConnection) {
        val ei = currentInputEditorInfo
        val action = ei?.imeOptions?.and(EditorInfo.IME_MASK_ACTION) ?: EditorInfo.IME_ACTION_UNSPECIFIED
        val noAction = ((ei?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        if (!noAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(action)
        } else {
            ic.commitText("\n", 1)
        }
    }
}
