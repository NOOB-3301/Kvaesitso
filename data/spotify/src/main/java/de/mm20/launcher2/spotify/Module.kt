package de.mm20.launcher2.spotify

import de.mm20.launcher2.search.Article
import de.mm20.launcher2.search.SearchableDeserializer
import de.mm20.launcher2.search.SearchableRepository
import org.koin.android.ext.koin.androidContext
import org.koin.core.qualifier.named
import org.koin.dsl.module

val spotifyModule = module {
    single { SpotifyAuth(androidContext()) }
    // Qualified by name (not named<Article>()) so it does not replace the Wikipedia repository.
    single<SearchableRepository<Article>>(named("spotify")) { SpotifyRepository(get()) }
    factory<SearchableDeserializer>(named(SpotifyItem.Domain)) { SpotifyDeserializer() }
    factory<SearchableDeserializer>(named(MusicCatalogItem.Domain)) { MusicCatalogDeserializer() }
}
