package dev.tsuitara.data

object MemoEdit {
    fun memosFromLines(
        input: String,
        existing: List<MemoItem>,
        createMemo: (String) -> MemoItem
    ): List<MemoItem> {
        if (input == existing.joinToString("\n") { it.text }) return existing
        val reusableByText = existing.groupBy { it.text }
            .mapValues { (_, memos) -> ArrayDeque(memos) }
        return input.lines()
            .filter { it.isNotBlank() }
            .map { text ->
                val reusable = reusableByText[text]
                if (reusable != null && reusable.isNotEmpty()) reusable.removeFirst() else createMemo(text)
            }
    }
}
