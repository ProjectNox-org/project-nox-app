package eu.kanade.tachiyomi.extension.novel.translation

import eu.kanade.translation.translator.TextTranslators

data class NovelTranslatorEngineInfo(
    val engine: TextTranslators,
    val title: String,
    val category: String,
    val isOffline: Boolean,
    val supportsHtmlPreservation: Boolean,
    val supportsGlossary: Boolean,
    val supportsBatchQueue: Boolean,
    val recommendedConcurrency: Int,
    val maxFragmentChars: Int,
    val validationStatus: String,
    val pricingSummary: String,
    val pros: List<String>,
    val cons: List<String>,
)

data class OfflineNmtStudyCandidate(
    val architecture: String,
    val diskFootprintMb: String,
    val estimatedRamMb: String,
    val license: String,
    val supportsPtBrDirect: String,
    val decision: String,
    val rationale: String,
)

/**
 * Catalog of Novel translation engines + documented offline NMT architectural viability study.
 */
object NovelTranslatorEngineCatalog {

    val all: List<NovelTranslatorEngineInfo> = listOf(
        NovelTranslatorEngineInfo(
            engine = TextTranslators.MLKIT,
            title = "ML Kit Translate (On-Device Offline)",
            category = "Local offline gratuito",
            isOffline = true,
            supportsHtmlPreservation = true,
            supportsGlossary = true,
            supportsBatchQueue = true,
            recommendedConcurrency = 2,
            maxFragmentChars = 1_800,
            validationStatus = "Validado no dispositivo (novel-translation-v1: 216/216 trechos, 14/14 HTML, 4/4 capítulos e 4/4 glossário; online P50=229 ms / P95=318 ms; Modo Avião real 216/216, P50=260 ms / P95=395 ms)",
            pricingSummary = "100% gratuito e offline após baixar modelos de idioma (~30 MB por idioma)",
            pros = listOf(
                "Funciona em Modo Avião real com zero tráfego de rede e latência local previsível.",
                "Compatível com preservação HTML por nós de texto e glossário protegido da obra.",
            ),
            cons = listOf(
                "Menos naturalidade literária que LLMs em metáforas longas e honoríficos complexos.",
            ),
        ),
        NovelTranslatorEngineInfo(
            engine = TextTranslators.GOOGLE,
            title = "Google Translate (Gratuito Online)",
            category = "Nuvem gratuito",
            isOffline = false,
            supportsHtmlPreservation = true,
            supportsGlossary = true,
            supportsBatchQueue = true,
            recommendedConcurrency = 2,
            maxFragmentChars = 2_400,
            validationStatus = "Bloqueio estrito em Modo Avião validado (220/220 OFFLINE_BLOCKED) e protocolo/erros validados via HTTP mockado; endpoint público retornou bloqueio anti-bot (302 /sorry/) no IP do emulador",
            pricingSummary = "Gratuito, sem chave de API (requer internet; respeita cota/limite de taxa)",
            pros = listOf(
                "Ampla cobertura de idiomas (EN/JA/KO/ZH -> PT-BR) sem precisar configurar chaves.",
                "Rápido e fiel na preservação de tags via fragmentador Jsoup + Tadami.",
            ),
            cons = listOf(
                "Requer internet; tradução literal em pronomes e gírias de webnovels comparada a LLMs.",
            ),
        ),
        NovelTranslatorEngineInfo(
            engine = TextTranslators.GEMINI,
            title = "Google Gemini (Literário / LLM)",
            category = "LLM via API Key",
            isOffline = false,
            supportsHtmlPreservation = true,
            supportsGlossary = true,
            supportsBatchQueue = true,
            recommendedConcurrency = 3,
            maxFragmentChars = 6_500,
            validationStatus = "Validado via HTTP mockado (sucesso, HTTP 401, HTTP 429 retry, JSON malformado); live requer chave do usuário",
            pricingSummary = "Google AI Studio (tier gratuito limitado / pago por token)",
            pros = listOf(
                "Excelente coesão narrativa em capítulos longos, preservação de gênero e glossário.",
            ),
            cons = listOf(
                "Requer chave Gemini própria e internet.",
            ),
        ),
        NovelTranslatorEngineInfo(
            engine = TextTranslators.GROQ,
            title = "Groq Cloud (Qwen / Llama Rápido)",
            category = "LLM via API Key",
            isOffline = false,
            supportsHtmlPreservation = true,
            supportsGlossary = true,
            supportsBatchQueue = true,
            recommendedConcurrency = 2,
            maxFragmentChars = 3_200,
            validationStatus = "Validado via HTTP mockado (sucesso + rate-limit headers + stripping de thinking tags); live requer chave",
            pricingSummary = "Tier gratuito com RPM limitado ou planos pagos GroqCloud",
            pros = listOf(
                "Inferência ultrarrápida para capítulos em lote.",
            ),
            cons = listOf(
                "Requer chave Groq e limites de TPM/RPM em contas gratuitas.",
            ),
        ),
        NovelTranslatorEngineInfo(
            engine = TextTranslators.GROK,
            title = "Grok (xAI — LLM via API Key)",
            category = "LLM via API Key",
            isOffline = false,
            supportsHtmlPreservation = true,
            supportsGlossary = true,
            supportsBatchQueue = true,
            recommendedConcurrency = 2,
            maxFragmentChars = 4_000,
            validationStatus = "Endpoint oficial xAI (api.x.ai) dedicado, credenciais isoladas do Groq Cloud e catálogo de modelos Grok",
            pricingSummary = "API xAI (api.x.ai — créditos ou pagamento por uso)",
            pros = listOf(
                "Interpretação natural de diálogos e gírias com modelos Grok (ex.: grok-3-mini).",
            ),
            cons = listOf(
                "Requer chave própria da xAI e conexão com a internet.",
            ),
        ),
        NovelTranslatorEngineInfo(
            engine = TextTranslators.DEEPL,
            title = "DeepL API (Alta Fluência)",
            category = "NMT via API Key",
            isOffline = false,
            supportsHtmlPreservation = true,
            supportsGlossary = true,
            supportsBatchQueue = true,
            recommendedConcurrency = 2,
            maxFragmentChars = 2_800,
            validationStatus = "Validado via HTTP mockado (endpoints free/pro + HTTP 456 cota); live requer chave DeepL",
            pricingSummary = "DeepL Free (500 mil chars/mês) ou Pro",
            pros = listOf(
                "Português brasileiro muito natural e suporte nativo a parâmetro context.",
            ),
            cons = listOf(
                "Exige chave DeepL com limite mensal gratuito.",
            ),
        ),
        NovelTranslatorEngineInfo(
            engine = TextTranslators.AZURE_TRANSLATOR,
            title = "Microsoft Azure Translator",
            category = "NMT via API Key",
            isOffline = false,
            supportsHtmlPreservation = true,
            supportsGlossary = true,
            supportsBatchQueue = true,
            recommendedConcurrency = 2,
            maxFragmentChars = 2_600,
            validationStatus = "Validado via HTTP mockado (sucesso + erro 401); live requer chave Azure",
            pricingSummary = "Plano F0 gratuito até 2M chars/mês (conta Azure)",
            pros = listOf(
                "Estável para grandes volumes de capítulos.",
            ),
            cons = listOf(
                "Exige chave e região do Azure.",
            ),
        ),
        NovelTranslatorEngineInfo(
            engine = TextTranslators.DEEPSEEK,
            title = "DeepSeek Chat API (CJK -> PT)",
            category = "LLM via API Key",
            isOffline = false,
            supportsHtmlPreservation = true,
            supportsGlossary = true,
            supportsBatchQueue = true,
            recommendedConcurrency = 2,
            maxFragmentChars = 4_000,
            validationStatus = "Validado via HTTP mockado (OpenAI-compatible); live requer chave DeepSeek",
            pricingSummary = "Pago por uso (custo baixo por milhão de tokens)",
            pros = listOf(
                "Altíssima qualidade em webnovels chinesas (xianxia/wuxia) e coreanas.",
            ),
            cons = listOf(
                "Requer chave DeepSeek e internet.",
            ),
        ),
        NovelTranslatorEngineInfo(
            engine = TextTranslators.LIBRE_TRANSLATE,
            title = "LibreTranslate (Open Source / LAN)",
            category = "Auto-hospedado ou Público",
            isOffline = false,
            supportsHtmlPreservation = true,
            supportsGlossary = true,
            supportsBatchQueue = true,
            recommendedConcurrency = 2,
            maxFragmentChars = 2_200,
            validationStatus = "Validado via HTTP mockado; compatível com instância local em rede LAN",
            pricingSummary = "Gratuito em servidor próprio (LAN/self-hosted) ou chave pública",
            pros = listOf(
                "Código aberto; pode rodar em PC/NAS local sem enviar dados a terceiros.",
            ),
            cons = listOf(
                "Qualidade inferior em CJK literário comparada a DeepL e LLMs.",
            ),
        ),
        NovelTranslatorEngineInfo(
            engine = TextTranslators.CUSTOM_OPENAI,
            title = "Custom OpenAI / OpenRouter / Claude / Ollama",
            category = "Endpoint Customizado (Nuvem ou LAN)",
            isOffline = false,
            supportsHtmlPreservation = true,
            supportsGlossary = true,
            supportsBatchQueue = true,
            recommendedConcurrency = 2,
            maxFragmentChars = 4_000,
            validationStatus = "Validado via HTTP mockado (OpenAI Chat Completions, OpenRouter e Anthropic Claude Messages API)",
            pricingSummary = "Depende do provedor configurado (gratuito via Ollama/vLLM na rede local)",
            pros = listOf(
                "Suporta OpenAI, OpenRouter, Anthropic Claude e servidores locais compatíveis (Ollama/LM Studio).",
            ),
            cons = listOf(
                "Requer configuração manual de endpoint, modelo e credencial quando aplicável.",
            ),
        ),
        NovelTranslatorEngineInfo(
            engine = TextTranslators.MYMEMORY,
            title = "MyMemory (Online Gratuito sem Chave)",
            category = "Categoria A — Online gratuito sem chave",
            isOffline = false,
            supportsHtmlPreservation = true,
            supportsGlossary = true,
            supportsBatchQueue = true,
            recommendedConcurrency = 1,
            maxFragmentChars = 450,
            validationStatus = "Integrado com chunking <=450 chars, mt=1 e tratamento de cota HTTP 429",
            pricingSummary = "Gratuito sem chave (5.000 chars/dia anônimo ou 50.000 chars/dia com e-mail opcional)",
            pros = listOf(
                "API REST oficial documentada, zero API Key obrigatória e fallback imediato para inglês/português.",
            ),
            cons = listOf(
                "Limite diário de caracteres e blocos curtos por requisição.",
            ),
        ),
        NovelTranslatorEngineInfo(
            engine = TextTranslators.MEGA,
            title = "Ultra Tradução (Recomendado • Híbrido Gratuito)",
            category = "Offline + Online gratuito consensual",
            isOffline = false,
            supportsHtmlPreservation = true,
            supportsGlossary = true,
            supportsBatchQueue = true,
            recommendedConcurrency = 2,
            maxFragmentChars = 2_400,
            validationStatus = "Validado em suíte unitária com fallback offline ML Kit e consenso multi-motor",
            pricingSummary = "100% gratuito sem API Key (offline ML Kit ou Google + MyMemory com consentimento)",
            pros = listOf(
                "Mantém fallback offline confiável e escolhe o melhor candidato por consenso e fidelidade numérica/negativa.",
            ),
            cons = listOf(
                "Caminho online requer internet e consentimento prévio.",
            ),
        ),
    )

