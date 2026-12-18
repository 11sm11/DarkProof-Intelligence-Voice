package io.bigmoeonedge.app.rag

import org.junit.Assert.assertEquals
import org.junit.Test

class RagModelStatusTest {

    @Test
    fun describeSaysReadyOrNamesWhatIsMissing() {
        assertEquals("Ready", RagModelStatus.describe(RagUiState(modelPresent = true, vocabPresent = true, ready = true)))
        assertEquals(
            "Not installed: import model.onnx and vocab.txt.",
            RagModelStatus.describe(RagUiState()),
        )
        assertEquals(
            "Not installed: import model.onnx.",
            RagModelStatus.describe(RagUiState(vocabPresent = true)),
        )
        assertEquals(
            "Not installed: import vocab.txt.",
            RagModelStatus.describe(RagUiState(modelPresent = true)),
        )
        assertEquals(
            "model.onnx and vocab.txt are there but could not be loaded.",
            RagModelStatus.describe(RagUiState(modelPresent = true, vocabPresent = true, ready = false)),
        )
    }
}
