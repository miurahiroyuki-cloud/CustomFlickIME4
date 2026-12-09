package com.custom.flickime

import android.content.ClipboardManager
import android.content.Context
import android.inputmethodservice.InputMethodService
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo

class CustomFlickImeService : InputMethodService() {

    private lateinit var keyboardView: FlickKeyboardView

    private sealed class UndoAction {
        data class Insert(val length: Int) : UndoAction()
        data class Replace(val oldChar: String, val newChar: String) : UndoAction()
        data class Delete(val deletedText: String) : UndoAction()
    }

    private val undoStack = ArrayDeque<UndoAction>()
    private val composingBuffer = StringBuilder()
    private var currentCandidates: List<String> = emptyList()
    private var selectedCandidateIndex: Int = 0

    private val clipboardHistory = mutableListOf<String>()
    private var clipboardManager: ClipboardManager? = null
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        captureCurrentClipboard()
    }

    override fun onCreate() {
        super.onCreate()
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboardManager?.addPrimaryClipChangedListener(clipListener)
        captureCurrentClipboard()
    }

    override fun onDestroy() {
        clipboardManager?.removePrimaryClipChangedListener(clipListener)
        super.onDestroy()
    }

    private fun captureCurrentClipboard() {
        val cm = clipboardManager ?: return
        val clip = cm.primaryClip ?: return
        if (clip.itemCount > 0) {
            val text = clip.getItemAt(0).coerceToText(this)?.toString()?.trim()
            if (!text.isNullOrEmpty()) {
                addClipboardEntry(text)
            }
        }
    }

    private fun addClipboardEntry(text: String) {
        clipboardHistory.remove(text)
        clipboardHistory.add(0, text)
        if (clipboardHistory.size > 15) {
            clipboardHistory.removeAt(clipboardHistory.lastIndex)
        }
        if (::keyboardView.isInitialized) {
            keyboardView.updateClipboardHistory(clipboardHistory.toList())
        }
    }

    override fun onCreateInputView(): View {
        keyboardView = FlickKeyboardView(this).apply {
            updateClipboardHistory(clipboardHistory.toList())

            onJapaneseCharInput = { ch ->
                appendComposingHiragana(ch)
            }
            onDirectCommitText = { text ->
                commitComposingIfNeeded()
                commitWithHistory(text)
            }
            onConvertTap = {
                cycleConversionCandidate()
            }
            onCandidateSelected = { idx ->
                commitCandidateAt(idx)
            }
            onBackspace = {
                performBackspace()
            }
            onBulkDeleteStep = {
                deleteOneForBulk()
            }
            onBulkDeleteFinished = { deletedAll ->
                if (deletedAll.isNotEmpty()) {
                    pushUndo(UndoAction.Delete(deletedAll))
                }
            }
            onUndo = {
                performUndo()
            }
            onMoveCursor = { delta ->
                if (composingBuffer.isNotEmpty()) {
                    commitComposingIfNeeded()
                }
                moveCursor(delta)
            }
            onEnterKey = {
                if (composingBuffer.isNotEmpty()) {
                    commitCandidateAt(selectedCandidateIndex)
                } else {
                    performEnter()
                }
            }
            onModifierTap = {
                performModifierCycle()
            }
            onCaseToggleTap = {
                performCaseToggle()
            }
            onClearClipboardHistory = {
                clipboardHistory.clear()
                updateClipboardHistory(emptyList())
            }
            onHeightChanged = {
                updateInputViewShown()
            }
        }
        return keyboardView
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        captureCurrentClipboard()
        clearComposingState()
        if (::keyboardView.isInitialized) {
            keyboardView.reloadSettings()
            keyboardView.resetTransientState()
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        clearComposingState()
        super.onFinishInputView(finishingInput)
    }

    private fun appendComposingHiragana(ch: String) {
        val ic = currentInputConnection ?: return
        composingBuffer.append(ch)
        refreshCandidatesAndComposing(ic)
    }

    private fun refreshCandidatesAndComposing(ic: android.view.inputmethod.InputConnection) {
        val raw = composingBuffer.toString()
        if (raw.isEmpty()) {
            clearComposingState()
            ic.setComposingText("", 1)
            return
        }
        currentCandidates = KanaKanjiConverter.getCandidates(this, raw)
        selectedCandidateIndex = 0
        ic.setComposingText(raw, 1)
        if (::keyboardView.isInitialized) {
            keyboardView.setComposingCandidates(currentCandidates, selectedCandidateIndex)
        }
    }

    private fun cycleConversionCandidate() {
        val ic = currentInputConnection ?: return
        if (composingBuffer.isEmpty() || currentCandidates.isEmpty()) return
        selectedCandidateIndex = (selectedCandidateIndex + 1) % currentCandidates.size
        val preview = currentCandidates[selectedCandidateIndex]
        ic.setComposingText(preview, 1)
        if (::keyboardView.isInitialized) {
            keyboardView.setComposingCandidates(currentCandidates, selectedCandidateIndex)
        }
    }

    private fun commitCandidateAt(index: Int) {
        val ic = currentInputConnection ?: return
        if (composingBuffer.isEmpty()) return
        val reading = composingBuffer.toString()
        val chosen = currentCandidates.getOrElse(index) { reading }
        ic.commitText(chosen, 1)
        KanaKanjiConverter.recordSelection(this, reading, chosen)
        pushUndo(UndoAction.Insert(chosen.length))
        clearComposingState()
    }

    private fun commitComposingIfNeeded() {
        if (composingBuffer.isEmpty()) return
        commitCandidateAt(selectedCandidateIndex)
    }

    private fun clearComposingState() {
        composingBuffer.clear()
        currentCandidates = emptyList()
        selectedCandidateIndex = 0
        if (::keyboardView.isInitialized) {
            keyboardView.setComposingCandidates(emptyList(), 0)
        }
    }

    private fun commitWithHistory(text: String) {
        val ic = currentInputConnection ?: return
        if (text.isEmpty()) return
        ic.commitText(text, 1)
        pushUndo(UndoAction.Insert(text.length))
    }

    private fun performBackspace() {
        val ic = currentInputConnection ?: return
        if (composingBuffer.isNotEmpty()) {
            composingBuffer.deleteCharAt(composingBuffer.length - 1)
            refreshCandidatesAndComposing(ic)
            return
        }
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
            pushUndo(UndoAction.Delete(selected.toString()))
            return
        }
        val before = ic.getTextBeforeCursor(1, 0)?.toString()
        if (!before.isNullOrEmpty()) {
            ic.deleteSurroundingText(1, 0)
            pushUndo(UndoAction.Delete(before))
        } else {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
        }
    }

    private fun deleteOneForBulk(): String? {
        val ic = currentInputConnection ?: return null
        if (composingBuffer.isNotEmpty()) {
            val removed = composingBuffer[composingBuffer.length - 1].toString()
            composingBuffer.deleteCharAt(composingBuffer.length - 1)
            refreshCandidatesAndComposing(ic)
            return removed
        }
        val before = ic.getTextBeforeCursor(1, 0)?.toString()
        if (!before.isNullOrEmpty()) {
            ic.deleteSurroundingText(1, 0)
            return before
        }
        return null
    }

    private fun performUndo() {
        val ic = currentInputConnection ?: return
        if (composingBuffer.isNotEmpty()) {
            clearComposingState()
            ic.setComposingText("", 1)
            return
        }
        val action = undoStack.removeLastOrNull() ?: return
        when (action) {
            is UndoAction.Insert -> {
                ic.deleteSurroundingText(action.length, 0)
            }
            is UndoAction.Replace -> {
                ic.deleteSurroundingText(action.newChar.length, 0)
                ic.commitText(action.oldChar, 1)
            }
            is UndoAction.Delete -> {
                ic.commitText(action.deletedText, 1)
            }
        }
    }

    private fun moveCursor(delta: Int) {
        val keyCode = if (delta < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        sendDownUpKeyEvents(keyCode)
    }

    private fun performEnter() {
        val ic = currentInputConnection ?: return
        val editorInfo = currentInputEditorInfo
        val actionId = editorInfo?.imeOptions?.and(EditorInfo.IME_MASK_ACTION) ?: EditorInfo.IME_ACTION_NONE
        if (actionId != EditorInfo.IME_ACTION_NONE && actionId != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(actionId)
        } else {
            commitWithHistory("\n")
        }
    }

    private fun performModifierCycle() {
        val ic = currentInputConnection ?: return
        if (composingBuffer.isNotEmpty()) {
            val last = composingBuffer[composingBuffer.length - 1].toString()
            val next = MODIFIER_CYCLE_MAP[last] ?: return
            composingBuffer.setCharAt(composingBuffer.length - 1, next[0])
            refreshCandidatesAndComposing(ic)
            return
        }
        val prev = ic.getTextBeforeCursor(1, 0)?.toString() ?: return
        val next = MODIFIER_CYCLE_MAP[prev] ?: return
        ic.deleteSurroundingText(1, 0)
        ic.commitText(next, 1)
        pushUndo(UndoAction.Replace(prev, next))
    }

    private fun performCaseToggle(): Boolean {
        val ic = currentInputConnection ?: return false
        val prev = ic.getTextBeforeCursor(1, 0)?.toString()
        if (prev != null && prev.length == 1 && (prev[0] in 'A'..'Z' || prev[0] in 'a'..'z')) {
            val ch = prev[0]
            val toggled = if (ch.isLowerCase()) ch.uppercaseChar().toString() else ch.lowercaseChar().toString()
            ic.deleteSurroundingText(1, 0)
            ic.commitText(toggled, 1)
            pushUndo(UndoAction.Replace(prev, toggled))
            return true
        }
        return false
    }

    private fun pushUndo(action: UndoAction) {
        if (undoStack.size >= 40) {
            undoStack.removeFirst()
        }
        undoStack.addLast(action)
    }

    companion object {
        private val MODIFIER_CYCLE_MAP: Map<String, String> = buildMap {
            fun cycle(vararg chars: String) {
                for (i in chars.indices) {
                    put(chars[i], chars[(i + 1) % chars.size])
                }
            }
            cycle("あ", "ぁ")
            cycle("い", "ぃ")
            cycle("う", "ぅ", "ゔ")
            cycle("え", "ぇ")
            cycle("お", "ぉ")
            cycle("か", "が")
            cycle("き", "ぎ")
            cycle("く", "ぐ")
            cycle("け", "げ")
            cycle("こ", "ご")
            cycle("さ", "ざ")
            cycle("し", "じ")
            cycle("す", "ず")
            cycle("せ", "ぜ")
            cycle("そ", "ぞ")
            cycle("た", "だ")
            cycle("ち", "ぢ")
            cycle("つ", "っ", "づ")
            cycle("て", "で")
            cycle("と", "ど")
            cycle("は", "ば", "ぱ")
            cycle("ひ", "び", "ぴ")
            cycle("ふ", "ぶ", "ぷ")
            cycle("へ", "べ", "ぺ")
            cycle("ほ", "ぼ", "ぽ")
            cycle("や", "ゃ")
            cycle("ゆ", "ゅ")
            cycle("よ", "ょ")
            cycle("わ", "ゎ")
            cycle("カ", "ガ")
            cycle("キ", "ギ")
            cycle("ク", "グ")
            cycle("ケ", "ゲ")
            cycle("コ", "ゴ")
            cycle("サ", "ザ")
            cycle("シ", "ジ")
            cycle("ス", "ズ")
            cycle("セ", "ゼ")
            cycle("ソ", "ゾ")
            cycle("タ", "ダ")
            cycle("チ", "ヂ")
            cycle("ツ", "ッ", "ヅ")
            cycle("テ", "デ")
            cycle("ト", "ド")
            cycle("ハ", "バ", "パ")
            cycle("ヒ", "ビ", "ピ")
            cycle("フ", "ブ", "プ")
            cycle("ヘ", "ベ", "ペ")
            cycle("ホ", "ボ", "ポ")
            cycle("ア", "ァ")
            cycle("イ", "ィ")
            cycle("ウ", "ゥ", "ヴ")
            cycle("エ", "ェ")
            cycle("オ", "ォ")
            cycle("ヤ", "ャ")
            cycle("ユ", "ュ")
            cycle("ヨ", "ョ")
            cycle("ワ", "ヮ")
        }
    }
}
