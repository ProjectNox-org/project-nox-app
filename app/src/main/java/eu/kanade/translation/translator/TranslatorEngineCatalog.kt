package eu.kanade.translation.translator

import java.util.Locale

data class TranslatorEngineRatingInfo(
    val ordinalId: Int,
    val id: String,
    val title: String,
    val isLocalOffline: Boolean,
    val overallScore: Double?,
    val qualityNote: String,
    val speedNote: String,
    val pricingSummary: String,
    val requiresApiKey: Boolean,
    val requiresAccount: Boolean,
    val supportsNovels: Boolean,
    val supportsManga: Boolean,
    val measurementStatus: String,
    val pros: List<String>,
    val cons: List<String>,
    val recommendedFor: String,
) {
    val formattedScore: String
        get() = overallScore?.let { String.format(Locale.US, "%.1f / 10", it) } ?: when (Locale.getDefault().language) {
            "pt" -> "Não validado"
            "es" -> "No validado"
            "ar" -> "غير متحقق منه"
            else -> "Not validated"
        }
}

/**
 * Documented catalog and honest scoring ledger for all translation engines in Nox AutoTranslate
 * (covering both Manga/Comics and Novels).
 */
object TranslatorEngineCatalog {

    val all: List<TranslatorEngineRatingInfo> = listOf(
        TranslatorEngineRatingInfo(
            ordinalId = 10,
            id = "mega",
            title = "Ultra Tradução (Recomendado • Híbrido Gratuito)",
            isLocalOffline = false,
            overallScore = 8.4,
            qualityNote = "Orquestra Google + verificação MyMemory/ML Kit apenas em blocos ambíguos/fracos, com glossário da obra e pós-edição PT-BR/RTL.",
            speedNote = "Rápido em lote e totalmente funcional 100% offline via ML Kit quando offline estrito ou sem rede.",
            pricingSummary = "100% gratuito, sem conta e sem chave de API obrigatória (opcionalmente aceita e-mail no MyMemory)",
            requiresApiKey = false,
            requiresAccount = false,
            supportsNovels = true,
            supportsManga = true,
            measurementStatus = "Ensemble unificado gratuito (offline-capable + consenso online sem API key)",
            pros = listOf(
                "Zero API Key, zero PC: escolhe o melhor candidato entre Google, MyMemory e ML Kit local.",
                "Respeita modo offline estrito e consentimento sem nunca enviar diálogos sem autorização.",
                "Pontua preservação numérica, negações, tokens de glossário e script de destino (incl. Árabe RTL e PT-BR).",
            ),
            cons = listOf(
                "No modo 100% offline, depende dos pacotes ML Kit baixados (~30 MB/idioma).",
            ),
            recommendedFor = "Padrão recomendado para todos os usuários no Android sem API Key.",
        ),
        TranslatorEngineRatingInfo(
            ordinalId = 0,
            id = "mlkit",
            title = "Google ML Kit (Offline)",
            isLocalOffline = true,
            overallScore = 6.2,
            qualityNote = "60/60 itens avaliados em Modo Avião real (chrF-4=0.3697, EN=0.5768; CJK sofre alucinações leves). 0 vazamentos PT-EU.",
            speedNote = "Medição real offline: P50=244 ms / P95=321 ms (Modo Avião) após baixar pacotes locais.",
            pricingSummary = "100% gratuito, offline, sem conta e sem chave de API",
            requiresApiKey = false,
            requiresAccount = false,
            supportsNovels = true,
            supportsManga = true,
            measurementStatus = "Medido em benchmark PT-BR (60 itens • Modo Avião real)",
            pros = listOf(
                "Funciona 100% em Modo Avião (60/60 concluídos sem falhas) sem limite de cota ou chave.",
                "Latência baixa e constante (P50=244 ms, P95=321 ms).",
                "Zero vazamentos de português europeu (PT-EU) após pós-edição PT-BR.",
            ),
            cons = listOf(
                "Exige download prévio dos modelos de idiomas pelo Gerenciador Offline (~30 MB por idioma).",
                "Qualidade limitada em japonês/coreano/chinês (chrF-4 CJK 0.25–0.31) frente a nuvem/LLMs.",
            ),
            recommendedFor = "Leitura 100% offline em Inglês/Espanhol sem internet ou sem chave de API.",
        ),
        TranslatorEngineRatingInfo(
            ordinalId = 1,
            id = "google",
            title = "Google Tradutor (Web Gratuito)",
            isLocalOffline = false,
            overallScore = 7.9,
            qualityNote = "Medição real (60 itens): chrF-4=0.5378 (EN=0.7057, ES=0.5960, KO=0.4645, JA=0.4471, ZH=0.4305), glossário 66.7%, 0 vazamentos PT-EU e 0 sufixos 'null'.",
            speedNote = "Medição real: P50=335 ms / P95=880 ms por diálogo via gtx HTTP.",
            pricingSummary = "Gratuito, sem conta e sem chave de API (sujeito a limite de taxa público)",
            requiresApiKey = false,
            requiresAccount = false,
            supportsNovels = true,
            supportsManga = true,
            measurementStatus = "Medido em benchmark PT-BR (60 itens • online sem credencial)",
            pros = listOf(
                "Zero configuração e fluência sólida em EN/ES/PT-BR/CJK sem API Key.",
                "Suporta mangás em lote e parágrafos de novels com correção contra 'null' em CJK.",
            ),
            cons = listOf(
                "Depende de internet e pode sofrer throttling temporário em downloads massivos.",
                "Expressões idiomáticas literais e nomes hangul fora do glossário ainda perdem nuance frente a LLMs.",
            ),
            recommendedFor = "Uso gratuito diário com internet sem precisar criar conta ou gerar chaves.",
        ),
        TranslatorEngineRatingInfo(
            ordinalId = 2,
            id = "gemini",
            title = "Google Gemini (API)",
            isLocalOffline = false,
            overallScore = null,
            qualityNote = "Altíssima coesão contextual com prompt especializado para quadrinhos e novels.",
            speedNote = "Depende do modelo (Flash / Flash-Lite) e cota da chave (Não validado sem chave).",
            pricingSummary = "API Key Google AI Studio (cota gratuita com limite de RPM ou plano pago)",
            requiresApiKey = true,
            requiresAccount = true,
            supportsNovels = true,
            supportsManga = true,
            measurementStatus = "Não validado (requer chave de API do usuário)",
            pros = listOf(
                "Preserva registro, pronomes, honras CJK e tom literário com contexto de página.",
            ),
            cons = listOf(
                "Exige chave API válida e respeita cota de requisições por minuto.",
            ),
            recommendedFor = "Máxima fidelidade narrativa em mangás e novels.",
        ),
        TranslatorEngineRatingInfo(
            ordinalId = 3,
            id = "groq",
            title = "Groq Cloud (LLM Rápido)",
            isLocalOffline = false,
            overallScore = null,
            qualityNote = "Boa fluência com Llama 3.3 / Qwen dependendo do modelo escolhido.",
            speedNote = "Inferência extremamente veloz em nuvem (Não validado sem chave).",
            pricingSummary = "API Key Groq Cloud (faixa gratuita com limite diário/RPM ou plano pago)",
            requiresApiKey = true,
            requiresAccount = true,
            supportsNovels = true,
            supportsManga = true,
            measurementStatus = "Não validado (requer chave de API do usuário)",
            pros = listOf(
                "Latência mínima entre todos os tradutores baseados em LLM.",
            ),
            cons = listOf(
                "Exige conta/chave Groq e respeita janela de tokens por minuto.",
            ),
            recommendedFor = "Tradução interativa rápida página a página com qualidade de LLM.",
        ),
        TranslatorEngineRatingInfo(
            ordinalId = 11,
            id = "grok",
            title = "Grok (xAI)",
            isLocalOffline = false,
            overallScore = null,
            qualityNote = "Tradução contextual com modelos Grok (xAI) via api.x.ai.",
            speedNote = "Baixa latência com grok-3-mini (Não validado sem chave xAI).",
            pricingSummary = "API Key xAI (console.x.ai)",
            requiresApiKey = true,
            requiresAccount = true,
            supportsNovels = true,
            supportsManga = true,
            measurementStatus = "Não validado (requer chave de API xAI)",
            pros = listOf(
                "Endpoint oficial api.x.ai separado do Groq Cloud.",
            ),
            cons = listOf(
                "Exige chave da API xAI ('xai-...') independente.",
            ),
            recommendedFor = "Usuários com créditos/chave xAI que desejam modelos Grok.",
        ),
        TranslatorEngineRatingInfo(
            ordinalId = 4,
            id = "deepl",
            title = "DeepL API",
            isLocalOffline = false,
            overallScore = null,
            qualityNote = "Naturalidade excelente em PT-BR, EN, ES e JA/ZH.",
            speedNote = "REST de baixa latência (Não validado sem chave).",
            pricingSummary = "Plano Free até 500.000 chars/mês ou Pro (requer conta + API Key)",
            requiresApiKey = true,
            requiresAccount = true,
            supportsNovels = true,
            supportsManga = true,
            measurementStatus = "Não validado (requer chave de API do usuário)",
            pros = listOf(
                "Português brasileiro muito natural com endpoint dedicado Free/Pro.",
            ),
            cons = listOf(
                "Cadastro no DeepL exige verificação em regiões com restrição de conta gratuita.",
            ),
            recommendedFor = "Novels e mangás onde fluência gramatical em PT-BR é prioridade.",
        ),
        TranslatorEngineRatingInfo(
            ordinalId = 5,
            id = "azure_translator",
            title = "Azure AI Translator (F0 / Pago)",
            isLocalOffline = false,
            overallScore = null,
            qualityNote = "Tradução neural consistente para dezenas de idiomas incluindo PT-BR/JA/KO/ZH.",
            speedNote = "Baixa latência em lote via JSON API v3.0 (Não validado sem chave).",
            pricingSummary = "Camada F0 gratuita (2 milhões chars/mês) ou Pay-As-You-Go; exige Key + Region",
            requiresApiKey = true,
            requiresAccount = true,
            supportsNovels = true,
            supportsManga = true,
            measurementStatus = "Não validado (requer chave e região Azure)",
            pros = listOf(
                "Cota gratuita mensal de 2 milhões de caracteres — ótima para baixar capítulos.",
            ),
            cons = listOf(
                "Exige criação de recurso Microsoft Azure e configuração de Região.",
            ),
            recommendedFor = "Tradução automática em massa de downloads usando o tier gratuito F0.",
        ),
        TranslatorEngineRatingInfo(
            ordinalId = 6,
            id = "deepseek",
            title = "DeepSeek API",
            isLocalOffline = false,
            overallScore = null,
            qualityNote = "Excelente compreensão de Chinês/Japonês/Inglês para PT-BR e adaptação cultural.",
            speedNote = "Streaming/JSON compatível OpenAI (Não validado sem chave).",
            pricingSummary = "API Key pré-paga por token de baixo custo (sem cota gratuita fixa)",
            requiresApiKey = true,
            requiresAccount = true,
            supportsNovels = true,
            supportsManga = true,
            measurementStatus = "Não validado (requer chave DeepSeek)",
            pros = listOf(
                "Domínio excepcional de termos wuxia/xianxia em manhuas e novels chinesas.",
            ),
            cons = listOf(
                "Exige saldo mínimo pré-pago na plataforma DeepSeek.",
            ),
            recommendedFor = "Manhuas e webnovels chinesas/japonesas com foco em custo-benefício.",
        ),
        TranslatorEngineRatingInfo(
            ordinalId = 7,
            id = "libre_translate",
            title = "LibreTranslate (Open Source)",
            isLocalOffline = false,
            overallScore = null,
            qualityNote = "Qualidade baseada em Argos Translate; melhor em línguas europeias/EN/ES/PT.",
            speedNote = "Depende do servidor configurado (LAN ou instância pública).",
            pricingSummary = "Gratuito em servidor próprio (Docker/PC) ou com chave em instâncias públicas",
            requiresApiKey = false,
            requiresAccount = false,
            supportsNovels = true,
            supportsManga = true,
            measurementStatus = "Não validado (depende da URL configurada pelo usuário)",
            pros = listOf(
                "100% open-source e auto-hospedável em rede local sem enviar dados a terceiros.",
            ),
            cons = listOf(
                "Qualidade CJK inferior a LLMs e instâncias públicas costumam exigir API Key.",
            ),
            recommendedFor = "Usuários que valorizam privacidade com servidor próprio em casa.",
        ),
        TranslatorEngineRatingInfo(
            ordinalId = 8,
            id = "custom_openai",
            title = "API Customizada (OpenAI / Ollama / OpenRouter)",
            isLocalOffline = false,
            overallScore = null,
            qualityNote = "Depende inteiramente do modelo configurado pelo usuário.",
            speedNote = "Variável conforme servidor local (GPU) ou API externa.",
            pricingSummary = "Gratuito em Ollama/LM Studio local ou conforme plano OpenRouter/Together",
            requiresApiKey = false,
            requiresAccount = false,
            supportsNovels = true,
            supportsManga = true,
            measurementStatus = "Não validado (depende do endpoint e modelo do usuário)",
            pros = listOf(
                "Compatível com qualquer provedor `/v1/chat/completions`, local ou nuvem.",
            ),
            cons = listOf(
                "Requer preencher URL Base e nome do modelo manualmente.",
            ),
            recommendedFor = "Usuários avançados rodando LLMs locais ou gateways customizados.",
        ),
        TranslatorEngineRatingInfo(
            ordinalId = 9,
            id = "mymemory",
            title = "MyMemory (Online Gratuito)",
            isLocalOffline = false,
            overallScore = 7.6,
            qualityNote = "Medição real PT-BR (60/60 itens): chrF-4=0.6444 (ES=0.7901, EN=0.7126, ZH=0.6085, JA=0.5677, KO=0.5577), 0 vazamentos PT-EU.",
            speedNote = "Medição real REST (`mt=1`): P50=1067 ms / P95=2138 ms por requisição (cota gratuita 5k chars/dia ou 50k/dia com e-mail).",
            pricingSummary = "Categoria A — Gratuito online sem API Key (5k chars/dia ou 50k/dia com e-mail opcional)",
            requiresApiKey = false,
            requiresAccount = false,
            supportsNovels = true,
            supportsManga = true,
            measurementStatus = "Medido ao vivo em benchmark PT-BR (60 itens via REST mt=1)",
            pros = listOf(
                "Zero chave de API e documentação REST oficial pública (`60/60` sem HTTP 429 no teste).",
                "Forte qualidade em EN/ES/ZH -> PT-BR e ampliável para 50 mil chars/dia informando apenas e-mail.",
            ),
            cons = listOf(
                "Cota diária fixa (5.000 chars anônimo / 50.000 com e-mail) e limite de 500 bytes por requisição.",
                "Latência média maior (P50=1067 ms) frente a ML Kit (244 ms) e Google (335 ms).",
            ),
            recommendedFor = "Reserva gratuita online imediata quando o Google Tradutor estiver sob limite temporário.",
        ),
    )

    fun byOrdinal(ordinal: Int): TranslatorEngineRatingInfo {
        return all.firstOrNull { it.ordinalId == ordinal } ?: all.first()
    }
}
