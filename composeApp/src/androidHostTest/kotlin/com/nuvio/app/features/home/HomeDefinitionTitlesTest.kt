package com.nuvio.app.features.home

import android.app.Application
import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.AddonResource
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.collection.Collection
import com.nuvio.app.features.collection.CollectionFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomeDefinitionTitlesTest {
    private lateinit var originalLocale: Locale

    @BeforeTest
    fun setLocale() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.ENGLISH)
    }

    @AfterTest
    fun restoreLocale() {
        Locale.setDefault(originalLocale)
    }

    @Test
    fun `default titles name each catalog with its own type`() {
        val types = listOf("movie", "series", "anime")
        val addon = ManagedAddon(
            manifestUrl = "https://example.test/manifest.json",
            manifest = AddonManifest(
                id = "addon",
                name = "Addon",
                description = "",
                version = "1.0.0",
                resources = listOf(AddonResource(name = "catalog", types = types)),
                types = types,
                catalogs = listOf(
                    AddonCatalog(type = "movie", id = "popular", name = "Popular"),
                    AddonCatalog(type = "series", id = "popular", name = "Popular"),
                    AddonCatalog(type = "anime", id = "new", name = "New"),
                    AddonCatalog(type = "movie", id = "top", name = "Top"),
                ),
                transportUrl = "https://example.test/manifest.json",
            ),
        )

        val titles = buildHomeCatalogDefinitions(listOf(addon)).map(HomeCatalogDefinition::defaultTitle)

        assertEquals(listOf("Popular - Movies", "Popular - Series", "New - Anime", "Top - Movies"), titles)
    }

    @Test
    fun `collection subtitles count the folders of each collection`() {
        val folders = (1..3).map { index -> CollectionFolder(id = "folder$index", title = "Folder $index") }
        val collections = listOf(
            Collection(id = "one", title = "One", folders = folders.take(1)),
            Collection(id = "three", title = "Three", folders = folders),
        )

        val subtitles = buildCollectionDefinitions(collections).map(CollectionCatalogDefinition::subtitle)

        assertEquals(listOf("1 folder(s)", "3 folder(s)"), subtitles)
    }
}
