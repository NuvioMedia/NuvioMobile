package com.nuvio.app.features.settings

import com.nuvio.app.features.details.ImdbEpisodeRatingsRepository
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.mdblist.MdbListMetadataService
import com.nuvio.app.features.player.skip.SkipIntroRepository
import com.nuvio.app.features.simkl.SimklRelatedRepository
import com.nuvio.app.features.trakt.TraktCommentsRepository
import com.nuvio.app.features.trakt.TraktEpisodeMappingService
import com.nuvio.app.features.trakt.TraktRelatedRepository

internal object MetadataCacheActions {
    fun clearAll() {
        MetaDetailsRepository.clear()
        ImdbEpisodeRatingsRepository.clearCache()
        MdbListMetadataService.clearCache()
        TraktRelatedRepository.clearCache()
        TraktEpisodeMappingService.clearCache()
        TraktCommentsRepository.clearCache()
        SimklRelatedRepository.clearCache()
        SkipIntroRepository.clearCache()
    }
}
