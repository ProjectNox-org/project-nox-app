package eu.kanade.translation.recognizer

interface OcrEngine {
    val type: OcrEngineType
    val language: TextRecognizerLanguage

    suspend fun recognize(image: OcrImage): OcrPage

    suspend fun recognizeFast(image: OcrImage): OcrPage = recognize(image)

    suspend fun releaseRescueCaches() = Unit

    suspend fun release()
}
