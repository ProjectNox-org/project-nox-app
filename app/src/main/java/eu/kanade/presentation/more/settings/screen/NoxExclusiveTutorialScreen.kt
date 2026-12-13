package eu.kanade.presentation.more.settings.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.util.Screen

enum class NoxExclusiveTutorialTopic {
    TRANSLATION,
    TELEGRAM_CLOUD,
    TELEGRAM_EXTENSION,
    DISCORD,
}

private data class TutorialStepSpec(
    val title: String,
    val body: String,
)

private data class TutorialFaqSpec(
    val question: String,
    val answer: String,
)

private data class ExclusiveTutorialSpec(
    val headerTitle: String,
    val heroTitle: String,
    val heroSubtitle: String,
    val tipTitle: String,
    val tipBody: String,
    val icon: ImageVector,
    val steps: List<TutorialStepSpec>,
    val faqs: List<TutorialFaqSpec>,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NoxExclusiveHeroCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badgeText: String,
    badgeActive: Boolean,
    primaryActionLabel: String? = null,
    onPrimaryAction: (() -> Unit)? = null,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
    tutorialActionLabel: String = "Tutorial guiado",
    onOpenTutorial: () -> Unit,
) {
    val accent = if (badgeActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.42f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            accent.copy(alpha = 0.14f),
                            MaterialTheme.colorScheme.surfaceContainerHigh,
                        ),
                    ),
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = accent.copy(alpha = 0.18f),
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (primaryActionLabel != null && onPrimaryAction != null) {
                    Button(
                        onClick = onPrimaryAction,
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                    ) {
                        Text(primaryActionLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (secondaryActionLabel != null && onSecondaryAction != null) {
                    OutlinedButton(
                        onClick = onSecondaryAction,
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                    ) {
                        Text(secondaryActionLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                OutlinedButton(
                    onClick = onOpenTutorial,
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(tutorialActionLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

class NoxExclusiveTutorialScreen(
    private val topic: NoxExclusiveTutorialTopic,
) : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val spec = remember(topic) { tutorialSpecFor(topic) }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = spec.headerTitle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = { navigator.pop() }) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null)
                        }
                    },
                )
            },
        ) { paddingValues ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .navigationBarsPadding()
                    .imePadding(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "hero") {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = spec.icon,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = spec.heroTitle,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = spec.heroSubtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                item(key = "steps_header") {
                    Text(
                        text = "Passo a passo",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }

                itemsIndexed(spec.steps, key = { idx, _ -> "step_$idx" }) { index, step ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "${index + 1}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = step.title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = step.body,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                item(key = "tip") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = spec.tipTitle,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = spec.tipBody,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }

                item(key = "faq_header") {
                    Text(
                        text = "Dúvidas frequentes",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }

                itemsIndexed(spec.faqs, key = { idx, _ -> "faq_$idx" }) { idx, faq ->
                    ResponsiveFaqCard(
                        question = faq.question,
                        answer = faq.answer,
                        initiallyExpanded = idx == 0,
                    )
                }
            }
        }
    }
}

@Composable
private fun ResponsiveFaqCard(
    question: String,
    answer: String,
    initiallyExpanded: Boolean,
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded },
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 36.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = question,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                )
            }
            AnimatedVisibility(visible = expanded) {
                Text(
                    text = answer,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

private fun tutorialSpecFor(topic: NoxExclusiveTutorialTopic): ExclusiveTutorialSpec = when (topic) {
    NoxExclusiveTutorialTopic.TRANSLATION -> ExclusiveTutorialSpec(
        headerTitle = "Guia de Tradução do Nox",
        heroTitle = "Mega OCR + Mega Tradutor",
        heroSubtitle = "Qualidade máxima gratuita direto no celular, sem chave de API obrigatória e com opção de leitor instantâneo ou pré-renderizado.",
        tipTitle = "OCR × Tradução — entenda a diferença",
        tipBody = "O OCR lê as letras desenhadas na imagem e separa os balões; o Tradutor converte o texto reconhecido para o seu idioma, limpa a letra original sem cortar a borda do balão e diagrama a frase nova por cima.",
        icon = Icons.Outlined.Translate,
        steps = listOf(
            TutorialStepSpec(
                title = "Mega OCR como leitor padrão",
                body = "Combina detecção local gratuita (PP-OCRv6, ML Kit e análise de contorno dos balões) e suporta japonês vertical, coreano, chinês, inglês e webtoons longos.",
            ),
            TutorialStepSpec(
                title = "Mega Tradutor gratuito e híbrido",
                body = "Orquestra o tradutor neural offline, glossário aprendido por obra e provedores online gratuitos sem chave (quando permitidos), com fallback explícito em modo offline estrito.",
            ),
            TutorialStepSpec(
                title = "Capítulos baixados pré-renderizados",
                body = "A marca de concluído (✓) só aparece depois que cada página já está limpa e diagramada em disco. Abrir e rolar no leitor fica tão fluido quanto o capítulo original.",
            ),
            TutorialStepSpec(
                title = "Tradução ao vivo e Servidor no PC (opcional)",
                body = "Ative a tradução ao vivo diretamente em capítulos online sem baixar antes — e se posteriormente baixar o capítulo, o cache reutiliza páginas já traduzidas. Se tiver PC na mesma Wi-Fi, você pode conectar um servidor auxiliar em Opções Avançadas.",
            ),
        ),
        faqs = listOf(
            TutorialFaqSpec(
                question = "Funciona sem internet ou sem API paga?",
                answer = "Sim. Com os pacotes locais instalados (ML Kit / PP-OCRv6), você pode traduzir 100% offline sem chave de API. O modo híbrido gratuito apenas complementa frases complexas quando você autorizar uso online.",
            ),
            TutorialFaqSpec(
                question = "Funciona corretamente com árabe e idiomas RTL?",
                answer = "Sim. O renderizador aplica modelagem contextual Unicode (ligaduras, formas inicial/medial/final e ordem BiDi) mantendo cada fala exatamente dentro das coordenadas originais do balão.",
            ),
        ),
    )

    NoxExclusiveTutorialTopic.TELEGRAM_CLOUD -> ExclusiveTutorialSpec(
        headerTitle = "Guia da Nuvem Telegram",
        heroTitle = "Backup e Acervo na Nuvem em 2 Passos",
        heroSubtitle = "Guarde capítulos originais, traduzidos ou ambos com segurança no seu grupo ou fórum privado do Telegram.",
        tipTitle = "Proteção contra perda local (Issue #47)",
        tipBody = "Quando tradução automática e Nuvem Telegram estão ativas juntas, o Nox aguarda a tradução concluir antes de enviar e nunca apaga seus arquivos locais antes da confirmação de recuperabilidade no Telegram.",
        icon = Icons.Outlined.CloudSync,
        steps = listOf(
            TutorialStepSpec(
                title = "1. Crie seu Bot em segundos",
                body = "No assistente de 2 passos, toque em Abrir @BotFather, gere seu bot com /newbot e cole o token. O Nox valida o @usuário automaticamente.",
            ),
            TutorialStepSpec(
                title = "2. Detecte seu grupo ou fórum",
                body = "Adicione o bot como administrador do seu grupo privado (pode ser um Fórum com tópicos), envie qualquer mensagem nele e toque em Detectar chats — grupos de fórum exibem automaticamente os tópicos encontrados.",
            ),
            TutorialStepSpec(
                title = "Escolha o modo de envio e tópicos",
                body = "Defina se deseja enviar capítulos Originais, Somente Traduzidos (já diagramados em .cbz) ou Ambos, e escolha organizar tópicos do fórum por Obra, por Tipo de Mídia ou Manualmente.",
            ),
        ),
        faqs = listOf(
            TutorialFaqSpec(
                question = "Meus tópicos antigos no fórum aparecem automaticamente?",
                answer = "Toque em Descobrir tópicos no cartão principal da Nuvem Telegram: o Nox lê tópicos via Bot API e TDLib (quando disponível) e permite atribuí-los ou criar novos tópicos com 1 toque.",
            ),
            TutorialFaqSpec(
                question = "Onde ficam as opções avançadas (template de nome, Drive, Token)?",
                answer = "Na seção Configurações Avançadas logo abaixo dos controles essenciais, mantendo o uso diário limpo e sem jargões.",
            ),
        ),
    )

    NoxExclusiveTutorialTopic.TELEGRAM_EXTENSION -> ExclusiveTutorialSpec(
        headerTitle = "Guia da Extensão Telegram",
        heroTitle = "Catálogo Vivo de Canais e Grupos",
        heroSubtitle = "Leia mangás, novels e arquivos publicados em canais ou fóruns do Telegram diretamente dentro da biblioteca do Nox.",
        tipTitle = "Privacidade e Wi-Fi",
        tipBody = "Sua sessão TDLib permanece exclusivamente no seu aparelho. Use o filtro Wi-Fi e o modo de organização automático para evitar baixar arquivos grandes em dados móveis.",
        icon = Icons.Outlined.Forum,
        steps = listOf(
            TutorialStepSpec(
                title = "Abra o Gerenciador da Extensão",
                body = "Entre em Abrir Gerenciador da Extensão Telegram e adicione o @username, link de convite ou ID do canal/supergrupo desejado.",
            ),
            TutorialStepSpec(
                title = "Escolha a organização",
                body = "O modo Automático detecta se o canal publica uma única obra, várias obras por mensagem ou um tópico de fórum dedicado por série.",
            ),
            TutorialStepSpec(
                title = "Sincronize e leia no Nox",
                body = "Após sincronizar o canal, as obras aparecem na fonte Telegram do menu Explorar prontas para favoritar, ler e traduzir.",
            ),
        ),
        faqs = listOf(
            TutorialFaqSpec(
                question = "Diferença entre Nuvem Telegram e Extensão Telegram?",
                answer = "A Nuvem Telegram envia e restaura seus próprios backups/downloads para um grupo seu usando seu bot. A Extensão Telegram lê acervos publicados em canais e grupos usando sua conta conectada.",
            ),
        ),
    )

    NoxExclusiveTutorialTopic.DISCORD -> ExclusiveTutorialSpec(
        headerTitle = "Guia do Discord Rich Presence",
        heroTitle = "Identidade Nox + Escudo de Privacidade NSFW",
        heroSubtitle = "Mostre o que você está lendo ou assistindo com visual próprio do Project Nox e proteção automática de obras sensíveis.",
        tipTitle = "Escudo Inteligente Antes do Envio",
        tipBody = "O classificador analisa fonte NSFW, gêneros (+18, ecchi, hentai), categorias da biblioteca e marcadores antes de montar qualquer pacote para o Discord. Nada sensível sai do celular se o modo Ocultar ou Genérico estiver ativo.",
        icon = Icons.Outlined.Shield,
        steps = listOf(
            TutorialStepSpec(
                title = "Conecte sua conta via OAuth oficial",
                body = "Toque em Conectar conta Discord para autenticar via fluxo OAuth oficial com suporte a múltiplas contas salvas.",
            ),
            TutorialStepSpec(
                title = "Escolha a identidade visual",
                body = "Alterne entre Assinatura Nox (padrão completo com capa enquadrada), Compacto ou Minimalista, além de status personalizado.",
            ),
            TutorialStepSpec(
                title = "Configure o Escudo NSFW e modo Anônimo",
                body = "Escolha entre Ocultar completamente (suspende o status ao abrir obra +18), Status genérico seguro (exibe apenas Project Nox • Sessão privada) ou Ocultar apenas a capa.",
            ),
        ),
        faqs = listOf(
            TutorialFaqSpec(
                question = "Posso testar o visual e o Escudo NSFW sem publicar?",
                answer = "Sim. O cartão de Prévia ao vivo no final da tela do Discord permite simular Mangá, Anime pausado, Novel e Teste NSFW localmente antes de conectar.",
            ),
        ),
    )
}
