@file:androidx.annotation.OptIn(UnstableApi::class)

package com.nuvio.app.features.player

import android.net.Uri
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.PesReader
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.extractor.ts.TsPayloadReader

/**
 * The extractors of a Blu-ray clip (BDAV). The bundled TsExtractor reads its 192-byte packets,
 * TrueHD and PGS as they are; this adds the clip's CLPI (track languages and EP map seeks), and
 * the HDMV stream types it would still misread.
 */
internal object BdavExtractors {
    /**
     * PCR search window for a seek. Blu-ray sends its PCR on its own PID, up to 100 ms apart, which
     * is over 1 MB at UHD rates.
     */
    private const val TIMESTAMP_SEARCH_BYTES = 10_000 * 192

    /**
     * [clipInfoSource] reads the CLPI beside each clip; it should not write to the stream's cache.
     * [clip] is the clip the factory is for, when it serves one stream: a wrapping factory that only
     * calls [ExtractorsFactory.createExtractors] without the uri, as the libass one does, then still
     * gets the clip's CLPI.
     */
    fun factory(clipInfoSource: DataSource.Factory, clip: Uri? = null): ExtractorsFactory = object : ExtractorsFactory {
        override fun createExtractors(): Array<Extractor> =
            arrayOf(clip?.let { withClipInfo(it, clipInfoSource) } ?: createTsExtractor())

        // Called on the loading thread, once per clip, so the CLPI read stays off the main thread.
        override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
            arrayOf(withClipInfo(uri, clipInfoSource))
    }

    private fun withClipInfo(uri: Uri, clipInfoSource: DataSource.Factory): Extractor {
        val info = BlurayClipInfo.info(uri, clipInfoSource)
        val extractor = createTsExtractor()
        return if (info.isEmpty) extractor else BlurayClipInfo.ClipInfoExtractor(extractor, info)
    }

    private fun createTsExtractor(): Extractor = TsExtractor(
        TsExtractor.MODE_SINGLE_PMT,
        /* extractorFlags= */ 0,
        // Subtitle samples, the disc's PGS among them, are parsed into cues here, as the text renderer expects.
        DefaultSubtitleParserFactory(),
        TimestampAdjuster(0),
        BdavTsPayloadReaderFactory.withDefaults(
            DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS or
                DefaultTsPayloadReaderFactory.FLAG_IGNORE_SPLICE_INFO_STREAM,
        ),
        TIMESTAMP_SEARCH_BYTES,
    )
}

/**
 * Reads the Blu-ray stream types the bundled TS readers still misread. They read LPCM (HDMV 0x80)
 * as MPEG-2 video that never gets a format, so a clip with an LPCM track would never finish
 * preparing; and they read DTS-HD (0x85 and 0x86, which a Blu-ray program maps to DTS-HD) with the
 * DTS reader, which emits the core and its extension substream as separate samples and switches
 * the track format between them.
 */
internal class BdavTsPayloadReaderFactory(
    private val delegate: TsPayloadReader.Factory,
) : TsPayloadReader.Factory {
    override fun createInitialPayloadReaders() = delegate.createInitialPayloadReaders()

    override fun createPayloadReader(streamType: Int, esInfo: TsPayloadReader.EsInfo): TsPayloadReader? =
        when (streamType) {
            STREAM_TYPE_HDMV_DTS_HD_HRA, STREAM_TYPE_HDMV_DTS_HD_MA, TsExtractor.TS_STREAM_TYPE_DTS_HD ->
                PesReader(BdavDtsHdReader(esInfo.language, esInfo.roleFlags))
            // No reader for LPCM: the clip plays without that track.
            STREAM_TYPE_HDMV_LPCM -> null
            else -> delegate.createPayloadReader(streamType, esInfo)
        }

    companion object {
        const val STREAM_TYPE_HDMV_LPCM = 0x80
        const val STREAM_TYPE_HDMV_DTS_HD_HRA = 0x85
        const val STREAM_TYPE_HDMV_DTS_HD_MA = 0x86

        fun withDefaults(flags: Int) = BdavTsPayloadReaderFactory(DefaultTsPayloadReaderFactory(flags))
    }
}
