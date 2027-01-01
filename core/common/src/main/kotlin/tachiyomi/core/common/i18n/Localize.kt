package tachiyomi.core.common.i18n

import android.content.Context
import dev.icerock.moko.resources.PluralsResource
import dev.icerock.moko.resources.StringResource
import dev.icerock.moko.resources.desc.PluralFormatted
import dev.icerock.moko.resources.desc.Resource
import dev.icerock.moko.resources.desc.ResourceFormatted
import dev.icerock.moko.resources.desc.StringDesc
import java.util.Locale

fun Context.stringResource(resource: StringResource): String {
    return StringDesc.Resource(resource).toString(this).fixed()
}

fun Context.stringResource(resource: StringResource, vararg args: Any): String {
    return StringDesc.ResourceFormatted(resource, *args).toString(this).fixed()
}

fun resolvePluralQuantityCount(count: Int, language: String): Int {
    val primary = language.lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')
    return if (count == 0 && primary == "pt") 2 else count
}

private fun Context.activePluralLanguage(): String {
    val locales = resources.configuration.locales
    return if (locales.isEmpty) Locale.getDefault().language else locales[0].language
}

fun Context.pluralStringResource(resource: PluralsResource, count: Int): String {
    val quantityCount = resolvePluralQuantityCount(count, activePluralLanguage())
    return StringDesc.PluralFormatted(resource, quantityCount, count).toString(this).fixed()
}

fun Context.pluralStringResource(resource: PluralsResource, count: Int, vararg args: Any): String {
    val quantityCount = resolvePluralQuantityCount(count, activePluralLanguage())
    return StringDesc.PluralFormatted(resource, quantityCount, *args).toString(this).fixed()
}

// TODO: janky workaround for https://github.com/icerockdev/moko-resources/issues/337
private fun String.fixed() =
    this.replace("""\""", """"""")
