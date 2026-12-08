package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadEngineTest {
    @Test
    fun `abdm base url gets a scheme and loses trailing slashes`() {
        assertEquals("http://192.168.1.20:15151", normalizeAbdmBaseUrl("192.168.1.20:15151"))
        assertEquals("http://127.0.0.1:15151", normalizeAbdmBaseUrl("http://127.0.0.1:15151/"))
        assertEquals("https://abdm.example.com", normalizeAbdmBaseUrl("https://abdm.example.com//"))
        assertEquals("", normalizeAbdmBaseUrl("   "))
    }

    @Test
    fun `external managers only accept plain progressive links`() {
        assertTrue(isExternalManagerCompatibleUrl("https://cdn.example.com/movie.mp4"))
        assertTrue(isExternalManagerCompatibleUrl("http://cdn.example.com/movie.mkv?token=1"))
        assertFalse(isExternalManagerCompatibleUrl("https://cdn.example.com/master.m3u8"))
        assertFalse(isExternalManagerCompatibleUrl("https://cdn.example.com/master.m3u8?token=1"))
        assertFalse(isExternalManagerCompatibleUrl("https://cdn.example.com/manifest.mpd"))
        assertFalse(isExternalManagerCompatibleUrl("magnet:?xt=urn:btih:abc"))
        assertFalse(isExternalManagerCompatibleUrl("ftp://cdn.example.com/movie.mp4"))
        assertFalse(isExternalManagerCompatibleUrl("   "))
    }

    @Test
    fun `engine parsing accepts stored names and aliases`() {
        assertEquals(DownloadEngine.BuiltIn, DownloadEngine.parse("BuiltIn"))
        assertEquals(DownloadEngine.AbDownloadManager, DownloadEngine.parse("abdm"))
        assertEquals(DownloadEngine.AbDownloadManager, DownloadEngine.parse("ab_download_manager"))
        assertEquals(DownloadEngine.OneDm, DownloadEngine.parse("1dm"))
        assertEquals(DownloadEngine.OneDm, DownloadEngine.parse("idm"))
        assertEquals(DownloadEngine.Adm, DownloadEngine.parse("ADM"))
        assertEquals(DownloadEngine.SystemChooser, DownloadEngine.parse("system"))
        assertEquals(null, DownloadEngine.parse("unknown"))
    }

    @Test
    fun `external file matching ignores extension casing and duplicate suffix`() {
        assertTrue(downloadFileNameMatches("Show S01E01.mkv", "Show S01E01.mp4"))
        assertTrue(downloadFileNameMatches("show s01e01 (1).mkv", "Show S01E01.mp4"))
        assertTrue(downloadFileNameMatches("Show S01E01 - Pilot.mp4", "Show S01E01"))
        assertTrue(downloadFileNameMatches("Show.S01E01.720p.WEB-DL.mkv", "Show S01E01"))
        assertTrue(downloadFileNameMatches("Mr. Robot S01E01.mkv", "Mr. Robot S01E01"))
        assertFalse(downloadFileNameMatches("Show S01E02.mkv", "Show S01E01.mp4"))
        assertFalse(downloadFileNameMatches("", "Show S01E01.mp4"))
    }
}
