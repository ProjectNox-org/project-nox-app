package eu.kanade.translation.api

enum class ApiProviderKind {
    OCR,
    TRANSLATOR,
}

data class ApiProviderGuide(
    val providerId: String,
    val title: String,
    val kind: ApiProviderKind,
    val portalUrl: String,
    val freeTierSummary: String,
    val privacyAndCostNote: String,
    val requiresApiKey: Boolean = true,
    val requiresEndpoint: Boolean = false,
    val requiresRegion: Boolean = false,
    val supportsModelSelection: Boolean = false,
    val defaultEndpoint: String = "",
    val defaultModel: String = "",
    val defaultRegion: String = "",
    val tutorialSteps: List<String>,
    val troubleshootingTips: List<String>,
)

/**
 * Built-in documentation, free-tier notes, and step-by-step setup guides surfaced via `(?)`
 * tutorial buttons for every online OCR and Translator provider in Nox AutoTranslate.
 */
object ApiProviderMetadata {

    const val PROVIDER_OCR_SPACE = "ocr_space"
    const val PROVIDER_OCR_GEMINI = "ocr_gemini"
    const val PROVIDER_OCR_GOOGLE_VISION = "ocr_google_vision"
    const val PROVIDER_OCR_AZURE_VISION = "ocr_azure_vision"
    const val PROVIDER_OCR_CUSTOM_VISION = "ocr_custom_vision"

    const val PROVIDER_TRANS_GEMINI = "trans_gemini"
    const val PROVIDER_TRANS_GROQ = "trans_groq"
    const val PROVIDER_TRANS_GROK = "trans_grok"
    const val PROVIDER_TRANS_DEEPL = "trans_deepl"
    const val PROVIDER_TRANS_AZURE = "trans_azure"
    const val PROVIDER_TRANS_DEEPSEEK = "trans_deepseek"
    const val PROVIDER_TRANS_LIBRE = "trans_libretranslate"
    const val PROVIDER_TRANS_CUSTOM_OPENAI = "trans_custom_openai"
    const val PROVIDER_TRANS_MYMEMORY = "trans_mymemory"