    /** Viability matrix for bundling or downloading alternative local NMT stacks on Android. */
    val offlineNmtViabilityStudy: List<OfflineNmtStudyCandidate> = listOf(
        OfflineNmtStudyCandidate(
            architecture = "Google ML Kit Translate (Adotado)",
            diskFootprintMb = "~30 MB por idioma (download sob demanda fora do APK)",
            estimatedRamMb = "90–145 MB PSS adicional",
            license = "Google Play Services / ML Kit Terms",
            supportsPtBrDirect = "Sim (EN/JA/KO/ZH/ES/FR -> PT)",
            decision = "ADOTADO COMO PADRÃO OFFLINE",
            rationale = "Menor footprint no APK (0 MB extra embutido), suporte direto a PT/EN/JA/KO/ZH e operação offline estável em Modo Avião.",
        ),
        OfflineNmtStudyCandidate(
            architecture = "OPUS-MT / Bergamot (Marian NMT / ONNX int8)",
            diskFootprintMb = "18–65 MB por par unidirecional (~220 MB para cobrir EN/JA/KO/ZH -> PT)",
            estimatedRamMb = "140–240 MB por sessão ativa",
            license = "MIT / MPL-2.0 (Open Source)",
            supportsPtBrDirect = "Parcial (EN->PT existe; JA/KO/ZH exigem pivô duplo via EN)",
            decision = "CANDIDATO OPCIONAL FUTURO",
            rationale = "Exige runtime SentencePiece + beam-search ONNX dedicado e modelos pivô em CJK para atingir PT-BR.",
        ),
        OfflineNmtStudyCandidate(
            architecture = "Meta NLLB-200 Distilled 600M (CTranslate2 INT8)",
            diskFootprintMb = "620–900 MB (modelo único multilíngue)",
            estimatedRamMb = "950–1.350 MB RSS/PSS durante decodificação",
            license = "CC-BY-NC-4.0 (Uso não comercial)",
            supportsPtBrDirect = "Sim (200 idiomas sem pivô)",
            decision = "DESCARTADO PARA EMBARQUE MOBILE",
            rationale = "Incompatível com orçamento de APK/RAM (<260 MB PSS alvo) e licença não comercial impede distribuição comercial padrão.",
        ),
        OfflineNmtStudyCandidate(
            architecture = "LLM Quantizado Local (Qwen2.5-1.5B / Gemma-2B Q4 via llama.cpp)",
            diskFootprintMb = "1.0–1.8 GB em disco",
            estimatedRamMb = "1.6–2.6 GB RAM dedicados",
            license = "Apache-2.0 / Gemma Terms",
            supportsPtBrDirect = "Sim, com alta fluência literária",
            decision = "SUPORTADO VIA ENDPOINT LAN (Ollama/Custom OpenAI)",
            rationale = "Ideal rodando em PC/servidor local na rede (Custom OpenAI / Ollama) em vez de competir por RAM no processo Android.",
        ),
    )

    fun findByEngine(engine: TextTranslators): NovelTranslatorEngineInfo? =
        all.firstOrNull { it.engine == engine }
}
