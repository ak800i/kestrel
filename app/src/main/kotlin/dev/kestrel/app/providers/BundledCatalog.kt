package dev.kestrel.app.providers

import android.content.Context
import dev.kestrel.providers.catalog.Catalog
import dev.kestrel.providers.catalog.CatalogLoader

/** The provider catalog that the app bundles (design spec, section 10.2), read from the assets of [Context]. */
internal object BundledCatalog {
    fun read(context: Context): Catalog {
        fun asset(name: String) = context.assets.open("catalog/$name").use { it.readBytes().decodeToString() }
        return CatalogLoader.load(asset("providers.json"), asset("overrides.json"))
    }
}