    val all: List<ApiProviderGuide> = listOf(
        ApiProviderGuide(
            providerId = PROVIDER_OCR_SPACE,
            title = "OCR.Space API",
            kind = ApiProviderKind.OCR,
            portalUrl = "https://ocr.space/ocrapi/freekey",
            freeTierSummary = "Free tier up to 25,000 requests/month (max 500/day, 1 MB image limit).",
            privacyAndCostNote = "Sends page images to OCR.Space servers. No credit card required on the free plan.",
            supportsModelSelection = true,
            defaultModel = "2",
            tutorialSteps = listOf(
                "Open ocr.space/ocrapi/freekey in your browser and request your Free API Key by email.",
                "Copy the key from your inbox (starts with 'K...').",
                "Paste the key into the OCR.Space field in Project Nox and select Engine 2 (recommended for western manga) or Engine 1.",
                "Use 'Test' in the Credential Manager to verify before translating a chapter.",
            ),
            troubleshootingTips = listOf(
                "Error E101/403: check that the key has no extra whitespace or daily free cap reached.",
                "Tall pages (>1 MB): Project Nox automatically compresses to JPEG within the limit before sending.",
            ),
        ),
        ApiProviderGuide(
            providerId = PROVIDER_OCR_GEMINI,
            title = "Gemini Vision OCR",
            kind = ApiProviderKind.OCR,
            portalUrl = "https://aistudio.google.com/apikey",
            freeTierSummary = "Google AI Studio offers a free quota with RPM/RPD limits or pay-as-you-go billing.",
            privacyAndCostNote = "Pages are sent to Google Gemini API for multimodal transcription.",
            supportsModelSelection = true,
            defaultModel = "gemini-2.5-flash",
            tutorialSteps = listOf(
                "Sign in to aistudio.google.com/apikey with your Google account.",
                "Click 'Create API key' and select or create a project.",
                "Copy the 'AIza...' key and paste it into Gemini Vision OCR or create a named profile.",
                "Keep gemini-2.5-flash selected for lowest latency and quota usage.",
            ),
            troubleshootingTips = listOf(
                "HTTP 429: per-minute free quota exhausted — wait 60s or add a fallback key in the Manager.",
                "HTTP 400/403: verify Generative Language API is enabled in the project.",
            ),
        ),
        ApiProviderGuide(
            providerId = PROVIDER_OCR_GOOGLE_VISION,
            title = "Google Cloud Vision OCR",
            kind = ApiProviderKind.OCR,
            portalUrl = "https://console.cloud.google.com/apis/library/vision.googleapis.com",
            freeTierSummary = "1,000 free units/month; requires a GCP project with billing linked.",
            privacyAndCostNote = "Enterprise paid service after the 1,000 pages/month free allowance.",
            tutorialSteps = listOf(
                "In Google Cloud Console, create or select a project with billing enabled.",
                "Enable 'Cloud Vision API' in the API Library.",
                "Under Credentials -> Create credentials -> API key, generate a key and restrict it to Cloud Vision API.",
                "Paste the key in Project Nox and test the connection.",
            ),
            troubleshootingTips = listOf(
                "HTTP 403 Billing Disabled: Google Cloud Vision requires a billing account even within the 1,000 free units.",
            ),
        ),
        ApiProviderGuide(
            providerId = PROVIDER_OCR_AZURE_VISION,
            title = "Azure AI Vision Read",
            kind = ApiProviderKind.OCR,
            portalUrl = "https://portal.azure.com/#create/Microsoft.CognitiveServicesComputerVision",
            freeTierSummary = "Free F0 tier (20 calls/minute and 5,000/month) with a Microsoft Azure account.",
            privacyAndCostNote = "Sends pages to your configured Azure resource in your chosen region.",
            requiresEndpoint = true,
            defaultEndpoint = "https://YOUR-RESOURCE.cognitiveservices.azure.com",
            tutorialSteps = listOf(
                "Open Azure Portal and create a 'Computer Vision' resource (Free F0 or S1 plan).",
                "Under 'Keys and Endpoint', copy KEY 1 and the HTTPS Endpoint.",
                "Paste both into the Azure AI Vision fields in Project Nox.",
            ),
            troubleshootingTips = listOf(
                "HTTP 401/404: ensure the Endpoint contains no extra trailing path beyond cognitiveservices.azure.com.",
            ),
        ),
        ApiProviderGuide(
            providerId = PROVIDER_OCR_CUSTOM_VISION,
            title = "Custom API / Local Vision",
            kind = ApiProviderKind.OCR,
            portalUrl = "https://platform.openai.com/docs/guides/vision",
            freeTierSummary = "Free on local servers (Ollama/vLLM/LM Studio) or billed per provider.",
            privacyAndCostNote = "When pointed to your local LAN, no page leaves your home network.",
            requiresApiKey = false,
            requiresEndpoint = true,
            supportsModelSelection = true,
            defaultEndpoint = "https://api.openai.com/v1/chat/completions",
            defaultModel = "gpt-4o-mini",
            tutorialSteps = listOf(
                "Start an OpenAI-compatible Vision server (e.g., Ollama with Qwen2.5-VL or OpenRouter/OpenAI).",
                "Enter the full '/v1/chat/completions' endpoint URL and exact model ID.",
                "Leave the API Key blank if your LAN server does not require Bearer auth.",
            ),
            troubleshootingTips = listOf(
                "To reach a host PC server from Android emulator, use http://10.0.2.2:11434/v1/chat/completions.",
            ),
        ),
        ApiProviderGuide(
            providerId = PROVIDER_TRANS_GEMINI,
            title = "Google Gemini (Translation)",
            kind = ApiProviderKind.TRANSLATOR,
            portalUrl = "https://aistudio.google.com/apikey",
            freeTierSummary = "Limited free quota per minute/day on Google AI Studio or paid plan.",
            privacyAndCostNote = "Sends only OCR text + page context (or novel chunk) to Gemini.",
            supportsModelSelection = true,
            defaultModel = "gemini-3.8-flash",
            tutorialSteps = listOf(
                "Open aistudio.google.com/apikey and generate a free API key.",
                "Paste it into Project Nox; to avoid quota exhaustion on long chapters, add extra fallback keys.",
            ),
            troubleshootingTips = listOf(
                "Never paste Groq keys ('gsk_...') into the Gemini field.",
            ),
        ),
        ApiProviderGuide(
            providerId = PROVIDER_TRANS_GROQ,
            title = "Groq Cloud (Translation)",
            kind = ApiProviderKind.TRANSLATOR,
            portalUrl = "https://console.groq.com/keys",
            freeTierSummary = "Free Developer plan with high speed and daily token limits.",
            privacyAndCostNote = "Sends OCR/novel text to Groq Cloud for inference.",
            supportsModelSelection = true,
            defaultModel = "qwen/qwen3.8-27b",
            tutorialSteps = listOf(
                "Create a free account at console.groq.com/keys.",
                "Click 'Create API Key', copy the 'gsk_...' token, and paste it into Project Nox.",
                "Choose a recommended model in the Groq model selector.",
            ),
            troubleshootingTips = listOf(
                "HTTP 402/429: add a second fallback key or configure Google Translate as fallback.",
            ),
        ),
        ApiProviderGuide(
            providerId = PROVIDER_TRANS_GROK,
            title = "Grok (xAI)",
            kind = ApiProviderKind.TRANSLATOR,
            portalUrl = "https://console.x.ai",
            freeTierSummary = "Requires an xAI API key (credits/free promo depending on account).",
            privacyAndCostNote = "Sends OCR/novel text directly to api.x.ai.",
            supportsModelSelection = true,
            defaultEndpoint = "https://api.x.ai/v1/chat/completions",
            defaultModel = "grok-3-mini",
            tutorialSteps = listOf(
                "Create or open your API key in the xAI Console (console.x.ai).",
                "Paste the xAI key (starts with 'xai-...') and pick a model such as grok-3-mini or grok-3.",
            ),
            troubleshootingTips = listOf(
                "Do not confuse Groq Cloud keys ('gsk_...') with xAI Grok keys ('xai-...').",
            ),
        ),
        ApiProviderGuide(
            providerId = PROVIDER_TRANS_DEEPL,
            title = "DeepL API",
            kind = ApiProviderKind.TRANSLATOR,
            portalUrl = "https://www.deepl.com/pro-api",
            freeTierSummary = "DeepL API Free: 500,000 chars/month (':fx' key) or Developer Free trial up to 1,000,000 chars; sign-up required.",
            privacyAndCostNote = "Project Nox automatically detects the ':fx' suffix to switch between api-free.deepl.com and api.deepl.com.",
            tutorialSteps = listOf(
                "Create a DeepL API Free account at deepl.com/pro-api.",
                "Copy your Authentication Key (ending in ':fx' on the free plan) under Account -> API Keys.",
                "Paste the key in the DeepL field in Project Nox and run Test.",
            ),
            troubleshootingTips = listOf(
                "Error 456: Free plan character quota reached (500k/month or Developer tier limit).",
            ),
        ),
        ApiProviderGuide(
            providerId = PROVIDER_TRANS_AZURE,
            title = "Azure AI Translator (F0 / Standard)",
            kind = ApiProviderKind.TRANSLATOR,
            portalUrl = "https://portal.azure.com/#create/Microsoft.CognitiveServicesTextTranslation",
            freeTierSummary = "Free F0 tier: 2,000,000 characters/month — ideal for auto-translating downloads.",
            privacyAndCostNote = "Sends text to your global or regional Microsoft Azure Translator v3.0 endpoint.",
            requiresEndpoint = false,
            requiresRegion = true,
            defaultRegion = "global",
            defaultEndpoint = "https://api.cognitive.microsofttranslator.com",
            tutorialSteps = listOf(
                "In Azure Portal, create a 'Translator' resource using the F0 tier (Free - 2M chars/month).",
                "Under 'Keys and Endpoint', copy KEY 1 and Region/Location (e.g., global, eastus, brazilsouth).",
                "Paste the key and region in Project Nox and click Test.",
            ),
            troubleshootingTips = listOf(
                "HTTP 401 with valid key: check the Region slug — use 'global' for global resources or exact region slug.",
            ),
        ),
        ApiProviderGuide(
            providerId = PROVIDER_TRANS_DEEPSEEK,
            title = "DeepSeek API",
            kind = ApiProviderKind.TRANSLATOR,
            portalUrl = "https://platform.deepseek.com/api_keys",
            freeTierSummary = "Low-cost pay-as-you-go API per million tokens (no recurring free tier).",
            privacyAndCostNote = "Sends text to api.deepseek.com for DeepSeek-V3/Chat models.",
            supportsModelSelection = true,
            defaultModel = "deepseek-chat",
            defaultEndpoint = "https://api.deepseek.com/v1/chat/completions",
            tutorialSteps = listOf(
                "Visit platform.deepseek.com/api_keys and generate an API key ('sk-...').",
                "Add minimum top-up balance if using a new account.",
                "Paste the key into Project Nox keeping the 'deepseek-chat' model.",
            ),
            troubleshootingTips = listOf(
                "HTTP 402 Insufficient Balance: add credits to your DeepSeek Platform wallet.",
            ),
        ),
        ApiProviderGuide(
            providerId = PROVIDER_TRANS_LIBRE,
            title = "LibreTranslate (Open Source)",
            kind = ApiProviderKind.TRANSLATOR,
            portalUrl = "https://libretranslate.com/",
            freeTierSummary = "100% free and unlimited when self-hosted (Docker/PC); public instances usually require a key.",
            privacyAndCostNote = "With a local LAN instance, no word leaves your network.",
            requiresApiKey = false,
            requiresEndpoint = true,
            defaultEndpoint = "https://libretranslate.com/translate",
            tutorialSteps = listOf(
                "Run 'docker run -ti --rm -p 5000:5000 libretranslate/libretranslate' on your PC, or get access on libretranslate.com.",
                "Point the URL to http://YOUR-IP:5000/translate (or http://10.0.2.2:5000/translate on Android emulator).",
                "Provide an API Key only if your server requires authentication.",
            ),
            troubleshootingTips = listOf(
                "If HTTP 400 API key required appears on the official public URL, host locally or enter a valid key.",
            ),
        ),
        ApiProviderGuide(
            providerId = PROVIDER_TRANS_CUSTOM_OPENAI,
            title = "Custom API (OpenAI / Ollama / OpenRouter)",
            kind = ApiProviderKind.TRANSLATOR,
            portalUrl = "https://openrouter.ai/keys",
            freeTierSummary = "Free on local models (Ollama / LM Studio) or billed per chosen provider.",
            privacyAndCostNote = "Supports any gateway compatible with OpenAI Chat Completions format.",
            requiresApiKey = false,
            requiresEndpoint = true,
            supportsModelSelection = true,
            defaultEndpoint = "https://api.openai.com/v1/chat/completions",
            defaultModel = "gpt-4o-mini",
            tutorialSteps = listOf(
                "Enter the full chat completions URL (e.g., https://openrouter.ai/api/v1/chat/completions or http://192.168.1.10:11434/v1/chat/completions).",
                "Enter the exact model ID available on your provider.",
                "Add an API Key if connecting to an authenticated external endpoint.",
            ),
            troubleshootingTips = listOf(
                "Always include the complete '/chat/completions' or '/v1/chat/completions' path in the URL.",
            ),
        ),
        ApiProviderGuide(
            providerId = PROVIDER_TRANS_MYMEMORY,
            title = "MyMemory (Free Keyless Online)",
            kind = ApiProviderKind.TRANSLATOR,
            portalUrl = "https://mymemory.translated.net/doc/spec.php",
            freeTierSummary = "5,000 chars/day anonymous or 50,000 chars/day free by providing a contact email.",
            privacyAndCostNote = "Sends recognized text to api.mymemory.translated.net.",
            requiresApiKey = false,
            tutorialSteps = listOf(
                "Ready to use without any key or registration.",
                "Optionally provide a valid contact email below to raise the free daily quota from 5k to 50k chars/day.",
            ),
            troubleshootingTips = listOf(
                "When daily free quota is reached, wait until reset or switch to Google Translate / ML Kit Offline.",
            ),
        ),
    )

    fun get(providerId: String): ApiProviderGuide? = all.firstOrNull { it.providerId == providerId }
}
