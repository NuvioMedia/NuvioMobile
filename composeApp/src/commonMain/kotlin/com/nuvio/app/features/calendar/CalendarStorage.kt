package com.nuvio.app.features.calendar

internal expect object CalendarStorage {
    fun loadPayload(profileId: Int): String?
    fun savePayload(profileId: Int, payload: String)
    fun loadViewMode(): String?
    fun saveViewMode(value: String)
}
