package de.archivegate.browser

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse
import javax.inject.Inject
import javax.inject.Singleton

/** Ein offener Dialog einer Webseite, den die Compose-UI anzeigt. */
sealed interface PagePrompt {
    val tabId: Long

    data class Alert(override val tabId: Long, val title: String?, val message: String, val respond: () -> Unit) : PagePrompt
    data class Confirm(override val tabId: Long, val title: String?, val message: String, val respond: (Boolean?) -> Unit) : PagePrompt
    data class Text(override val tabId: Long, val title: String?, val message: String, val default: String, val respond: (String?) -> Unit) : PagePrompt
    data class Choice(
        override val tabId: Long,
        val title: String?,
        val multiple: Boolean,
        val options: List<ChoiceOption>,
        val respond: (List<String>?) -> Unit,
    ) : PagePrompt
}

data class ChoiceOption(val id: String, val label: String, val selected: Boolean, val disabled: Boolean, val isGroupHeader: Boolean)

/**
 * Brücke zwischen Geckos PromptDelegate und Compose. Es gibt immer höchstens einen
 * sichtbaren Dialog; ein neuer ersetzt (und verwirft) den alten.
 *
 * Bewusst nicht unterstützt (=> abgelehnt): Datei-Upload, Logins/Autofill, Zertifikatsauswahl,
 * Pop-up-Ausnahmen – nichts davon braucht man für Anna's Archive, alles wäre Angriffsfläche.
 */
@Singleton
class PromptController @Inject constructor(
    private val blocks: NavigationBlocks,
) {

    private val _current = MutableStateFlow<PagePrompt?>(null)
    val current: StateFlow<PagePrompt?> = _current.asStateFlow()

    fun delegateFor(tabId: Long): PromptDelegate = object : PromptDelegate {

        override fun onAlertPrompt(session: GeckoSession, prompt: PromptDelegate.AlertPrompt): GeckoResult<PromptResponse> =
            show { result ->
                PagePrompt.Alert(tabId, prompt.title, prompt.message.orEmpty()) { result.complete(prompt.dismiss()) }
            }

        override fun onButtonPrompt(session: GeckoSession, prompt: PromptDelegate.ButtonPrompt): GeckoResult<PromptResponse> =
            show { result ->
                PagePrompt.Confirm(tabId, prompt.title, prompt.message.orEmpty()) { ok ->
                    result.complete(
                        when (ok) {
                            true -> prompt.confirm(PromptDelegate.ButtonPrompt.Type.POSITIVE)
                            false -> prompt.confirm(PromptDelegate.ButtonPrompt.Type.NEGATIVE)
                            null -> prompt.dismiss()
                        },
                    )
                }
            }

        override fun onTextPrompt(session: GeckoSession, prompt: PromptDelegate.TextPrompt): GeckoResult<PromptResponse> =
            show { result ->
                PagePrompt.Text(tabId, prompt.title, prompt.message.orEmpty(), prompt.defaultValue.orEmpty()) { text ->
                    result.complete(if (text == null) prompt.dismiss() else prompt.confirm(text))
                }
            }

        override fun onChoicePrompt(session: GeckoSession, prompt: PromptDelegate.ChoicePrompt): GeckoResult<PromptResponse> =
            show { result ->
                PagePrompt.Choice(
                    tabId = tabId,
                    title = prompt.title ?: prompt.message,
                    multiple = prompt.type == PromptDelegate.ChoicePrompt.Type.MULTIPLE,
                    options = flatten(prompt.choices),
                ) { ids -> result.complete(if (ids == null) prompt.dismiss() else prompt.confirm(ids.toTypedArray())) }
            }

        override fun onBeforeUnloadPrompt(session: GeckoSession, prompt: PromptDelegate.BeforeUnloadPrompt): GeckoResult<PromptResponse> =
            GeckoResult.fromValue(prompt.confirm(AllowOrDeny.ALLOW))

        override fun onRepostConfirmPrompt(session: GeckoSession, prompt: PromptDelegate.RepostConfirmPrompt): GeckoResult<PromptResponse> =
            show { result ->
                PagePrompt.Confirm(tabId, "Formular erneut senden?", "Die Seite sendet die eingegebenen Daten noch einmal.") { ok ->
                    result.complete(prompt.confirm(if (ok == true) AllowOrDeny.ALLOW else AllowOrDeny.DENY))
                }
            }

        // Gecko fragt nur bei Pop-ups OHNE Nutzergeste – immer ablehnen, Nutzer kann es per Snackbar öffnen.
        override fun onPopupPrompt(session: GeckoSession, prompt: PromptDelegate.PopupPrompt): GeckoResult<PromptResponse> {
            prompt.targetUri?.let { url ->
                val host = runCatching { java.net.URI(url).host }.getOrNull()
                if (host != null) blocks.report(BlockedNavigation(url, host, BlockedNavigation.Kind.POPUP))
            }
            return GeckoResult.fromValue(prompt.confirm(AllowOrDeny.DENY))
        }
    }

    /** Alle offenen Dialoge eines Tabs verwerfen (z. B. beim Schließen). */
    fun dismissFor(tabId: Long) {
        val p = _current.value ?: return
        if (p.tabId == tabId) cancel(p)
    }

    fun cancel(prompt: PagePrompt) {
        when (prompt) {
            is PagePrompt.Alert -> prompt.respond()
            is PagePrompt.Confirm -> prompt.respond(null)
            is PagePrompt.Text -> prompt.respond(null)
            is PagePrompt.Choice -> prompt.respond(null)
        }
    }

    private fun show(build: (GeckoResult<PromptResponse>) -> PagePrompt): GeckoResult<PromptResponse> {
        val result = GeckoResult<PromptResponse>()
        _current.value?.let(::cancel)
        val prompt = build(result)
        _current.value = prompt
        result.accept({ if (_current.value === prompt) _current.value = null }, { if (_current.value === prompt) _current.value = null })
        return result
    }

    private fun flatten(choices: Array<PromptDelegate.ChoicePrompt.Choice>): List<ChoiceOption> = buildList {
        for (c in choices) {
            if (c.separator) continue
            val group = !c.items.isNullOrEmpty()
            add(ChoiceOption(c.id, c.label, c.selected, c.disabled || group, isGroupHeader = group))
            c.items?.let { addAll(flatten(it)) }
        }
    }
}
